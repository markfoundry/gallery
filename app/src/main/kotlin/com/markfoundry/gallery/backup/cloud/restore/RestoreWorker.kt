package com.markfoundry.gallery.backup.cloud.restore

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.markfoundry.gallery.AppLaunch
import com.markfoundry.gallery.R
import com.markfoundry.gallery.backup.BackupRunning
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.BackupThrottle
import com.markfoundry.gallery.backup.cloud.CloudEntry
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.CloudWhy
import com.markfoundry.gallery.backup.cloud.library.CloudReader
import com.markfoundry.gallery.backup.cloud.library.DeviceLink
import com.markfoundry.gallery.backup.cloud.library.Link
import com.markfoundry.gallery.backup.cloud.library.RestoreNetwork
import com.markfoundry.gallery.backup.cloud.library.RestoreState
import com.markfoundry.gallery.backup.cloud.library.RestoreStatus
import com.markfoundry.gallery.domain.BackupSource
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.perf.Perf
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A restore (design 4) as WorkManager work: **always in the foreground** (`dataSync`, its own quiet channel, counts only, Stop), and started only by
 * a tap with the app on screen (Restore, Continue, Try again: [RestoreScheduler]). Wi-Fi only unless mobile data was allowed for this restore;
 * never tied to the charger (owner decision 2).
 *
 * **After any stop it waits for a tap** (owner decision 3): WorkManager runs a stopped or killed worker again by itself, so a run whose attempt count
 * is above 0 transfers nothing ([RestoreGate.begin]): it saves the queue as paused by Android, cancels its own work and ends. A foreground Android
 * refuses (a start from the background, the day's `dataSync` time used up) pauses the same way: a restore never runs as plain background work. A
 * stop seen while running (the user's Stop, Android's, the Wi-Fi gone) ends the run at that step, saved inside `NonCancellable`, and the work is
 * cancelled so nothing runs again. Never `Result.retry()`. Logs counts and enum names only.
 */
class RestoreWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // Read before anything else: a Stop counted from here on is the user's, whatever else stops the work.
        val stopsAtStart = RestoreScheduler.stopsCount()
        val generation = RestoreScheduler.generation()
        val app = applicationContext
        val file = RestoreScheduler.queueFile(app)
        // The gate, first: WorkManager's own rerun of this work never transfers a byte.
        RestoreGate.begin(runAttemptCount)?.let { status ->
            Log.i(TAG, "doWork: run again by WorkManager, paused, attempt=$runAttemptCount")
            if (RestoreGate.staleNotice(RestoreNotifier.shownIds(app))) releaseStale(RestoreNotifier(app))
            return ended { RestoreScheduler.pauseIfCurrent(app, generation, status) }
        }
        // Work that waited in the background for its network (a start long after the tap, no screen of the app showing) transfers nothing either.
        val allowMetered = inputData.getBoolean(RestoreScheduler.METERED, false)
        RestoreGate.lateStart(inputData.getLong(RestoreScheduler.TAP_MS, 0), System.currentTimeMillis(), Perf.appVisible) { RestoreGate.networkRefusal(DeviceLink.now(app), allowMetered) == null }?.let { status ->
            Log.i(TAG, "doWork: started long after the tap with no screen showing, paused")
            return ended { RestoreScheduler.pauseIfCurrent(app, generation, status) }
        }
        val notifier = RestoreNotifier(app)
        if (!goForeground(notifier)) return ended { RestoreScheduler.pauseIfCurrent(app, generation, RestoreStatus.PAUSED_SYSTEM) }
        // A new restore goes: the line an earlier one left ("Restore done") is not this one's.
        notifier.clearEnd()
        return coroutineScope {
            val session = Job()
            // A stop of the work closes the run's session at once: a read in flight ends, and the run ends at that step, saved.
            val watcher = launch {
                try {
                    awaitCancellation()
                } finally {
                    session.cancel()
                }
            }
            try {
                // NonCancellable first, the dispatcher inside it (switching both in one step throws on the way back from a cancelled coroutine).
                withContext(NonCancellable) { withContext(Dispatchers.IO) { restore(app, file, notifier, CoroutineScope(session + Dispatchers.IO), generation, stopsAtStart) } }
            } finally {
                watcher.cancel()
                session.cancel()
            }
        }
    }

    private fun restore(app: Context, file: File, notifier: RestoreNotifier, scope: CoroutineScope, generation: Long, stopsAtStart: Long): Result {
        val opened = try {
            RestoreWiring.open(app, scope) { DeviceLink.now(app) }
        } catch (e: IOException) {
            Log.w(TAG, "restore: the session could not be opened, ${e.javaClass.simpleName}")
            RestoreOpen.Cannot(null)
        }
        val session = when (opened) {
            is RestoreOpen.Ready -> opened.session
            is RestoreOpen.Cannot -> {
                // No key, consent off, a destination that is gone: the queue stops with the reason, as a refusal by the bucket would. Nothing was read.
                Log.w(TAG, "restore: the destination cannot be read now, why=${opened.why}")
                val status = if (opened.why == null) RestoreStatus.PAUSED_SYSTEM else RestoreStatus.REFUSED
                return ended { RestoreScheduler.pauseIfCurrent(app, generation, status, opened.why) }
            }
        }
        val queue = RestoreQueueFile(file, session.stamp)
        val allowMetered = queue.load()?.allowMetered ?: run {
            // No queue of this destination (none, or one an earlier destination left, which Stop using and a new setup remove): nothing to do.
            Log.i(TAG, "restore: no queue of this destination")
            return ended {}
        }
        // A run Continue replaced is still saving its last step: this one starts after it, so the shared flag below is only ever a backup's.
        if (!RestoreScheduler.inside.awaitIdle(RestoreScheduler.STOP_WAIT_MS)) {
            // Entered, it would find the earlier run in the way and say a backup is going: it waits for Continue, as any pause.
            Log.w(TAG, "restore: an earlier run is still inside after the wait, paused")
            return ended { RestoreScheduler.pauseIfCurrent(app, generation, RestoreStatus.PAUSED_SYSTEM) }
        }
        if (!RestoreScheduler.enter(generation)) {
            Log.i(TAG, "restore: a newer start owns the queue, nothing to do")
            return ended {}
        }
        val updates = BackupThrottle(UPDATE_EVERY_MS)
        val end = try {
            RestoreEngine(
                queue = queue,
                bucket = session.bucket,
                phone = AndroidRestorePhone(app),
                ledger = LedgerOf(BackupStores.ledger(app), session.targetId),
                entryOf = { id -> session.list.entry(id) },
                idOf = session.idOf,
                stop = { RestoreGate.stopOf(RestoreScheduler.stoppedSince(stopsAtStart), isStopped, { DeviceLink.now(app) }, allowMetered) },
                onState = { s ->
                    // A stopped work's foreground is not asked for again (Android may refuse it, or keep a notice nothing ends).
                    if (RestoreScheduler.publishIfCurrent(generation, s) && !isStopped && updates.due()) setForegroundAsync(notifier.info(RestoreNotices.progress(s)))
                },
            ).run()
        } finally {
            RestoreScheduler.inside.exit()
        }
        // A run that a newer tap, Clear or Stop using took the queue from says nothing more: the card shows what that one made.
        val current = RestoreScheduler.publishIfCurrent(generation, end)
        Log.i(TAG, "restore: ended ${end.status}, restored ${end.restored}, here ${end.alreadyHere}, in trash ${end.inTrash}, failed ${end.failedCount}, left ${end.left}, current=$current")
        // Its end was not told (a newer tap, or a Continue refused while this run was ending): the card reads the queue as this run left it.
        if (!current) RestoreScheduler.refresh(app)
        if (current && RestoreNotices.endWanted(end.status, Perf.appVisible)) notifier.end(RestoreNotices.end(end))
        return ended {}
    }

    /**
     * Every end of a run: [save] (if any), then the work is cancelled when it was stopped, because WorkManager runs stopped work again by itself
     * and a restore goes on only from a tap. Never a retry.
     */
    private inline fun ended(save: () -> Unit): Result {
        try {
            save()
        } catch (e: IOException) {
            Log.w(TAG, "ended: the queue could not be saved, ${e.javaClass.simpleName}")
        }
        if (isStopped || runAttemptCount > 0) RestoreScheduler.cancelOwn(applicationContext, id)
        return Result.success()
    }

    /** Asked for by WorkManager when it runs this work in the foreground itself (Android 11). */
    override suspend fun getForegroundInfo(): ForegroundInfo = RestoreNotifier(applicationContext).info(RestoreNotices.progress(null))

    /**
     * The progress notice a killed run left: after a kill Android starts WorkManager's foreground service again with it, and nothing would end it.
     * This run takes the foreground for a moment under the same id, with a paused notice, so WorkManager lets its service go when this work ends
     * and the notice goes with it. A start Android refuses leaves it as it was. Transfers nothing.
     */
    private suspend fun releaseStale(notifier: RestoreNotifier) {
        try {
            setForeground(notifier.info(RestoreNotices.paused()))
            Log.i(TAG, "releaseStale: the notice a killed run left goes with this work")
        } catch (e: IllegalStateException) {
            Log.w(TAG, "releaseStale: not allowed now, ${e.javaClass.simpleName}")
        } catch (e: SecurityException) {
            Log.w(TAG, "releaseStale: refused, ${e.javaClass.simpleName}")
        }
    }

    /** False when Android refuses: the restore then pauses, it never runs as plain background work. */
    private suspend fun goForeground(notifier: RestoreNotifier): Boolean = try {
        setForeground(notifier.info(RestoreNotices.progress(null)))
        true
    } catch (e: IllegalStateException) {
        Log.w(TAG, "goForeground: not allowed now, paused, ${e.javaClass.simpleName}")
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "goForeground: refused, paused, ${e.javaClass.simpleName}")
        false
    }

    private companion object {
        const val TAG = "CloudRestore"
        const val UPDATE_EVERY_MS = 1_000L
    }
}

/** What a run decides before and while it runs. Pure: the gate tests read it directly. */
internal object RestoreGate {
    /** Before anything else: work WorkManager runs again by itself (after a kill, Android's stop, a lost network) transfers nothing, and waits for Continue. */
    fun begin(runAttemptCount: Int): RestoreStatus? = if (runAttemptCount > 0) RestoreStatus.PAUSED_SYSTEM else null

    /** A rerun finds the progress notice of the run before still shown (the notice a killed run left, [shown] the app's notice ids now). */
    fun staleNotice(shown: Collection<Int>): Boolean = RestoreNotices.NOTIFICATION_ID in shown

    /**
     * Why the run must end now, or null. The user's Stop (counted before its cancel) wins; then a stopped work on a network this restore may not
     * use is the network's; any other stop is Android's. [link] is read only for a stopped work.
     */
    fun stopOf(userStopped: Boolean, workStopped: Boolean, link: () -> Link, allowMetered: Boolean): RestoreStop? = when {
        userStopped -> RestoreStop.USER
        !workStopped -> null
        else -> when (link()) {
            Link.NONE -> RestoreStop.NETWORK
            Link.METERED -> if (allowMetered) RestoreStop.SYSTEM else RestoreStop.NETWORK
            Link.UNMETERED -> RestoreStop.SYSTEM
        }
    }

    /** At a tap: null when a restore may go on [link] now (an unmetered network, or any network when mobile data was allowed for it), else why not. */
    fun networkRefusal(link: Link, allowMetered: Boolean): RestoreNetwork? = when (link) {
        Link.UNMETERED -> null
        Link.METERED -> if (allowMetered) null else RestoreNetwork.NEEDS_UNMETERED
        Link.NONE -> RestoreNetwork.OFFLINE
    }

    /** A start this long after its tap, with no screen of the app showing, is work that waited in the background: it transfers nothing. */
    const val LATE_START_MS = 60_000L

    /**
     * Before the foreground and the key: work that starts long after its tap ([tapMs], wall clock; 0 for none) while no screen of the app shows
     * waited in the background (owner decision 3: nothing does), so it transfers nothing and waits for Continue: paused for the network when the
     * network this restore may use is not there now, else paused by Android (it held the work back). A clock that went back counts as late.
     * [networkFine] is asked only for a late start.
     */
    fun lateStart(tapMs: Long, nowMs: Long, appVisible: Boolean, networkFine: () -> Boolean): RestoreStatus? = when {
        appVisible || (tapMs > 0 && nowMs - tapMs in 0..LATE_START_MS) -> null
        networkFine() -> RestoreStatus.PAUSED_SYSTEM
        else -> RestoreStatus.PAUSED_NETWORK
    }

    /** An unmetered network, or any network when mobile data was allowed for this restore; never the charger, never the battery (owner decision 2). */
    fun constraints(allowMetered: Boolean): Constraints = Constraints.Builder()
        .setRequiredNetworkType(if (allowMetered) NetworkType.CONNECTED else NetworkType.UNMETERED)
        .build()
}

/** The bucket's list as a run reads it: names and folders come only from here, never from the queue. */
fun interface RestoreList {
    /**
     * The entry of [id], or null **only when the complete list does not name it** (the item then fails as missing and its hidden row goes). A list
     * that cannot be read whole now must throw [IOException]: nothing is decided, and the run pauses.
     */
    @Throws(IOException::class)
    fun entry(id: String): CloudEntry?
}

/** What one run reads from, closed with the scope it was opened in: the bucket, its list and the id a backup gives a library file, under the destination's stamp. */
class RestoreSession(
    val stamp: String,
    val targetId: String,
    val bucket: BucketReader,
    list: () -> RestoreList,
    val idOf: (BackupSource) -> String,
) {
    val list: RestoreList by lazy(list)
}

sealed interface RestoreOpen {
    class Ready(val session: RestoreSession) : RestoreOpen

    /** [why] null: the saved files could not be read now (a pause, not a refusal). */
    class Cannot(val why: CloudWhy?) : RestoreOpen
}

/** How a run opens its session. The list is wired by the cloud library (its index); the debug harness puts a local bucket here. */
object RestoreWiring {
    /** Until the library's index is wired here, a run can name nothing: it pauses having changed nothing. */
    @Volatile var list: (Context, CloudReader) -> RestoreList = { _, _ -> RestoreList { throw IOException("no list is wired for the restore") } }

    @Volatile var open: (Context, CoroutineScope, () -> Link) -> RestoreOpen = ::openBucket

    /** The real one: a read-only session of its own ([CloudSession.reader], closed and its keys wiped when [scope] ends). Reads the saved files. */
    fun openBucket(context: Context, scope: CoroutineScope, link: () -> Link): RestoreOpen = when (val made = CloudSession.reader(context, scope, link)) {
        is CloudSession.ReaderMade.Cannot -> RestoreOpen.Cannot(made.why)
        is CloudSession.ReaderMade.Ready -> {
            val reader = made.reader
            val bucket = ChunkBucket(reader)
            val app = context.applicationContext
            RestoreOpen.Ready(RestoreSession(reader.stamp, reader.targetId, bucket, { list(app, reader) }, bucket::idOf))
        }
    }
}

/**
 * Starts, stops and follows the restore: one piece of unique work, [UNIQUE]. Every start is a tap (Restore, Continue, Try again) and is fresh work
 * queued with REPLACE, so its attempt count is 0; nothing here ever queues work by itself. Stop is counted before its cancel (as the backup's), so
 * a run ends as the user's Stop and never as a pause by Android. Blocking calls are marked; the rest go to a thread of their own.
 */
object RestoreScheduler {
    const val UNIQUE = "cloud-restore"
    const val TAG = "cloud-restore"

    /** A run that is told to stop ends at its next step; one that has not left after this is not waited for any more. */
    internal const val STOP_WAIT_MS = 30_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    /** Bumped by every tap that starts or forgets a queue: an older run neither enters the engine nor touches the queue after it. */
    private var generation = 0L
    private val stops = AtomicLong()

    /** Whether a run is inside the engine (the shared backup flag is taken by it then). */
    internal val inside = BackupRunning()

    private val flow = MutableStateFlow(RestoreState())
    val state: StateFlow<RestoreState> = flow.asStateFlow()

    fun queueFile(context: Context): File = File(context.applicationContext.noBackupFilesDir, RestoreQueueFile.FILE_NAME)

    /** The input data: when the tap that queued the work was (wall clock), so a start long after it is told ([RestoreGate.lateStart]), and the restore's mobile-data switch. */
    internal const val TAP_MS = "tap"
    internal const val METERED = "metered"

    internal fun request(allowMetered: Boolean, tapMs: Long): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<RestoreWorker>().setConstraints(RestoreGate.constraints(allowMetered)).setInputData(workDataOf(TAP_MS to tapMs, METERED to allowMetered)).addTag(TAG).build()

    internal fun generation(): Long = synchronized(lock) { generation }

    /** A run of [gen] enters the engine, unless a newer tap came since it began. Call [BackupRunning.exit] on [inside] after. */
    internal fun enter(gen: Long): Boolean = synchronized(lock) {
        if (gen != generation) return false
        inside.enter()
        // A new run: one that did not stop before it is gone, and this one gets the whole wait.
        stopWait.entered(gen)
        true
    }

    internal fun publish(s: RestoreState) {
        flow.value = s
    }

    /** A run's state, told only while no newer tap (or Clear, Stop using) owns the queue since the run of [gen] began. False when it was not told. */
    internal fun publishIfCurrent(gen: Long, s: RestoreState): Boolean = synchronized(lock) {
        if (gen != generation) return false
        publish(s)
        true
    }

    // ------------------------------------------------------------------------------------------------------------- taps

    /** Restore: a new queue of [items] (id and size) for the destination now, and its work. Off the main thread; the state says how it went. */
    fun begin(context: Context, items: List<Pair<String, Long>>, allowMetered: Boolean, phone: () -> PhoneSide) {
        val app = context.applicationContext
        scope.launch {
            val session = Job()
            try {
                val opened = RestoreWiring.open(app, CoroutineScope(session + Dispatchers.IO)) { DeviceLink.now(app) }
                if (opened !is RestoreOpen.Ready) {
                    Log.w(TAG, "begin: the destination cannot be read now, why=${(opened as RestoreOpen.Cannot).why}")
                    return@launch
                }
                val stamp = opened.session.stamp
                restart(app) {
                    val file = queueFile(app)
                    // A queue another destination left (it can never run here): its hidden rows go first, then the file.
                    if (RestoreQueueFile(file, null).load() != null && RestoreQueueFile(file, stamp).load() == null) forgetQueue(file, phone())
                    RestoreQueueFile(file, stamp).begin(items, allowMetered)
                }
            } catch (e: IOException) {
                Log.w(TAG, "begin: the queue could not be saved, ${e.javaClass.simpleName}")
            } finally {
                session.cancel()
                refresh(app)
            }
        }
    }

    /** Continue after a pause or a stop (a tap, with the app on screen). */
    fun continueNow(context: Context) {
        val app = context.applicationContext
        scope.launch { tap(app) { RestoreQueueFile(queueFile(app), null).continueNow() } }
    }

    /** Try again: the failed items only. */
    fun retryFailed(context: Context) {
        val app = context.applicationContext
        scope.launch { tap(app) { RestoreQueueFile(queueFile(app), null).retryFailed() } }
    }

    private fun tap(app: Context, change: () -> QueueData?) {
        try {
            restart(app, change)
        } catch (e: IOException) {
            Log.w(TAG, "tap: the queue could not be saved, ${e.javaClass.simpleName}")
        } finally {
            refresh(app)
        }
    }

    /**
     * The one way work is queued: a newer tap owns the queue from here; the run before it (if any) is cancelled and waited for, so its last save
     * comes first; then [change] makes the queue going and fresh work is queued with REPLACE, both under the lock the card's look takes. Blocking.
     */
    internal fun restart(app: Context, change: () -> QueueData?): Boolean {
        val gen = synchronized(lock) { ++generation }
        val wm = WorkManager.getInstance(app)
        wm.cancelUniqueWork(UNIQUE).result.get()
        if (!inside.awaitIdle(STOP_WAIT_MS)) {
            // The run before is still ending its step: a second one would find it in the way ("a backup is going") and then be paused under it.
            // Nothing starts; the queue says what is true (a stop stays a stop, a run being stopped is paused) and Continue is there again.
            Log.w(TAG, "restart: the run before is still inside after the wait, nothing started")
            synchronized(lock) {
                if (gen == generation) RestoreQueueFile(queueFile(app), null).pause(RestoreStatus.PAUSED_SYSTEM)?.let { publish(it.state()) }
            }
            return false
        }
        synchronized(lock) {
            if (gen != generation) return false
            val q = change() ?: return false
            if (q.status != RestoreStatus.GOING) return false
            // Nothing waits in the background for a network (owner decision 3): on one this restore may not use now, it is paused for the network.
            if (RestoreGate.networkRefusal(DeviceLink.now(app), q.allowMetered) != null) {
                Log.i(TAG, "restart: not on a network this restore may use, paused")
                publish((RestoreQueueFile(queueFile(app), null).pause(RestoreStatus.PAUSED_NETWORK) ?: q).state())
                return false
            }
            publish(q.state())
            wm.enqueueUniqueWork(UNIQUE, ExistingWorkPolicy.REPLACE, request(q.allowMetered, System.currentTimeMillis())).result.get()
            return true
        }
    }

    /** The user's Stop (the card, the notification): counted, then the work is cancelled; what is done stays done, the rest waits for Continue or Clear. */
    fun stop(context: Context) {
        val app = context.applicationContext
        stopCounted { WorkManager.getInstance(app).cancelUniqueWork(UNIQUE) }
        scope.launch {
            try {
                RestoreQueueFile(queueFile(app), null).stop()
            } catch (e: IOException) {
                Log.w(TAG, "stop: the queue could not be saved, ${e.javaClass.simpleName}")
            }
            refresh(app)
        }
    }

    /** What makes a Stop the user's: it is counted **before** its cancel, so a run that sees its work stopped already sees the count. */
    internal fun stopCounted(cancel: () -> Unit) {
        stops.incrementAndGet()
        cancel()
    }

    internal fun stopsCount(): Long = stops.get()

    internal fun stoppedSince(seen: Long): Boolean = stops.get() != seen

    private val stopWait = StopWait(inside, STOP_WAIT_MS)

    /**
     * Stops the restore and waits for its run to leave the engine, for Stop using and a new destination (they must not happen under a run).
     * Counted, and no older run touches the queue after it. **False when the run is still inside after the wait**: the caller refuses (Stop using)
     * or knows the run saves nothing more (it is stopped, and a removed queue is not made again). A run that did not leave is not waited for again
     * by the next ask. Blocking.
     */
    fun stopAndWait(context: Context): Boolean = stopRun(context.applicationContext).second

    /** [stopAndWait], with the generation its stop made: a tap after it makes a newer one. */
    private fun stopRun(app: Context): Pair<Long, Boolean> {
        val gen = synchronized(lock) { ++generation }
        stopCounted { WorkManager.getInstance(app).cancelUniqueWork(UNIQUE).result.get() }
        return gen to stopWait.await().also { if (!it) Log.w(TAG, "stopRun: the run is still inside after the wait") }
    }

    /** Clear, from the card: [clearNow] on a thread of its own, its answer not waited for. */
    fun clear(context: Context, phone: () -> PhoneSide) {
        val app = context.applicationContext
        scope.launch { clearNow(app, phone) }
    }

    /**
     * Clear: the restore is stopped and waited for, then the queue is forgotten. **False when the run did not stop** (nothing is forgotten; the card
     * says "The restore did not stop. Try again."). A Restore, Continue or Try again tapped during the wait owns the queue: it is not forgotten under
     * it (true: nothing to say, the card shows that restore). Blocking: off the main thread.
     */
    fun clearNow(context: Context, phone: () -> PhoneSide): Boolean {
        val app = context.applicationContext
        try {
            val (gen, stopped) = stopRun(app)
            if (!stopped) return false
            try {
                synchronized(lock) {
                    if (gen != generation) {
                        Log.i(TAG, "clearNow: a newer tap owns the queue, kept")
                        return true
                    }
                    forgetQueue(queueFile(app), phone())
                }
            } catch (e: IOException) {
                Log.w(TAG, "clearNow: the queue could not be removed, ${e.javaClass.simpleName}")
            }
            return true
        } finally {
            refresh(app)
        }
    }

    /**
     * Removes the queue in [file]: first every hidden row it names (the phone deletes only a hidden row of this app, so a published file stays), then
     * the file. A row that will not go is left to Android, which removes forgotten hidden rows after about a week. A file published just before a kill
     * and not yet recorded is backed up again by the next backup (a second copy in the bucket, never a loss). Blocking; call with no run inside.
     */
    internal fun forgetQueue(file: File, phone: PhoneSide) {
        val queue = RestoreQueueFile(file, null)
        for (uri in queue.uris()) {
            try {
                phone.delete(uri)
            } catch (e: IOException) {
                // Not a hidden row of this app any more (published, gone, another app's): it is not touched.
            }
        }
        queue.delete()
    }

    // ------------------------------------------------------------------------------------------------------------- the worker's

    /** A run of [gen] that does not go on saves the queue as [status] (only a queue still going), unless a newer tap owns it. Blocking. */
    internal fun pauseIfCurrent(app: Context, gen: Long, status: RestoreStatus, refused: CloudWhy? = null) {
        synchronized(lock) {
            if (gen != generation) return
            RestoreQueueFile(queueFile(app), null).pause(status, refused)?.let { publish(it.state()) }
        }
    }

    /** Cancels the work [id] (the run's own, never a newer one): a stopped work is not run again by WorkManager. Not counted: not the user's Stop. */
    internal fun cancelOwn(app: Context, id: UUID) {
        WorkManager.getInstance(app).cancelWorkById(id)
    }

    // ------------------------------------------------------------------------------------------------------------- the card

    /**
     * The card's look at the queue (whatever its stamp). A queue still going that nothing will run (the app was killed, and WorkManager did not
     * start it again) is saved as paused by Android: it waits for Continue, as every stop does. Blocking.
     */
    fun refresh(context: Context) {
        val app = context.applicationContext
        try {
            synchronized(lock) {
                val queue = RestoreQueueFile(queueFile(app), null)
                val q = queue.load()
                val settled = if (q != null && q.status == RestoreStatus.GOING && inside.awaitIdle(0) && !active(app)) queue.pause(RestoreStatus.PAUSED_SYSTEM) else q
                publish(settled?.state() ?: RestoreState())
            }
        } catch (e: IOException) {
            Log.w(TAG, "refresh: the queue could not be saved, ${e.javaClass.simpleName}")
        }
    }

    /** [refresh] on a thread of its own (a screen that opens). */
    fun refreshSoon(context: Context) {
        val app = context.applicationContext
        scope.launch { refresh(app) }
    }

    /** Whether restore work is queued or running. Blocking. */
    internal fun active(app: Context): Boolean = anyActive(WorkManager.getInstance(app).getWorkInfosForUniqueWork(UNIQUE).get().map { it.state })

    internal fun anyActive(states: List<WorkInfo.State>): Boolean =
        states.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.RUNNING || it == WorkInfo.State.BLOCKED }
}

/**
 * The wait of [RestoreScheduler.stopAndWait]: true once no run is inside. A run that did not leave within [waitMs] is not waited for again (a second
 * wait would end the same way, and one Stop using asked up to three times): later asks answer at once until it has left.
 */
internal class StopWait(private val inside: BackupRunning, private val waitMs: Long) {
    /** The generation of the run that entered last ([entered]), and of the one that did not leave in a wait (-1: none). */
    @Volatile private var latest = 0L
    @Volatile private var stuck = -1L

    fun await(): Boolean {
        val run = latest
        val left = inside.awaitIdle(if (stuck == run) 0 else waitMs)
        // The mark belongs to the run that was inside when the wait began: one that entered during the wait gets a whole wait of its own.
        stuck = if (!left && latest == run) run else -1L
        return left
    }

    /** The run of [generation] entered: a stuck one (if any) left before it. */
    fun entered(generation: Long) {
        latest = generation
    }
}

/** The restore's notifications: their own quiet channel, counts only, Stop, and a tap opens the app. */
internal class RestoreNotifier(private val context: Context) {
    // A tap opens the cloud library, where the restore's card is (request code 5: no other notification of the app uses it).
    private val open: PendingIntent = PendingIntent.getActivity(context, 5, AppLaunch.intent(context, AppLaunch.ROUTE_CLOUD_LIBRARY), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private val stop: PendingIntent = RestoreStopReceiver.pending(context)

    init {
        val channel = NotificationChannelCompat.Builder(RestoreNotices.CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(RestoreNotices.CHANNEL_NAME)
            .setDescription(RestoreNotices.CHANNEL_DESCRIPTION)
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
    }

    fun info(n: RestoreNotice): ForegroundInfo {
        val notification = NotificationCompat.Builder(context, RestoreNotices.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_backup)
            .setContentTitle(n.title)
            .setContentText(n.text)
            .setProgress(n.total, n.done, n.indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, RestoreNotices.STOP, stop)
            .build()
        return ForegroundInfo(RestoreNotices.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        /** The ids of this app's notifications shown now; none when Android does not say. */
        fun shownIds(context: Context): List<Int> = try {
            context.getSystemService(NotificationManager::class.java)?.activeNotifications?.map { it.id }.orEmpty()
        } catch (e: RuntimeException) {
            emptyList()
        }
    }

    /** Removes the line an earlier restore left when it ended away from the screen. */
    fun clearEnd() {
        NotificationManagerCompat.from(context).cancel(RestoreNotices.DONE_ID)
    }

    /** The line a restore that ended away from the screen leaves; nothing when notifications are off. */
    fun end(n: RestoreNotice) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val notification = NotificationCompat.Builder(context, RestoreNotices.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_backup)
            .setContentTitle(n.title)
            .setContentText(n.text)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        NotificationManagerCompat.from(context).notify(RestoreNotices.DONE_ID, notification)
    }
}

package com.markfoundry.gallery.backup

import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import com.markfoundry.gallery.log.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.BackoffPolicy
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
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaRead
import com.markfoundry.gallery.data.MediaSource
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.backup.selected.SelectedBackups
import com.markfoundry.gallery.backup.selected.SelectedWork
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.gallery.data.drive.SafGrants
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.ml.ScanPolicy
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.ui.models.DeviceConditions
import com.markfoundry.sealedbucket.backup.BackupControl
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEndings
import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.BackupFinish
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.BackupRunning
import com.markfoundry.sealedbucket.backup.BackupTarget
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.backup.DrivePresence
import com.markfoundry.sealedbucket.backup.KeyedTarget
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.UploadSlots
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One backup run ([BackupEngine]) as WorkManager work, in the foreground with a progress notification: a run can take
 * hours, and the system stops plain background work long before that. The manifest already declares the dataSync
 * foreground service type, and the run does not need the notification to be allowed: without that permission the
 * service still runs, only its notice is hidden. It stops when the work is cancelled ("Stop", the notification's
 * action) and goes on from the ledger the next time.
 *
 * Every way a run can end is written down ([BackupOutcomes]) so the page shows it after the app was closed and the
 * automatic start does not repeat a run that can only end the same way.
 *
 * The run is paced, never gated ([BackupPass], docs/EFFICIENCY.md): the battery, heat and memory rules apply, to "Back up now" too,
 * and a stop for them ends the run at a file boundary as Stopped (not as a failed file) and is run again soon, from the ledger.
 * A run that must pause ends at once, before it reads anything or shows its notification; nothing waits in the process. A retry
 * starts from the background, where Android refuses a foreground service: it then runs as plain background work, which the
 * system ends after about ten minutes. That end is a Stopped run too (retried, never shown, never a failure): the ledger is per
 * file, so a long backup goes on in slices.
 */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    /** The run's target, when it is one that holds keys: released (zeroed) however the run ends. */
    private var keyed: KeyedTarget? = null

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        // One run at a time. "Back up now" and an automatic start are two pieces of work, and neither replaces the other: one
        // that finds a run going ends at once, so a press can never cancel a run that has just begun.
        if (!BackupRunning.global.tryEnter()) {
            // A selection waits its turn behind the run that is going (docs/BACKUP_SELECTED.md): its work is tried again after the back-off, never dropped.
            Log.i(TAG, "doWork: a run is going already, " + if (SelectedWork.isSelected(inputData)) "the selection waits behind it" else "this one has nothing to do")
            return@withContext SelectedWork.whenARunIsGoing(inputData)
        }
        try {
            runBackup()
        } finally {
            keyed?.release()
            BackupRunning.global.exit()
        }
    }

    private suspend fun runBackup(): Result {
        val app = applicationContext
        val config = BackupStores.config(app).flow.value
        val cloud = config.cloudTarget
        val tree = config.treeUri
        if (tree == null && cloud == null) return Result.success()
        // A start that was asked for one destination (a charger rule re-applied to the bucket) and finds another chosen now does nothing: nobody asked for it.
        if (!BackupScheduler.isAskedFor(inputData.getString(KEY_FOR_TARGET), BackupScheduler.destinationOf(config))) {
            Log.i(TAG, "doWork: the destination changed since this start was asked for, nothing to do")
            return Result.success()
        }
        // Work for a selection ("Back up" on chosen items) runs over its set and not over the chosen folders; with nothing waiting it leaves no trace.
        val picked = SelectedWork.runFor(app, inputData, cloud ?: BackupTargetIds.saf(tree!!), bucket = cloud != null)
        if (picked != null && picked.isEmpty()) return Result.success()
        val auto = inputData.getBoolean(KEY_AUTO, false)
        // How many times all work was cancelled (Stop, forgetting, a new destination) before this run began: a retry this run asks for is refused if one happened since.
        val cancelsAtStart = BackupScheduler.cancelsSeen()
        // An automatic start that waited for a retry (or for the battery) after the user turned "When I open the app" off.
        if (auto && !config.autoOnOpen) {
            Log.i(TAG, "doWork: automatic backup is off now, nothing to do")
            return Result.success()
        }
        // Stopped by the user or the system (Android's time limit for this kind of service ends it the same way), or the destination was
        // changed or forgotten under the run.
        val stop = { isStopped || BackupStores.config(app).flow.value.let { it.treeUri != tree || it.cloudTarget != cloud } }
        val job = BackupPass.job(auto)
        // A phone that is to be left alone (hot, short of memory, battery saver, a low battery) defers a run, "Back up now" too, before
        // the library is read, the drive listed or a notification shown: WorkManager runs it again after its linear back-off.
        // Nothing sleeps in this job to wait it out.
        if (BackupPass.deferred(Perf.runner, job, stop)) return if (stop()) Result.success() else Result.retry()
        val targetId = cloud ?: BackupTargetIds.saf(tree!!)
        fun ended(result: BackupResult, freeAtEnd: Long? = null) {
            BackupOutcomes.finished(app, targetId, result, freeAtEnd)
            // A retry still waiting out its delay was for a run that has ended for good now: it would say "could not reach the bucket" over this ending.
            if (picked == null) BackupScheduler.dropWaitingRetry(app)
            // Not at the end of a selection's run: the retry that waits is the folders' run's, and this ending says nothing of it.
        }
        fun nothing(end: BackupEnd) = ended(BackupResult(end, 0, 0, 0, 0, 0))

        if (tree != null && !SafGrants.canWrite(app, tree)) {
            Log.w(TAG, "doWork: the grant for the destination is gone")
            nothing(BackupEnd.NoAccess)
            return Result.success()
        }
        if (MediaAccess.current(app) == Access.NONE) {
            Log.w(TAG, "doWork: no permission to read photos, not trying again")
            nothing(BackupEnd.NoLibraryAccess)
            return Result.success()
        }
        val items = (MediaSource.read(app) as? MediaRead.Items)?.items
        if (items == null) {
            // A selection's work counts its own failed reads: its attempt count also grows with every wait behind a run.
            val again = if (picked != null) SelectedWork.libraryMisses.tryAgain(MAX_LIBRARY_TRIES) else runAttemptCount < MAX_LIBRARY_TRIES
            if (again) {
                Log.w(TAG, "doWork: the library could not be read, retrying later, attempt=$runAttemptCount")
                return Result.retry()
            }
            Log.w(TAG, "doWork: the library could not be read after $runAttemptCount attempts, giving up")
            nothing(BackupEnd.NoLibraryAccess)
            return Result.success()
        }
        if (picked != null) SelectedWork.libraryMisses.read()
        val vaultDir = VaultImportHold.dir(app)
        val sources = (if (picked != null) SelectedWork.sources(picked, config, items, vaultDir, BackupStores.ledger(app)) else BackupPreflight.sources(config, items, vaultDir)) ?: run {
            Log.i(TAG, "doWork: an import into the Vault is not finished, nothing is copied")
            nothing(BackupEnd.Held)
            return Result.success()
        }
        // Every file of the selection was settled without a copy (in the ledger already, or gone from the library): the set says so, no run is shown.
        if (picked != null && sources.isEmpty()) return Result.success()
        val target: BackupTarget = if (cloud != null) {
            when (val made = CloudSession.target(app, stop)) {
                is CloudSession.Made.Ready -> made.target.also { keyed = it }
                is CloudSession.Made.Cannot -> {
                    Log.w(TAG, "doWork: the cloud destination cannot be used, why=${made.why}")
                    nothing(BackupEnd.Cloud(made.why))
                    return Result.success()
                }
            }
        } else {
            try {
                SafBackupTarget(app, Uri.parse(tree!!))
            } catch (e: RuntimeException) {
                Log.w(TAG, "doWork: the destination is not a folder tree, ${e.javaClass.simpleName}")
                nothing(BackupEnd.NoAccess)
                return Result.success()
            }
        }

        val notifier = BackupNotifier(app)
        val foreground = goForeground(notifier)
        // The same engine, target and ledger for a selection: its ledger only tells the set of each row as it is written.
        val engine = BackupEngine(target, picked?.ledger(BackupStores.ledger(app)) ?: BackupStores.ledger(app), MediaStoreReader(app), config.arrangement)
        val vaultOpen = VaultImportHold.watcher(vaultDir)
        val updates = BackupThrottle(UPDATE_EVERY_MS)
        // What the run says in the log (docs/CLOUD_BACKUP.md 13.15): the plan with the network and the charger, a line a minute, the pauses.
        val runLog = BackupRunLog(
            log = { Log.i(TAG, it) },
            memory = Perf::memoryNumbers,
            network = DeviceConditions.connection(app).name.lowercase(Locale.ROOT),
            charging = if (Perf.isReady) Perf.deviceState().charging else null,
            auto = auto,
            systemStop = { if (isStopped && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stopReason else null },
        )
        // The pacer's stop test is the run's own and the Vault hold: photos moved into the Vault while it sleeps are not copied.
        val result = BackupPass.run(Perf.runner, job, { stop() || vaultOpen() }) { pacing ->
            engine.run(
                sources,
                BackupControl(
                    stop = stop,
                    progress = { p ->
                        // The notification and the page follow the run at the same pace, once a second at most.
                        if (updates.due()) {
                            setProgressAsync(workDataOf(KEY_DONE to p.done, KEY_TOTAL to p.total, KEY_BYTES to p.bytesDone, KEY_BYTES_TOTAL to p.bytesTotal))
                            if (foreground) setForegroundAsync(notifier.info(BackupNotices.of(p)))
                        }
                    },
                    hold = vaultOpen,
                    // After every file but the last: sleeps to the CPU budget; false (a pause, a stop, a Vault import) ends the run at this file boundary.
                    between = { pacing.between() },
                    // Why it said false, if the phone said pause: for uploads at once, only the battery's reasons let the files in flight finish.
                    pausedFor = { pacing.deferredFor?.let(PacerPause::kind) },
                    // The log says the pacer's own reason for a pause.
                    notes = runLog.notes { pacing.deferredFor },
                    // Swap nearly full with nothing short: one upload at a time, the full count again when it ends (a real shortage is a pause, above).
                    uploadsAllowed = { if (Perf.isReady) PacerPause.uploadsAllowed(Perf.deviceState()) else UploadSlots.MAX },
                    // Memory that runs short ends the uploads at the next look (about a second), not when a long file happens to end: the pacer is asked and gives the reason.
                    urgentPause = { if (Perf.isReady && PacerPause.memoryShort(Perf.deviceState(), job) && !pacing.mayStart()) pacing.deferredFor?.let(PacerPause::kind) else null },
                ),
            )
        }
        // The set is told how its files ended, by the destination's own word on a copy the ledger had (a bucket's check, a drive's folders) and on
        // whether the bucket's index lists what was sent: a file that is not listed is not done.
        picked?.ended(result, keyed?.let { it::isThere } ?: DrivePresence(target)::isThere, listed = { keyed?.listed() ?: true })
        val changed = BackupStores.config(app).flow.value.let { it.treeUri != tree || it.cloudTarget != cloud }
        // Why it ended, in the log's words (BackupWhy): the pacer's pause, else what WorkManager says stopped it, else a Stop or a change of destination.
        val stoppedBy = if (isStopped && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stopReason else null
        val why = BackupWhy.ending(result.end, runLog.lastPause, stoppedBy, byUser = changed || (result.end == BackupEnd.Stopped && cancelledByUser()))
        val systemStop = stoppedBy?.let { " systemStop=${BackupWhy.stopReasonName(it)}" }.orEmpty()
        Log.i(TAG, "doWork: ended ${result.end}, copied ${result.copied}, already there ${result.alreadyThere}, duplicates ${result.duplicates}, failed ${result.failed}, too big ${result.skipped}, lost ${result.lost}, damaged ${result.damaged}, remaining ${result.remaining}, why=$why$systemStop, ${runLog.closing(result.bytes)}")
        val free = when (val end = result.end) {
            is BackupEnd.Refused -> end.free
            BackupEnd.DriveFull -> target.freeBytes()
            else -> null
        }
        // A bucket keeps its own count of runs that could not reach it (reset by one that copied a file): WorkManager's attempt count grows
        // with every start of the work, whatever ended it, and says nothing of that.
        // A run that was stopped while it ended without the bucket says nothing of the bucket: it is not counted as one more that could not reach it.
        val counted = if (isStopped && result.end == BackupEnd.Cloud(CloudWhy.NO_CONNECTION)) result.copy(end = BackupEnd.Stopped) else result
        val unreachable = keyed?.noteEnd(counted) ?: 0
        val retryIn = BackupEndings.cloudRetryMinutes(result, unreachable)
        val after = BackupEndings.afterRun(result, retryIn, changed, isStopped) { minutes ->
            Log.i(TAG, "doWork: the bucket could not be reached, trying again in $minutes minutes, runs in a row=$unreachable")
            // Bound to this destination, and refused when a Stop or a change of destination came while the run was ending (its journal flush can wait a minute offline).
            if (picked != null) BackupScheduler.retrySelectedIn(app, inputData, minutes, targetId, cancelsAtStart) else
                BackupScheduler.retryIn(app, auto, minutes, forTarget = targetId, cancelsSeen = cancelsAtStart)
        }
        return when (after) {
            BackupEndings.RunAfter.STOPPED -> {
                // A cancelled job has the state CANCELLED already; one the system stopped is still running, and WorkManager runs it again.
                val byUser = changed || cancelledByUser()
                BackupEndings.toShow(result.copy(end = BackupEnd.Stopped), byUser)?.let { ended(it) }
                if (byUser) Result.success() else Result.retry()
            }
            BackupEndings.RunAfter.RETRY_QUEUED -> Result.success()
            BackupEndings.RunAfter.RETRY_REFUSED -> {
                Log.i(TAG, "doWork: a Stop or a change came first, no retry is scheduled")
                BackupEndings.toShow(result.copy(end = BackupEnd.Stopped), cancelledByUser = true)?.let { ended(it) }
                Result.success()
            }
            BackupEndings.RunAfter.SHOW -> {
                ended(result, free)
                Result.success()
            }
        }
    }

    private fun cancelledByUser(): Boolean = try {
        WorkManager.getInstance(applicationContext).getWorkInfoById(id).get()?.state == WorkInfo.State.CANCELLED
    } catch (e: Exception) {
        Log.w(TAG, "cancelledByUser: could not read the work's state, ${e.javaClass.simpleName}")
        false
    }

    /** Asked for by WorkManager when it runs this work in the foreground itself (Android 11). */
    override suspend fun getForegroundInfo(): ForegroundInfo = BackupNotifier(applicationContext).info(BackupNotices.of(null))

    /** Android may refuse (the work began in the background, or today's dataSync time is used up): it then runs as plain work. */
    private suspend fun goForeground(notifier: BackupNotifier): Boolean = try {
        setForeground(notifier.info(BackupNotices.of(null)))
        true
    } catch (e: IllegalStateException) {
        Log.w(TAG, "goForeground: not allowed now, backing up in the background, ${e.javaClass.simpleName}")
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "goForeground: refused, backing up in the background, ${e.javaClass.simpleName}")
        false
    }

    companion object {
        const val KEY_AUTO = "auto"

        /** The destination a start was asked for (the ledger id), or absent for a start that takes whatever is chosen: a start for a destination that is no longer the chosen one does nothing. */
        const val KEY_FOR_TARGET = "forTarget"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_BYTES = "bytes"
        const val KEY_BYTES_TOTAL = "bytesTotal"
        private const val TAG = "PhotoBackup"
        private const val UPDATE_EVERY_MS = 1_000L

        /** The library may fail to answer while MediaProvider restarts: tried this many times, then reported. */
        private const val MAX_LIBRARY_TRIES = 3
    }
}

/**
 * A backup's progress notification: its own quiet channel, counts only, a Stop action, and a tap opens the app. The
 * channel and both intents are made once for a run; each update only builds the text and the bar.
 */
internal class BackupNotifier(private val context: Context) {
    private val open: PendingIntent = openApp(context)
    private val stop: PendingIntent = BackupStopReceiver.pending(context)

    init {
        val channel = NotificationChannelCompat.Builder(BackupNotices.CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(BackupNotices.CHANNEL_NAME)
            .setDescription(BackupNotices.CHANNEL_DESCRIPTION)
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
    }

    fun info(n: BackupNotice): ForegroundInfo {
        val notification = NotificationCompat.Builder(context, BackupNotices.CHANNEL_ID)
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
            .addAction(0, BackupNotices.STOP, stop)
            .build()
        return ForegroundInfo(BackupNotices.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private fun openApp(context: Context): PendingIntent =
        PendingIntent.getActivity(context, 0, AppLaunch.intent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

/**
 * How the last run of the destination in view ended, for the page. Kept in the ledger too, so it is still there after
 * the app was closed; [last] is what the screen shows until it is dismissed or a new run starts.
 */
object BackupOutcomes {
    private val state = MutableStateFlow<BackupFinish?>(null)
    val last: StateFlow<BackupFinish?> = state.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Saves how a run ended and shows it. Blocking (a ledger write): off the main thread. */
    fun finished(context: Context, target: String, result: BackupResult, freeAtEnd: Long? = null, atMs: Long = System.currentTimeMillis()) {
        val finish = BackupFinish(result, atMs, freeAtEnd, seen = false, target = target)
        try {
            BackupStores.ledger(context).setFinish(target, finish)
        } catch (e: LedgerFull) {
            Log.w("PhotoBackup", "finished: the phone has no room to save how the run ended")
        }
        state.value = finish
    }

    /** Brings back an ending the page has not shown yet (the app was closed since). Blocking. */
    fun restore(context: Context, target: String) {
        if (state.value?.target == target) return
        val saved = try {
            BackupStores.ledger(context).lastFinish(target)
        } catch (e: LedgerFull) {
            null
        }
        state.value = saved?.takeIf { !it.seen }
    }

    /** The page showed it, or a new run starts: it is not shown again, here or after a restart. */
    fun consumed(context: Context) {
        val finish = state.value ?: return
        // A run that ended just now has put its own ending here: that one has not been shown, and stays.
        if (!state.compareAndSet(finish, null)) return
        val app = context.applicationContext
        scope.launch {
            try {
                // Written only for the ending that was shown: the write must not turn a newer one into a shown one.
                BackupStores.ledger(app).markFinishShown(finish.target, finish.atMs)
            } catch (e: LedgerFull) {
                Log.w("PhotoBackup", "consumed: the phone has no room to save that it was shown")
            }
        }
    }
}

/** Whether a run is going, and how far: from the work's own progress values. */
data class BackupWorkState(
    val running: Boolean = false,
    val queued: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    /**
     * When a cloud run that could not reach the bucket is run again (epoch ms), or 0 when no such retry is waiting out its delay. A retry whose
     * time has come and waits for the network or the charger is only queued ([queued]).
     */
    val retryAtMs: Long = 0,
    /**
     * When work that is queued is next due to start (epoch ms), or 0 when none waits for a time (it only waits for the network or the charger): after a slice the system ended, a
     * pause for heat or memory, or any retry WorkManager itself queued with a wait. A time in the past is no wait.
     */
    val startsAtMs: Long = 0,
    /** The run that is going is over the set of selected files ("Back up" on a selection), not over the chosen folders. */
    val selectedRunning: Boolean = false,
) {
    val active: Boolean get() = running || queued
}

object BackupScheduler {
    /** On every piece of backup work, whatever its name: Stop, the page and the open-time look all follow the tag. */
    const val TAG = "photo-backup-now"

    /** Only on a retry that waits out its own delay ([retryIn]): the page tells it apart from work that waits for the network or the charger. */
    const val TAG_RETRY = "photo-backup-retry"
    private const val UNIQUE_RETRY = "photo-backup-retry"

    /** Also on work for a selection ([startSelected] and its retry): the page tells a run over the set from a run over the folders. */
    const val TAG_SELECTED = "photo-backup-selected"
    private const val UNIQUE_NOW = "photo-backup-now"
    private const val UNIQUE_AUTO = "photo-backup-auto"
    private const val UNIQUE_SELECTED = "photo-backup-selected"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * "Back up now" and an automatic start (not on a low battery: it may wait for the charger) are two pieces of work under
     * two names, both started with KEEP, so neither ever cancels the other: a press while the automatic run waits for the
     * battery runs at once, and one while a run goes does nothing, with no step in between to go wrong. The worker lets only
     * one run be inside its work ([BackupRunning.tryEnter]); an automatic run that comes after has nothing new to do.
     */
    fun uniqueFor(auto: Boolean): String = if (auto) UNIQUE_AUTO else UNIQUE_NOW

    /**
     * "Back up now", or a run started by opening the app with the drive in ([auto]: not on a low battery). A run to the cloud also
     * waits for an unmetered network, and for the charger unless the user turned that off ([constraints]).
     */
    fun start(context: Context, auto: Boolean = false, forTarget: String? = null) {
        val app = context.applicationContext
        BackupOutcomes.consumed(app)
        // Off the main thread: the stores are read and WorkManager has its own database.
        scope.launch {
            // Every start is bound to a destination: the one it was asked for, else the one chosen now. A start that waits (for the battery, the network, the charger) and finds another
            // destination chosen when it comes to run does nothing: nobody asked for it.
            val target = forTarget ?: destinationOf(BackupStores.config(app).flow.value)
            WorkManager.getInstance(app).enqueueUniqueWork(uniqueFor(auto), ExistingWorkPolicy.KEEP, request(app, auto, forTarget = target))
        }
    }

    /**
     * "Back up" on a selection (docs/BACKUP_SELECTED.md): work that runs over the set of selected files, under the rules of "Back up now". Appended
     * under a name of its own, so it never replaces a run and a second selection goes after the first; the worker lets only one run be inside its
     * work, and a selection that finds one going is tried again after the back-off. [mobileData]: for the requests that were allowed mobile data,
     * under a second name and with any network; the others wait for an unmetered one.
     */
    fun startSelected(context: Context, forTarget: String, mobileData: Boolean) {
        val app = context.applicationContext
        BackupOutcomes.consumed(app)
        scope.launch {
            val kind = SelectedWork.kindOf(mobileData)
            WorkManager.getInstance(app).enqueueUniqueWork(uniqueSelected(kind), ExistingWorkPolicy.APPEND_OR_REPLACE, request(app, auto = false, forTarget = forTarget, selected = kind))
        }
    }

    internal fun uniqueSelected(kind: String): String = "$UNIQUE_SELECTED-$kind"

    /** The ledger id of the destination [config] has (the bucket's, else the drive's), or null when it has none. */
    internal fun destinationOf(config: BackupConfig): String? = config.cloudTarget ?: config.treeUri?.let(BackupTargetIds::saf)

    /** Whether a start that was asked for [asked] (null: for no destination in particular) may run with [current] chosen. */
    internal fun isAskedFor(asked: String?, current: String?): Boolean = asked == null || asked == current

    private fun request(app: Context, auto: Boolean, delayMinutes: Long = 0, retry: Boolean = false, forTarget: String? = null, selected: String? = null): OneTimeWorkRequest {
        val cloud = BackupStores.config(app).flow.value.isCloud
        return OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(constraints(auto, cloud = cloud, chargingOnly = CloudStores.config(app).flow.value.chargingOnly, anyNetwork = selected == SelectedWork.MOBILE))
            .setInputData(workDataOf(BackupWorker.KEY_AUTO to auto, BackupWorker.KEY_FOR_TARGET to forTarget, SelectedWork.KEY to selected))
            // A run that stopped early (the phone said pause, the library did not answer, the system ended a slice) is tried again after this
            // long, then 2x, 3x (linear), not after WorkManager's default of 30 s doubling toward hours. Fine here: the request does not need an idle phone.
            .setBackoffCriteria(BackoffPolicy.LINEAR, backoffSeconds(cloud), TimeUnit.SECONDS)
            .addTag(TAG)
            .also {
                if (selected != null) it.addTag(TAG_SELECTED)
                if (retry) it.addTag(TAG_RETRY)
                if (delayMinutes > 0) it.setInitialDelay(delayMinutes, TimeUnit.MINUTES)
            }
            .build()
    }

    /**
     * The base of WorkManager's linear back-off (wait = base x the work's start count, which grows with **every** start, whatever ended it). A drive's
     * run keeps the scan policy's two minutes. A cloud backup of many gigabytes runs in many slices (the system ends one after ten minutes, or at
     * Android 15's dataSync limit), so its base is short: the twentieth restart waits ten minutes and not forty.
     */
    internal fun backoffSeconds(cloud: Boolean): Long = if (cloud) CLOUD_BACKOFF_SECONDS else ScanPolicy.RETRY_MINUTES * 60
    private const val CLOUD_BACKOFF_SECONDS = 30L

    /**
     * A cloud run that could not reach the bucket is run again in [minutes]: a **fresh request with its own initial delay**, under a name of its
     * own, so the wait is the one the app chose (WorkManager's back-off counts every start of one piece of work and grows with it) and
     * "Back up now", which uses another name, runs at once during it. A retry still waiting is replaced: the newest wait stands. Blocking
     * (called by the worker, which then ends; a worker that replaces itself ends the same way).
     */
    internal fun retryIn(context: Context, auto: Boolean, minutes: Long, forTarget: String, cancelsSeen: Long): Boolean {
        val app = context.applicationContext
        return retryGate.enqueue(cancelsSeen, forTarget, { destinationOf(BackupStores.config(app).flow.value) }) {
            WorkManager.getInstance(app).enqueueUniqueWork(UNIQUE_RETRY, ExistingWorkPolicy.REPLACE, request(app, auto, minutes, retry = true, forTarget = forTarget))
        }
    }

    /**
     * [retryIn] for work over a selection ([input] is that work's): the retry is work for the selection again, never a run over the folders that nobody
     * asked for, through the same gate, and under a name of its own so it does not replace the wait of a run over the folders, nor that one its own.
     */
    internal fun retrySelectedIn(context: Context, input: androidx.work.Data, minutes: Long, forTarget: String, cancelsSeen: Long): Boolean {
        val app = context.applicationContext
        val kind = input.getString(SelectedWork.KEY) ?: return false
        return retryGate.enqueue(cancelsSeen, forTarget, { destinationOf(BackupStores.config(app).flow.value) }) {
            WorkManager.getInstance(app).enqueueUniqueWork(selectedRetry(kind), ExistingWorkPolicy.REPLACE, request(app, auto = false, minutes, retry = true, forTarget = forTarget, selected = kind))
        }
    }

    /** The name a selection's retry waits under, one for each kind of its work. */
    internal fun selectedRetry(kind: String): String = "$UNIQUE_RETRY-selected-$kind"

    /**
     * What makes a retry unable to beat a Stop: every cancel of the work goes through this gate and is counted, and a retry is queued through it only if no
     * cancel happened since the run that asks for it began and the destination is still the one it was asked for. Both are decided under one lock, so a Stop
     * (or a change of destination) that comes at any moment of a run's ending either cancels the retry or finds it refused.
     */
    internal val retryGate = RetryGate()

    /** How many cancels of all the work there have been ([RetryGate.cancels]): a run notes it when it begins. */
    internal fun cancelsSeen(): Long = retryGate.cancels()

    /**
     * The destination was changed or forgotten (a drive chosen, "Stop using", a bucket set up): a retry that waits for the old one is cancelled **after the change**,
     * and one that the old run is still about to ask for is refused. Blocking: off the main thread.
     */
    fun cancelRetries(context: Context) {
        val wm = WorkManager.getInstance(context.applicationContext)
        retryGate.cancelling { wm.cancelUniqueWork(UNIQUE_RETRY) }.result.get()
        for (kind in listOf(SelectedWork.WIFI, SelectedWork.MOBILE)) wm.cancelUniqueWork(selectedRetry(kind)).result.get()
        // The selections of a destination that is no longer chosen go with it, now: their list names files and that place.
        SelectedBackups.destinationChanged(context)
    }

    /** What a run waits for before it starts: a drive's run only a battery that is not low (automatic); the cloud's also an unmetered network, and the charger when asked. */
    internal fun constraints(auto: Boolean, cloud: Boolean, chargingOnly: Boolean, anyNetwork: Boolean = false): Constraints = Constraints.Builder()
        .setRequiresBatteryNotLow(auto)
        .also {
            if (cloud) {
                // [anyNetwork]: only for a selection the user allowed mobile data for, asked once with its size (docs/BACKUP_SELECTED.md).
                it.setRequiredNetworkType(if (anyNetwork) NetworkType.CONNECTED else NetworkType.UNMETERED)
                it.setRequiresCharging(chargingOnly)
            }
        }
        .build()

    /** A retry that has not started ([retryIn]) is cancelled: what it waited for is over. One that is running (the caller, or a run that began) is left alone. Blocking. */
    internal fun dropWaitingRetry(context: Context) {
        val wm = WorkManager.getInstance(context.applicationContext)
        if (wm.getWorkInfosForUniqueWork(UNIQUE_RETRY).get().any { it.state == WorkInfo.State.ENQUEUED }) wm.cancelUniqueWork(UNIQUE_RETRY)
    }

    /**
     * "When I open the app" was turned off: an automatic start that is only waiting (its retry, or the battery) is cancelled. One
     * that is running is left to finish its work (its own retry ends at the worker's check of the setting); the one exception is a
     * start that begins in the instant between the look and the cancel, which then stops at its next chunk like any cancelled run:
     * data safe, the ledger holds every file so far. The "Paused" line is Backup's alone, for both pieces of work: it goes with the
     * cancelled start only when no "Back up now" is queued or running under it. Off the main thread.
     */
    fun cancelWaitingAutomatic(context: Context) {
        val app = context.applicationContext
        scope.launch {
            val wm = WorkManager.getInstance(app)
            if (!waiting(wm.getWorkInfosForUniqueWork(UNIQUE_AUTO).get().map { it.state })) return@launch
            wm.cancelUniqueWork(UNIQUE_AUTO)
            if (clearsLine(wm.getWorkInfosForUniqueWork(UNIQUE_NOW).get().map { it.state })) Perf.status.clear(BackupPass.JOB)
        }
    }

    /**
     * The cloud's rules (the charger) were changed: work that was started under the old ones is started again under the new ones. **A rule that is
     * stricter ([stricter]: "only while charging" was turned on) stops what is running too** (it began on the battery), and one that is looser does not:
     * a running upload goes on, and only work that is still waiting (for a charger it no longer needs) is cancelled and queued again. Nothing is started
     * when nothing was active, and **nothing is started that nobody asked for**: the new start is bound to the destination this was asked for
     * ([KEY_FOR_TARGET]; a worker that finds another one does nothing), and a Stop pressed meanwhile ends it ([stops]). Off the main thread.
     */
    fun reapplyRules(context: Context, stricter: Boolean) {
        val app = context.applicationContext
        val stopsSeen = stops.get()
        scope.launch {
            val wm = WorkManager.getInstance(app)
            val infos = wm.getWorkInfosByTag(TAG).get()
            val target = BackupStores.config(app).flow.value.cloudTarget ?: return@launch
            val plan = reapplyPlan(infos.map { it.state }, stricter)
            // What is about to be cancelled, by kind: only a kind that was active is started again, so a selection's work never becomes a run over the folders.
            val again = reapplyStarts(plan, infos.filterNot { TAG_SELECTED in it.tags }.map { it.state }, infos.filter { TAG_SELECTED in it.tags }.map { it.state })
            when (plan) {
                ReapplyPlan.NOTHING -> return@launch
                ReapplyPlan.STOP_ALL -> stopAndWait(app)
                ReapplyPlan.CANCEL_WAITING -> infos.filter { waiting(listOf(it.state)) }.forEach { wm.cancelWorkById(it.id).result.get() }
            }
            if (!startsAfterReapply(stopsSeen, stops.get(), target, BackupStores.config(app).flow.value.cloudTarget)) return@launch
            if (again.folders) start(app, forTarget = target)
            SelectedBackups.afterRulesChanged(app, target, again.selection)
        }
    }

    /** Which kinds of work are started again after the rules were re-applied: each only if its own work was cancelled by [plan]. */
    internal class ReapplyStarts(val folders: Boolean, val selection: Boolean)

    internal fun reapplyStarts(plan: ReapplyPlan, folders: List<WorkInfo.State>, selection: List<WorkInfo.State>): ReapplyStarts = when (plan) {
        ReapplyPlan.NOTHING -> ReapplyStarts(folders = false, selection = false)
        ReapplyPlan.STOP_ALL -> ReapplyStarts(anyActive(folders), anyActive(selection))
        ReapplyPlan.CANCEL_WAITING -> ReapplyStarts(waiting(folders), waiting(selection))
    }

    /** What re-applying the rules does to the work in [states]. */
    internal enum class ReapplyPlan { NOTHING, STOP_ALL, CANCEL_WAITING }

    internal fun reapplyPlan(states: List<WorkInfo.State>, stricter: Boolean): ReapplyPlan = when {
        !anyActive(states) -> ReapplyPlan.NOTHING
        stricter -> ReapplyPlan.STOP_ALL
        // A looser rule leaves a run that is going alone; work that waits for what it no longer needs is queued again.
        waiting(states) -> ReapplyPlan.CANCEL_WAITING
        else -> ReapplyPlan.NOTHING
    }

    /** The new start happens only if no Stop was pressed since the rules changed and the destination is still the one they were changed for. */
    internal fun startsAfterReapply(stopsBefore: Long, stopsNow: Long, targetBefore: String?, targetNow: String?): Boolean = stopsBefore == stopsNow && targetBefore != null && targetBefore == targetNow

    /** How many times the user stopped the backup ([stop]): a re-application that began before one does not start anything after it. */
    private val stops = java.util.concurrent.atomic.AtomicLong()

    /** Whether any piece of work with these [states] is queued, blocked or running. */
    internal fun anyActive(states: List<WorkInfo.State>): Boolean = waiting(states) || states.any { it == WorkInfo.State.RUNNING }

    /** Whether any piece of work with these [states] is only waiting to start (queued, or blocked behind another). */
    internal fun waiting(states: List<WorkInfo.State>): Boolean = states.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED }

    /** Whether the "Paused" line may go with a cancelled automatic start: not while a "Back up now" with these [states] is queued or running. */
    internal fun clearsLine(nowStates: List<WorkInfo.State>): Boolean = !waiting(nowStates) && nowStates.none { it == WorkInfo.State.RUNNING }

    /** "Stop": what was copied stays, and the next run goes on from there. */
    fun stop(context: Context) {
        stopCounted { WorkManager.getInstance(context).cancelAllWorkByTag(TAG) }
        // A selection that was waiting or running stays in its set, stopped: only "Back up" on its card starts it again (docs/BACKUP_SELECTED.md).
        // Written down before this returns (one short line): a process that dies right after Stop must not find the set free to start at the next open.
        try {
            SelectedBackups.stopped(context.applicationContext)
        } catch (e: RuntimeException) {
            Log.w("PhotoBackup", "stop: the selection could not be marked stopped, ${e.javaClass.simpleName}")
        }
        // A "Paused: ..." line left by a deferred start says nothing once nothing will run.
        Perf.status.clear(BackupPass.JOB)
    }

    /** What makes a Stop a Stop: it is counted ([stops], for a re-application that is about to start work) and its cancel is issued under the gate (for a retry about to be queued). */
    internal fun stopCounted(cancelAll: () -> Unit) {
        stops.incrementAndGet()
        retryGate.cancelling(cancelAll)
    }

    internal fun stopsCount(): Long = stops.get()

    /**
     * Stops the run and returns once it has left its work, for a change that must not happen under a run (a new
     * destination, forgetting this one). Blocking: off the main thread. The run itself ends at its next chunk, and it
     * also stops by itself when the destination in the settings is not the one it started with.
     */
    fun stopAndWait(context: Context) {
        retryGate.cancelling { WorkManager.getInstance(context).cancelAllWorkByTag(TAG) }.result.get()
        Perf.status.clear(BackupPass.JOB)
        // WorkManager calls the job cancelled at once; the run is out of its last chunk only when it has left.
        if (!BackupRunning.global.awaitIdle(STOP_WAIT_MS)) Log.w("PhotoBackup", "stopAndWait: the run is still going after ${STOP_WAIT_MS / 1000} s")
    }

    /** A chunk of a slow card can take a few seconds; a run that has not left after this is not waited for any more. */
    private const val STOP_WAIT_MS = 30_000L

    fun state(context: Context): Flow<BackupWorkState> = WorkManager.getInstance(context).getWorkInfosByTagFlow(TAG).map { infos ->
        val running = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
        val queued = infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
        val p = running?.progress
        val work = infos.map { RetryWork(it.state, it.tags, it.runAttemptCount, it.nextScheduleTimeMillis) }
        val retryAt = if (running != null) 0L else retryAtOf(work)
        val startsAt = if (running != null) 0L else startsAtOf(work)
        BackupWorkState(
            running = running != null,
            queued = queued && running == null,
            done = p?.getInt(BackupWorker.KEY_DONE, 0) ?: 0,
            total = p?.getInt(BackupWorker.KEY_TOTAL, 0) ?: 0,
            bytesDone = p?.getLong(BackupWorker.KEY_BYTES, 0) ?: 0,
            bytesTotal = p?.getLong(BackupWorker.KEY_BYTES_TOTAL, 0) ?: 0,
            retryAtMs = retryAt,
            startsAtMs = startsAt,
            selectedRunning = running != null && TAG_SELECTED in running.tags,
        )
    }

    /** What the page needs of a piece of work to tell a retry that is waiting out its delay from work that only waits for the network or the charger. */
    internal class RetryWork(val state: WorkInfo.State, val tags: Set<String>, val runAttemptCount: Int, val nextScheduleMs: Long)

    /** When the next queued piece of work is due to start (epoch ms), or 0: the earliest time of work that waits ([WorkInfo.State.ENQUEUED]); one with no time of its own has none. */
    internal fun startsAtOf(work: List<RetryWork>): Long =
        work.filter { it.state == WorkInfo.State.ENQUEUED }.minOfOrNull { it.nextScheduleMs }?.takeIf { it != Long.MAX_VALUE } ?: 0L

    /**
     * When the app's own retry that is still inside its delay is run (epoch ms), or 0. **Only work that has not started yet counts** (`runAttemptCount == 0`):
     * the retry's tag stays on it for its whole life, so after it reached the bucket and WorkManager's own back-off queued it again (heat, memory, battery, a
     * pacing stop) it is no longer a retry for a bucket that could not be reached, and the card must not say so.
     */
    internal fun retryAtOf(work: List<RetryWork>): Long =
        work.filter { it.state == WorkInfo.State.ENQUEUED && TAG_RETRY in it.tags && it.runAttemptCount == 0 }.minOfOrNull { it.nextScheduleMs }?.takeIf { it != Long.MAX_VALUE } ?: 0L
}

/**
 * The order that lets a Stop win against a retry ([BackupScheduler.retryGate]): [cancelling] counts a cancel and issues it under the lock; [enqueue] queues a
 * retry under the same lock only when no cancel was counted since [seen] and the destination is still [forTarget].
 */
internal class RetryGate {
    private val lock = Any()
    private var cancels = 0L

    fun cancels(): Long = synchronized(lock) { cancels }

    /** Counts a cancel and issues it ([cancel] must only start it: what it returns is waited for outside the lock). */
    fun <T> cancelling(cancel: () -> T): T = synchronized(lock) {
        cancels++
        cancel()
    }

    /** Runs [queue] unless a cancel happened since [seen] or the destination ([current]) is no longer [forTarget]. True when it ran. */
    fun enqueue(seen: Long, forTarget: String, current: () -> String?, queue: () -> Unit): Boolean = synchronized(lock) {
        if (cancels != seen || current() != forTarget) return false
        queue()
        true
    }
}

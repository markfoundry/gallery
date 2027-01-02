@file:OptIn(SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud.removal

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.backup.cloud.library.CloudCaches
import com.markfoundry.gallery.backup.cloud.library.DeviceLink
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.backup.cloud.restore.RestoreWiring
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.ml.logStop
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.PurgePause
import com.markfoundry.sealedbucket.backup.cloud.RemovalAction
import com.markfoundry.sealedbucket.backup.cloud.RemovalEnd
import com.markfoundry.sealedbucket.backup.cloud.RemovalRow
import com.markfoundry.sealedbucket.backup.cloud.RemovalRun
import com.markfoundry.sealedbucket.backup.cloud.RemovalSettled
import com.markfoundry.sealedbucket.backup.cloud.RemovalStep
import com.markfoundry.sealedbucket.backup.cloud.Removals
import com.markfoundry.sealedbucket.backup.cloud.Repository
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import com.markfoundry.sealedbucket.backup.cloud.engine.KeyPresence
import com.markfoundry.sealedbucket.backup.cloud.engine.keyPresence
import com.markfoundry.sealedbucket.backup.cloud.engine.seenFormat
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The rules of the work that applies deletes (docs/CLOUD_BACKUP.md section 14): when it runs at all, whether it also looks for items to erase, what a
 * run's end means for the card, and whether the work is asked for again. Pure, so each is a unit test.
 */
internal object CloudDeleteGate {
    /** Tries of one piece of work before it gives way to the next trigger (a backup's end, the app's start, a new request). */
    const val MAX_ATTEMPTS = 5

    /** The cloud is looked at for items to erase at most this often when nothing else waits: an item is due for a whole day before it may go. */
    const val LOOK_EVERY_MS = 86_400_000L

    /** The marker version from which a cloud may hold deleted items. */
    const val FORMAT_WITH_DELETES = 2

    enum class Skip {
        /** No cloud is the backup's destination, or its key is not on this phone: there is nothing to apply and nothing to erase. */
        NOT_SET_UP,

        /** Not on an unmetered network: a delete waits for one (owner decision D12). */
        NOT_UNMETERED,
    }

    /** Why this work does nothing now, asked before anything is opened; null: go on. */
    fun skip(isCloud: Boolean, hasKey: Boolean, link: Link): Skip? = when {
        !isCloud || !hasKey -> Skip.NOT_SET_UP
        link != Link.UNMETERED -> Skip.NOT_UNMETERED
        else -> null
    }

    /**
     * Whether this run also looks for items to erase: only in a cloud this phone saw hold deletes (a cloud nobody deleted from is never read for
     * it; what was seen that cannot be read now, null, is no such answer), and at most once in [LOOK_EVERY_MS]. A clock that went back looks again.
     */
    fun looks(sawFormat: Int?, lookedAtMs: Long, nowMs: Long): Boolean = (sawFormat == null || sawFormat >= FORMAT_WITH_DELETES) && (nowMs - lookedAtMs >= LOOK_EVERY_MS || nowMs < lookedAtMs)

    /** A stop asked between two items: the work was stopped, or the phone left the unmetered network. */
    fun stops(workStopped: Boolean, link: Link): Boolean = workStopped || link != Link.UNMETERED

    /** What the card says waits for, after a run that ended with [end]. */
    fun waitOf(end: RemovalEnd): DeleteWait = when (end) {
        RemovalEnd.BUSY -> DeleteWait.BUSY
        RemovalEnd.CANNOT -> DeleteWait.CANNOT
        RemovalEnd.WAITING_FOR_TIME -> DeleteWait.TIME
        RemovalEnd.WAITING_FOR_MARKER -> DeleteWait.CONFIRM
        // Done, not reached, and any end this build does not know: what is left waits for the next run, and nothing is said to be done.
        else -> DeleteWait.NETWORK
    }

    /**
     * Whether the work is asked for again after its back-off. A run that could not go on now (a backup or a restore going, the cloud not reached, its
     * time or its confirmation missing) or that was stopped: yes, up to [MAX_ATTEMPTS]. One that ended, or that the cloud refused: no (a refusal
     * does not change by asking again; the request stays saved and the card says why).
     */
    fun again(end: RemovalEnd?, stopped: Boolean, attempt: Int): Boolean =
        attempt + 1 < MAX_ATTEMPTS && (stopped || (end != null && end != RemovalEnd.DONE && end != RemovalEnd.CANNOT))

    /**
     * What the run did, for the card. [deleted]: the ids it settled as deleted; [gone]: the ids whose time has come or whose objects are gone.
     * A deleted id whose time has not come is held; one whose time has come is being erased. Only what the purge says is gone is called erased,
     * and with a key that cannot erase nothing is.
     */
    fun result(run: RemovalRun, deleted: Set<String>, gone: Set<String>, holdDays: Int, sizeOf: (String) -> Long?): DeleteResult {
        val held = deleted - gone
        val purge = run.purge
        val erased = if (purge == null || purge.cannotErase) emptyList() else purge.erased
        return DeleteResult(
            held = held.size, heldBytes = CloudDeleteRules.bytesOf(held, sizeOf), holdDays = holdDays, erasing = (deleted intersect gone).size,
            erased = erased.size, erasedBytes = CloudDeleteRules.bytesOf(erased, sizeOf), putBack = run.putBack, putBackElsewhere = run.putBackElsewhere,
            erasedElsewhere = run.erasedElsewhere, erasedBefore = run.erasedBefore, tooLate = run.tooLate,
            cannotErase = purge?.cannotErase == true, erasePaused = purge?.paused == PurgePause.INDEX,
        )
    }

    /**
     * What waits in [rows], for the card. Cancel takes back exactly the deletes and erases no run has started on: an item a run has taken (its
     * line is recorded, or it is marked) is not one, and neither is any put back (the card's Cancel never drops one).
     */
    fun state(rows: List<RemovalRow>, wait: DeleteWait, refused: CloudWhy?, result: DeleteResult?): DeletesState {
        val (putBackRows, deleteRows) = rows.partition { it.action == RemovalAction.PUT_BACK }
        val cancellable = deleteRows.sumOf { r -> r.items.count { it.step == RemovalStep.QUEUED && it.wrote == null && !it.claimed } }
        // What a run has taken may be in the cloud already (a run that stored the line and then lost the cloud leaves it marked): never "not sent".
        val begun = deleteRows.sumOf { r -> r.items.count { it.step == RemovalStep.MARKED || it.wrote != null } }
        return DeletesState(deleteRows.sumOf { it.items.size }, putBackRows.sumOf { it.items.size }, cancellable, wait, refused, result, begun)
    }
}

/**
 * What a settled removal tells this phone (the package's port): a restore that waits for a deleted item ends it as deleted and never fetches it,
 * and the saved thumbnail and copy of an item whose time has come go now. Both are also found out by the next read of the cloud's list; neither
 * waits for it here. What either throws is logged by its kind and does not undo the removal. Told after the writer's run ended, also one that
 * failed: both answers ask the package again, which nothing may do from inside a run. The ids are kept for the run's result.
 */
internal class DeleteSettled(private val endRestores: (Set<String>) -> Unit, private val forgetSaved: (Set<String>) -> Unit) : RemovalSettled {
    val deleted = LinkedHashSet<String>()
    val gone = LinkedHashSet<String>()

    override fun deleted(ids: Set<String>) {
        deleted += ids
        quietly("deleted") { endRestores(ids) }
    }

    override fun gone(ids: Set<String>) {
        gone += ids
        quietly("gone") { forgetSaved(ids) }
    }

    private inline fun quietly(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: IOException) {
            Log.w(TAG, "$what: could not settle on this phone, ${e.javaClass.simpleName}")
        } catch (e: RuntimeException) {
            Log.w(TAG, "$what: could not settle on this phone, ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "CloudDelete"
    }
}

/** The process's one state of what waits and what the last run did: the card reads it, and a request, a cancel and a run's end publish it. */
object CloudDeleteStatus {
    private val _state = MutableStateFlow(DeletesState())
    val state: StateFlow<DeletesState> get() = _state
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The notes of the destination in use, or null when nothing could start from what is saved. Reads the sealed key: off the main thread. */
    internal fun notes(app: Context, repository: Repository = CloudSession.phoneRepository(app)): DeleteNotes? =
        repository.stamp()?.let { DeleteNotes(File(app.noBackupFilesDir, DeleteNotes.FILE_NAME), it) }

    /** Reads the saved requests and notes again, on a thread of its own. */
    fun refreshSoon(context: Context) {
        val app = context.applicationContext
        scope.launch { refresh(app) }
    }

    /** [refreshSoon], done before it returns. Blocking. */
    internal fun refresh(app: Context) {
        try {
            val repository = CloudSession.phoneRepository(app)
            _state.value = CloudDeleteRun.state(repository, BackupStores.ledgerOnUse(app), notes(app, repository))
        } catch (e: IOException) {
            Log.w("CloudDelete", "refresh: the saved requests could not be read, ${e.javaClass.simpleName}")
        }
    }
}

/**
 * Applies the saved deletes and erases what is due: the one place in the app that runs the package's writer. As WorkManager work on an unmetered
 * network with a battery that is not low, asked for after a request, after a backup run or a restore ended and at app start ([CloudDeleteScheduler]). It never
 * runs beside a backup or a restore (the writer ends as busy, and the work is asked for again after its back-off), only while the phone says its network is unmetered, and it
 * asks the mobile backup's consent and limit nothing: it is not a backup run. Logs counts and enum names only.
 */
class CloudDeleteWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        val end = try {
            run(app)
        } catch (e: IOException) {
            Log.w(TAG, "doWork: could not run, ${e.javaClass.simpleName}")
            RemovalEnd.UNREACHABLE
        }
        logStop(TAG)
        CloudDeleteStatus.refresh(app)
        if (CloudDeleteGate.again(end, isStopped, runAttemptCount)) Result.retry() else Result.success()
    }

    /** One run, or null when there was nothing to run. */
    private fun run(app: Context): RemovalEnd? {
        val isCloud = BackupStores.config(app).flow.value.isCloud
        val skip = CloudDeleteGate.skip(isCloud, hasKey = isCloud && CloudSession.phoneRepository(app).keyPresence() != KeyPresence.NONE, DeviceLink.now(app))
        if (skip != null) {
            Log.i(TAG, "doWork: nothing done, $skip")
            return null
        }
        val gate = CloudDeleteScheduler.gate
        // A destination that is being forgotten is not run against: asked again after the back-off, the work finds no cloud and ends.
        return gate.within({ RemovalEnd.BUSY.also { Log.i(TAG, "doWork: the destination is being forgotten, nothing done") } }) {
            val repository = CloudSession.phoneRepository(app)
            val notes = CloudDeleteStatus.notes(app, repository) ?: return@within null
            val settled = DeleteSettled(
                endRestores = { ids ->
                    RestoreWiring.job(app).endDeleted(ids)
                    RestoreScheduler.refresh(app)
                },
                forgetSaved = { ids -> repository.forgetGone(ids, CloudCaches.cap(app)) },
            )
            val stop = { CloudDeleteGate.stops(isStopped || gate.closing, DeviceLink.now(app)) }
            val ledger = BackupStores.ledgerOnUse(app)
            // The deleted items that still have a file on this phone stay listed after an erase, so their notes stay.
            val filed = { CloudStores.currentBucket(app)?.let { filedDeletes(ledger, it) } }
            CloudDeleteRun.once(repository, ledger, notes, settled, repository::seenFormat, System.currentTimeMillis(), stop, filed)
        }
    }

    private companion object {
        const val TAG = "CloudDelete"
    }
}

/**
 * One run of the package's writer over [repository], and what it did noted for the card: the body of the work, over nothing of Android, so the
 * app's tests run it against a fake cloud. [sawFormat]: the marker version this phone saw the cloud hold (read when the writer is open);
 * [stop] is asked all through the run, and ends the request in flight. The caller is inside [CloudDeleteScheduler.gate], so the notes are
 * written before a forget of the destination clears them, never after.
 */
internal object CloudDeleteRun {
    private const val TAG = "CloudDelete"

    /** What waits and what the last run did, read from the saved requests and [notes]; nothing when the destination cannot be used now. */
    fun state(repository: Repository, ledger: BackupLedger, notes: DeleteNotes?): DeletesState {
        val made = repository.removals(ledger)
        if (notes == null || made !is Repository.RemovalsOpen.Ready) return DeletesState()
        return made.use {
            val (wait, refused) = notes.wait()
            CloudDeleteGate.state(it.removals.pending(), wait, refused, notes.result())
        }
    }

    /**
     * The ids whose notes nothing shows any more: put back ([askedBack], only when the run put back every one of them), or [erased] with no file on
     * this phone ([filed], null: not known, so none). One still queued keeps its note.
     */
    fun spent(askedBack: Set<String>, putBack: Int, queued: Set<String>, erased: List<String>, filed: Set<String>?): Set<String> {
        val back = askedBack.takeIf { putBack == it.size }.orEmpty()
        val gone = filed?.let { f -> erased.filterNot(f::contains) }.orEmpty()
        return (back + gone) - queued
    }

    private fun queued(removals: Removals, only: RemovalAction? = null): Set<String> =
        removals.pending().filter { only == null || it.action == only }.flatMapTo(HashSet()) { row -> row.items.map { it.id } }

    fun once(repository: Repository, ledger: BackupLedger, notes: DeleteNotes, settled: DeleteSettled, sawFormat: () -> Int?, nowMs: Long, stop: () -> Boolean, filed: () -> Set<String>? = { null }): RemovalEnd =
        when (val made = repository.removals(ledger, settled, stop)) {
            is Repository.RemovalsOpen.Cannot -> {
                Log.i(TAG, "run: the destination cannot be used, why=${made.why}")
                notes.ran(DeleteWait.CANNOT, made.why, null, null)
                RemovalEnd.CANNOT
            }
            is Repository.RemovalsOpen.Ready -> made.use {
                val looks = CloudDeleteGate.looks(sawFormat(), notes.lookedAtMs(), nowMs)
                val askedBack = queued(it.removals, RemovalAction.PUT_BACK)
                val ran = it.removals.run(purge = looks, stop = stop)
                val result = CloudDeleteGate.result(ran, settled.deleted, settled.gone, CloudDeleteRules.HOLD_DAYS) { id -> notes.sizeOf(id)?.first }
                // The look is counted only when it was taken: a run that could not reach the cloud looks again at the next trigger.
                // What the look for items to erase found is noted for the list of deleted items; a look that was paused found nothing out.
                ran.purge?.takeIf { p -> p.paused == null }?.let { p -> notes.purged(p.erased.takeUnless { p.cannotErase }.orEmpty(), p.kept.mapValues { (_, t) -> t.atMs to t.purgeAfterMs }, p.cannotErase) }
                notes.ran(CloudDeleteGate.waitOf(ran.end), ran.why, result, nowMs.takeIf { looks && ran.end == RemovalEnd.DONE && ran.purge?.paused == null })
                // After the result, which reads the sizes.
                val erased = ran.purge?.takeUnless { p -> p.cannotErase }?.erased.orEmpty()
                if (askedBack.isNotEmpty() || erased.isNotEmpty()) notes.forget(spent(askedBack, ran.putBack, queued(it.removals), erased, filed()))
                Log.i(TAG, "run: ended ${ran.end}, held ${result.held}, erasing ${result.erasing}, erased ${result.erased}, put back ${result.putBack}, waiting ${ran.waiting}")
                ran.end
            }
        }
}

/**
 * Asks for [CloudDeleteWorker]: one piece of unique work, which waits for an unmetered network and a battery that is not low, with a linear
 * back-off. A request while one runs is run after it, so a delete asked during a run is not left for hours.
 */
object CloudDeleteScheduler {
    const val UNIQUE = "cloud-delete"
    internal const val BACKOFF_SECONDS = 120L

    /** A run that is told to stop ends at its next request; one that has not left after this is not waited for any more. */
    internal const val STOP_WAIT_MS = 30_000L

    /** Everything that opens the saved requests goes in through it; a forget of the destination holds it ([stopAndHold]). */
    internal val gate = DeleteRunGate()

    internal fun constraints(): Constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build()

    internal fun request(): OneTimeWorkRequest = OneTimeWorkRequestBuilder<CloudDeleteWorker>()
        .setConstraints(constraints())
        .setBackoffCriteria(BackoffPolicy.LINEAR, BACKOFF_SECONDS, TimeUnit.SECONDS)
        .build()

    /** After a request, after a backup run or a restore ended, at app start. Never runs anything here: the work does, when its constraints hold. */
    fun ask(context: Context) {
        val app = context.applicationContext
        runCatching { WorkManager.getInstance(app).enqueueUniqueWork(UNIQUE, ExistingWorkPolicy.APPEND_OR_REPLACE, request()) }
            .onFailure { Log.w("CloudDelete", "ask: could not enqueue, ${it.javaClass.simpleName}") }
    }

    /**
     * Stop using, a new destination: the work is cancelled, **nothing that opens the saved requests starts from here on**, and a run that is
     * inside is waited for. True once none is; false when it did not leave in [STOP_WAIT_MS]. **Always followed by [release]**, once the
     * destination's files are gone (or were left). Blocking: off the main thread.
     */
    fun stopAndHold(context: Context): Boolean {
        val app = context.applicationContext
        return gate.hold(STOP_WAIT_MS) {
            runCatching { WorkManager.getInstance(app).cancelUniqueWork(UNIQUE).result.get() }
                .onFailure { Log.w("CloudDelete", "stopAndHold: could not cancel the work, ${it.javaClass.simpleName}") }
        }.also { if (!it) Log.w("CloudDelete", "stopAndHold: the run is still inside after the wait") }
    }

    fun release() = gate.release()

    /** App start: only with a cloud as the destination. Read off the main thread. */
    fun atStart(context: Context) {
        val app = context.applicationContext
        Thread({ if (BackupStores.config(app).flow.value.isCloud) ask(app) }, "cloud-delete-start").apply { isDaemon = true }.start()
    }
}

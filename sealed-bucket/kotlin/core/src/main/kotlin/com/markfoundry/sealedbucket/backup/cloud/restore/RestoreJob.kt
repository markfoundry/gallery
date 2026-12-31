package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.BackupRunning
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreCheck
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreState
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext

/**
 * What one run reads from, closed with the scope it was opened in: the bucket, its list and the id a backup gives a library file, under the destination's
 * stamp. Only the package opens one ([RestoreJob.open]); a host reads its [stamp] and [targetId] and hands it back to the job.
 */
class RestoreSession internal constructor(
    val stamp: String,
    val targetId: String,
    internal val bucket: BucketReader,
    list: () -> RestoreList,
    internal val idOf: (BackupSource) -> String,
) {
    internal val list: RestoreList by lazy(list)
}

sealed interface RestoreOpen {
    class Ready internal constructor(val session: RestoreSession) : RestoreOpen

    /** [why] null: the saved files could not be read now (a pause, not a refusal). */
    class Cannot(val why: CloudWhy?) : RestoreOpen
}

/**
 * The restore to the phone of one destination (design 2.5): its queue file (`cloud-restore.json` in the host's kept folder) and one engine run over
 * a read-only session. Scheduling, the host's own gates and the notices are the host's.
 *
 * The queue's own operations need **no key and no network** (the card works without either): they read the queue whatever its stamp and keep the
 * file's own stamp on a save. A host with gates of its own between opening a run and its engine (the app: a newer tap owns the queue, a run
 * still ending is waited for) uses the steps: [open], [queueOf], [runIn] over the session, and [beginIn] for a session's stamp. A host with none
 * uses the two whole calls, [begin] and [run]. **One run at a time is the host's to keep**: a second run while one goes finds the process's
 * flag taken and saves the queue as paused for a backup. A run never goes while a backup does ([BackupRunning.global], owner decision 8).
 * Blocking: off the main thread, but [check].
 */
class RestoreJob internal constructor(
    private val file: File,
    private val phone: () -> PhoneSide,
    private val ledger: BackupLedger,
    private val log: CoreLog,
    private val opener: (CoroutineScope) -> RestoreOpen,
) {
    private fun keyless() = RestoreQueueFile(file, null)

    private fun of(session: RestoreSession) = RestoreQueueFile(file, session.stamp)

    /** The queue as saved, whatever its stamp; null: none. */
    fun state(): RestoreState? = keyless().load()?.state()

    /** The user's Stop: what is done stays done. Null: no queue. */
    fun stop(): RestoreState? = keyless().stop()?.state()

    /** Continue after a pause, a stop, no room or a refusal: going again (the host starts the run). Null: no queue. */
    fun continueNow(): RestoreState? = keyless().continueNow()?.state()

    /** Try again: the failed items only are going again. Null: no queue. */
    fun retryFailed(): RestoreState? = keyless().retryFailed()?.state()

    /** A run that did not go on: a queue still going waits for Continue with [status] ([refused] for [RestoreStatus.REFUSED]). Null: no queue. */
    fun pause(status: RestoreStatus, refused: CloudWhy? = null): RestoreState? = keyless().pause(status, refused)?.state()

    /**
     * A removal settled ([ids] were deleted from the backup): the items of them that are not on the phone yet end as deleted and are never fetched. A
     * restore finds the same out by itself from a list read whole; this does not wait for one. Null: no queue. Call with no run going.
     */
    fun endDeleted(ids: Set<String>): RestoreState? = keyless().endDeleted(ids)?.state()

    /**
     * Forgets the queue: first every hidden row it names ([phone] deletes only a hidden row of this app, so a published file stays), then the file. A
     * row that will not go is left to the phone (Android removes forgotten hidden rows after about a week). Throws [IOException] when the file stays.
     * Call with no run going.
     */
    fun clear(phone: PhoneSide) = forgetQueue(file, phone)

    /** A read-only session of the destination, closed when [scope] ends (its keys wiped), or why there is none. Reads the saved files. */
    fun open(scope: CoroutineScope): RestoreOpen = opener(scope)

    /** The queue of [session]'s stamp, or null: none, or one another destination left (it never runs here). */
    fun queueOf(session: RestoreSession): RestoreState? = of(session).load()?.state()

    /**
     * A new queue of [items] (object id and size, the user's order) for [session]'s stamp, going. A queue another destination left is forgotten first,
     * its hidden rows before the file ([clear] with [phone], made only then). Null: a queue of this destination that has not ended is here. Throws
     * [IOException] when the old file cannot be removed or the new queue cannot be written.
     */
    fun beginIn(session: RestoreSession, items: List<Pair<String, Long>>, allowMetered: Boolean, phone: () -> PhoneSide): RestoreState? {
        if (keyless().load() != null && of(session).load() == null) clear(phone())
        return of(session).begin(items, allowMetered)?.state()
    }

    /**
     * The sheet's numbers and refusals for [chosen] ([RestoreFacts.chosen]): the phone's access and free space, then [backupActive] (backup work
     * running or queued) and whether a restore is queued (a queue that has not ended, or [restoreWorkActive]), read in that order on an IO thread.
     */
    suspend fun check(chosen: List<Chosen>, backupActive: () -> Boolean, restoreWorkActive: () -> Boolean): RestoreCheck = withContext(Dispatchers.IO) {
        val p = phone()
        val facts = RestoreFacts(
            seesEverything = p.seesEverything(),
            readsOriginals = p.readsOriginals(),
            freeBytes = p.freeBytes(),
            backupActive = backupActive(),
            restoreQueued = state()?.let { it.status != RestoreStatus.DONE } == true || restoreWorkActive(),
        )
        RestoreFacts.check(chosen, facts)
    }

    /**
     * One engine run of [session]'s queue to the phone, recording in the ledger of its destination; [onState] after every save. Call [queueOf] first:
     * with no queue of that stamp this answers an empty [RestoreState]. The session stays the caller's to end.
     */
    fun runIn(session: RestoreSession, stop: () -> RestoreStop?, onState: (RestoreState) -> Unit = {}): RestoreState =
        RestoreEngine(
            queue = of(session),
            bucket = session.bucket,
            phone = phone(),
            ledger = LedgerOf(ledger, session.targetId),
            entryOf = { id -> session.list.entry(id) },
            idOf = session.idOf,
            stop = stop,
            // The one flag of the process: never while a backup runs (the engine saves the queue as paused for it).
            running = BackupRunning.global,
            onState = onState,
            log = log,
            deletedOnPurpose = { id -> session.list.deleted(id) },
        ).run()

    sealed interface Run {
        class Ended(val state: RestoreState) : Run
        class Cannot(val why: CloudWhy?) : Run
        data object NoQueue : Run
    }

    /**
     * [beginIn] for the stamp of now, over a session of its own that is ended before this returns (its keys are wiped a moment after, on the
     * session's close thread). False: the destination cannot be read now, or a queue of it that has not ended is here. Throws [IOException] as
     * [beginIn] does.
     */
    fun begin(items: List<Pair<String, Long>>, allowMetered: Boolean, phone: () -> PhoneSide): Boolean = within(CoroutineScope(Job())) { session ->
        session != null && beginIn(session, items, allowMetered, phone) != null
    }

    /**
     * One engine run over a read-only session that is ended when this returns, or when [scope] ends first (its keys are wiped a moment after, on
     * the session's close thread). When the destination cannot be read, a queue still going waits for Continue as the app's run leaves it:
     * refused with the reason, or paused by the system when there is none (a save that fails leaves it as it was). Blocking.
     */
    fun run(scope: CoroutineScope, stop: () -> RestoreStop?, onState: (RestoreState) -> Unit = {}): Run {
        var why: CloudWhy? = null
        return within(scope, { why = it }) { session ->
            when {
                session == null -> Run.Cannot(why).also { settle(why) }
                queueOf(session) == null -> Run.NoQueue
                else -> Run.Ended(runIn(session, stop, onState))
            }
        }
    }

    private fun settle(why: CloudWhy?) {
        try {
            pause(if (why == null) RestoreStatus.PAUSED_SYSTEM else RestoreStatus.REFUSED, why)
        } catch (e: IOException) {
            // The queue stays as it was saved: the next look or run settles it.
        }
    }

    /** [block] over a session opened in a child of [scope] (null when it cannot be had, [cannot] told why), ended on every way out. */
    private inline fun <T> within(scope: CoroutineScope, cannot: (CloudWhy?) -> Unit = {}, block: (RestoreSession?) -> T): T {
        val own = Job(scope.coroutineContext[Job])
        try {
            val session = when (val opened = open(CoroutineScope(scope.coroutineContext + own))) {
                is RestoreOpen.Ready -> opened.session
                is RestoreOpen.Cannot -> null.also { cannot(opened.why) }
            }
            return block(session)
        } finally {
            own.cancel()
        }
    }
}

/**
 * The queue in [file] forgotten, whatever its stamp: first every hidden row it names ([phone] deletes only a hidden row of the host's own, so a
 * published file stays), then the file. Throws [IOException] when the file stays. Clear, a new queue and Stop using share it.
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

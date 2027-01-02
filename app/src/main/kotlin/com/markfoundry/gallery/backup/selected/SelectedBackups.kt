package com.markfoundry.gallery.backup.selected

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.markfoundry.gallery.backup.BackupScheduler
import com.markfoundry.gallery.backup.BackupStatus
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.SelectedPark
import com.markfoundry.gallery.backup.VaultImportHold
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.library.DeviceLink
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.log.Log
import com.markfoundry.sealedbucket.backup.LedgerFacts
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.cloud.engine.lostFiles
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.domain.BackupRecord
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * "Back up" for exactly the items of a selection, the phone's copies kept (docs/BACKUP_SELECTED.md). A request is written down
 * ([FileSelectedStore]) and run by the backup worker ([SelectedWork]) under the rules of "Back up now": one run at a time, the battery, heat
 * and memory rules, an unmetered network for a bucket unless mobile data was allowed for the request.
 *
 * For a caller that waits on a request ("Move to cloud"): [ask] gives its id, [progress] follows it, [await] returns once no file of it waits
 * to be copied, and [SelectedProgress.outcomeOf] says how each ended. Only [SelectedOutcome.Done] is backed up: a file sent to a bucket whose
 * index could not be updated is [SelectedOutcome.NotListed] ([SelectedProgress.flushFailed]) and must not be relied on.
 */
object SelectedBackups {
    private const val TAG = "BackupSelected"
    private const val FILE = "backup-selected.log"

    @Volatile private var store: SelectedStore? = null

    /** The phone's set, read once per process. Opens a file: off the main thread. */
    fun store(context: Context): SelectedStore = store ?: synchronized(this) {
        store ?: FileSelectedStore(File(context.applicationContext.noBackupFilesDir, FILE)).also { store = it }
    }

    /** What [ask] did: its [plan], and for a selection that goes ([AskPlan.Go]) the id of its request. */
    class Answer(val plan: AskPlan, val requestId: String? = null)

    /**
     * A tap on "Back up" for [chosen]. [library]: the whole library, as the screen has it. [covered]: the item is blurred and not shown now.
     * [mobileData]: the answer to [AskPlan.MobileData], null before it was asked. A selection that goes ([AskPlan.Go]) is in the set, on disk, when
     * this returns, and its work has been handed to WorkManager, which queues it on its own thread a moment later: a kill in between leaves a set
     * without work, which [onAppOpened] queues again. [library] may be the screen's kept list: "already backed up" is judged on the size and
     * modified time it has there, and the run reads the library again. Blocking: off the main thread.
     */
    fun ask(context: Context, chosen: List<MediaItem>, library: List<MediaItem>, covered: (MediaItem) -> Boolean, mobileData: Boolean? = null): Answer {
        val app = context.applicationContext
        val config = BackupStores.config(app).flow.value
        val target = BackupScheduler.destinationOf(config) ?: return Answer(AskPlan.NoDestination)
        val facts = try {
            factsOf(app, config, target, library, covered)
        } catch (e: LedgerFull) {
            return Answer(AskPlan.PhoneFull)
        } catch (e: SQLiteException) {
            Log.w(TAG, "ask: the backup's list could not be read, ${e.javaClass.simpleName}")
            return Answer(AskPlan.PhoneFull)
        }
        val plan = SelectedAsk.plan(chosen, facts, mobileData)
        if (plan !is AskPlan.Go) return Answer(plan)
        val store = store(app)
        store.keepOnly(target)
        val request = SelectedRequest(UUID.randomUUID().toString(), target, plan.sorted.items.size, plan.sorted.already.size, plan.mobileData, System.currentTimeMillis())
        if (!store.add(request, plan.sorted.items)) return Answer(AskPlan.PhoneFull)
        Log.i(TAG, "ask: ${plan.sorted.items.size} selected files to back up, ${plan.sorted.already.size} backed up already, ${plan.sorted.refused.size} left out, queued=${plan.queued}, mobileData=${plan.mobileData}")
        queue(app).queue(target)
        return Answer(plan, request.id)
    }

    private fun factsOf(app: Context, config: BackupConfig, target: String, library: List<MediaItem>, covered: (MediaItem) -> Boolean): AskFacts {
        val ledger = BackupStores.ledger(app)
        // A bucket's copy counts unless its last check found the object missing, as on the Back up page; a drive is not woken for a tap.
        // With the list not known, no copy in the bucket is vouched for: the run looks at what was picked again.
        val there: ((BackupRecord) -> Boolean)? = if (!config.isCloud) {
            null
        } else {
            val lost = CloudSession.phoneRepository(app).lostFiles()
            if (lost == null) ({ false }) else BackupStatus.cloudPresence(lost)
        }
        val word = LedgerFacts.of(ledger, target)
        return AskFacts(
            config = config,
            library = library,
            covered = covered,
            records = word.records,
            skipped = word.skipped,
            removed = word.removed,
            isThere = there ?: { true },
            link = DeviceLink.now(app),
            restoring = RestoreScheduler.state.value.status == RestoreStatus.GOING,
            vaultImport = VaultImportHold.isOpen(app),
            runGoing = runGoing(app),
        )
    }

    private fun workStates(app: Context, tag: String): List<WorkInfo.State> = try {
        WorkManager.getInstance(app).getWorkInfosByTag(tag).get().map { it.state }
    } catch (e: Exception) {
        emptyList()
    }

    private fun runGoing(app: Context): Boolean = workStates(app, BackupScheduler.TAG).any { it == WorkInfo.State.RUNNING }

    /**
     * The app came to the front: a set that waits with no work queued for it (a kill came between writing a request and queueing its work) is
     * started again, unless the user stopped it ([SelectedQueue.onAppOpened]). Blocking: off the main thread.
     */
    fun onAppOpened(context: Context) {
        val app = context.applicationContext
        val target = BackupScheduler.destinationOf(BackupStores.config(app).flow.value) ?: return
        if (queue(app).onAppOpened(target, BackupScheduler.anyActive(workStates(app, BackupScheduler.TAG_SELECTED)))) {
            Log.i(TAG, "onAppOpened: selected files wait with no work queued, starting it again")
        }
    }

    @Volatile private var queue: SelectedQueue? = null

    /** The rules of [SelectedQueue] over the phone's set and WorkManager, one per process. */
    private fun queue(app: Context): SelectedQueue = queue ?: synchronized(this) {
        queue ?: SelectedQueue(store(app), { target, mobileData -> BackupScheduler.startSelected(app, target, mobileData) }).also { queue = it }
    }

    /** The bucket's rules changed and the selection's work was cancelled with the rest ([wasActive]): queued again under the new rules. Blocking. */
    internal fun afterRulesChanged(context: Context, target: String, wasActive: Boolean) = queue(context.applicationContext).afterRulesChanged(target, wasActive)

    /** The destination [target] is forgotten ("Stop using"): so is everything that waited or failed for it, and what its finished requests kept. Blocking. */
    fun forgetDestination(context: Context, target: String) = store(context).forget(target)

    /**
     * The backup's destination was changed (a drive chosen, a bucket set up, "Stop using"): the selections of any other destination can no longer
     * run and go now, with their file names and that destination's address, not at the next selection. Blocking.
     */
    internal fun destinationChanged(context: Context) {
        val app = context.applicationContext
        store(app).keepOnly(BackupScheduler.destinationOf(BackupStores.config(app).flow.value) ?: NO_DESTINATION)
    }

    /** No destination has this id: keeping only its selections keeps none. */
    private const val NO_DESTINATION = ""

    /** Stop was pressed (the page's, the notification's): the set of the destination chosen now waits for "Back up" on its card. Blocking. */
    fun stopped(context: Context) {
        val app = context.applicationContext
        val target = BackupScheduler.destinationOf(BackupStores.config(app).flow.value) ?: return
        store(app).stop(target)
        // A set that was waiting for the app to be open waits for "Back up" on its card now: its mark and its notice go.
        SelectedPark.clearOnPhone(app, null)
    }

    /** Where the request [requestId] stands, at every change; null once it is not known (forgotten, or long finished). */
    fun progress(context: Context, requestId: String): Flow<SelectedProgress?> = store(context).set.map { it.progress(requestId) }

    /**
     * Returns when no file of [requestId] waits to be copied and the run that sent its files has asked the index: each is done, failed, or
     * uploaded and not confirmed as listed (null: the request is not known). It has no time limit: it waits as long as the run does, and for
     * ever for a request that was stopped or whose work does not run. The caller bounds its own wait.
     */
    suspend fun await(context: Context, requestId: String): SelectedProgress? = progress(context, requestId).first { it == null || it.finished }

    /** Retry: the failed files of the destination chosen now wait again, and their work is queued. Blocking. */
    fun retry(context: Context) {
        val app = context.applicationContext
        val target = BackupScheduler.destinationOf(BackupStores.config(app).flow.value) ?: return
        queue(app).retry(target)
    }

    /** "Back up" on the card after a Stop: what waits of the destination chosen now is queued again. Blocking. */
    fun resume(context: Context) {
        val app = context.applicationContext
        val target = BackupScheduler.destinationOf(BackupStores.config(app).flow.value) ?: return
        queue(app).resume(target)
    }

    /** "Remove from list": what is not backed up of the destination chosen now is forgotten. Nothing is deleted anywhere. Blocking. */
    fun forget(context: Context) {
        val app = context.applicationContext
        val target = BackupScheduler.destinationOf(BackupStores.config(app).flow.value) ?: return
        store(app).forget(target)
        SelectedPark.clearOnPhone(app, null)
    }
}

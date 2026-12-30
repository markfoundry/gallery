package com.markfoundry.gallery.backup.selected

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.work.Data
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.markfoundry.gallery.backup.BackupScheduler
import com.markfoundry.gallery.backup.BackupStatus
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.VaultImportHold
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.backup.cloud.library.DeviceLink
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.log.Log
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.domain.BackupSource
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
     * [mobileData]: the answer to [AskPlan.MobileData], null before it was asked. A selection that goes ([AskPlan.Go]) is in the set and its work
     * is queued when this returns. Blocking: off the main thread.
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
        queue(app, target)
        return Answer(plan, request.id)
    }

    private fun factsOf(app: Context, config: BackupConfig, target: String, library: List<MediaItem>, covered: (MediaItem) -> Boolean): AskFacts {
        val ledger = BackupStores.ledger(app)
        // A bucket's copy counts unless its last check found the object missing, as on the Back up page; a drive is not woken for a tap.
        val there = if (config.isCloud) BackupStatus.cloudPresence(CloudStores.state(app).lostIds()) else null
        return AskFacts(
            config = config,
            library = library,
            covered = covered,
            records = ledger.records(target),
            skipped = ledger.skipped(target),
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
     * The app came to the front: a set that waits with no work queued for it (a kill came between writing a request and queueing its work, or its
     * work was cancelled with the rest when the bucket's rules changed) is started again, unless the user stopped it. Blocking: off the main thread.
     */
    fun onAppOpened(context: Context) {
        val app = context.applicationContext
        val target = BackupScheduler.destinationOf(BackupStores.config(app).flow.value) ?: return
        if (!store(app).set.value.resumesOnOpen(target, BackupScheduler.anyActive(workStates(app, BackupScheduler.TAG_SELECTED)))) return
        Log.i(TAG, "onAppOpened: selected files wait with no work queued, starting it again")
        queue(app, target)
    }

    /** Stop was pressed (the page's, the notification's): the set of the destination chosen now waits for "Back up" on its card. Blocking. */
    fun stopped(context: Context) {
        val app = context.applicationContext
        val target = BackupScheduler.destinationOf(BackupStores.config(app).flow.value) ?: return
        store(app).stop(target)
    }

    /** Where the request [requestId] stands, at every change; null once it is not known (forgotten, or long finished). */
    fun progress(context: Context, requestId: String): Flow<SelectedProgress?> = store(context).set.map { it.progress(requestId) }

    /** Returns when no file of [requestId] waits to be copied: each is done, failed, or uploaded and not listed (null: the request is not known). It waits as long as the run does. */
    suspend fun await(context: Context, requestId: String): SelectedProgress? = progress(context, requestId).first { it == null || it.finished }

    /** Retry: the failed files of the destination chosen now wait again, and their work is queued. Blocking. */
    fun retry(context: Context) {
        val app = context.applicationContext
        val target = BackupScheduler.destinationOf(BackupStores.config(app).flow.value) ?: return
        store(app).retry(target)
        queue(app, target)
    }

    /** "Back up" on the card after a Stop: what waits of the destination chosen now is queued again. Blocking. */
    fun resume(context: Context) {
        val app = context.applicationContext
        val target = BackupScheduler.destinationOf(BackupStores.config(app).flow.value) ?: return
        store(app).release(target)
        queue(app, target)
    }

    /** Queues the work for what waits of [target]: one piece for the requests that wait for an unmetered network, one for those that may use mobile data. */
    private fun queue(app: Context, target: String) {
        val set = store(app).set.value
        val wifi = set.requests.filter { it.target == target && !it.mobileData }.mapTo(HashSet()) { it.id }
        val waiting = set.rowsOf(target).filter { it.failure == null }
        if (waiting.any { it.requestId in wifi }) BackupScheduler.startSelected(app, target, mobileData = false)
        if (waiting.any { it.requestId !in wifi }) BackupScheduler.startSelected(app, target, mobileData = true)
    }

    /** "Remove from list": what is not backed up of the destination chosen now is forgotten. Nothing is deleted anywhere. Blocking. */
    fun forget(context: Context) {
        val app = context.applicationContext
        val target = BackupScheduler.destinationOf(BackupStores.config(app).flow.value) ?: return
        store(app).forget(target)
    }
}

/** The seam between the backup worker and the set: what the worker asks when its work is for a selection. */
internal object SelectedWork {
    /** In the work's input: [WIFI] or [MOBILE] for a run over the set, absent for a run over the chosen folders. */
    const val KEY = "selected"
    const val WIFI = "wifi"
    const val MOBILE = "mobile"

    fun kindOf(mobileData: Boolean): String = if (mobileData) MOBILE else WIFI

    fun isSelected(data: Data): Boolean = data.getString(KEY) != null

    /** The run over the set for [target], or null for work that is not for a selection. */
    fun runFor(context: Context, data: Data, target: String, bucket: Boolean): SelectedRun? {
        val kind = data.getString(KEY) ?: return null
        return SelectedRun.of(SelectedBackups.store(context), target, mobileDataOnly = kind == MOBILE, bucket = bucket)
    }

    /** The files of this run, or null while an import into the Vault is unfinished (as for a run over the folders: `BackupPreflight.sources`). */
    fun sources(run: SelectedRun, config: BackupConfig, items: List<MediaItem>, vaultDir: File, ledger: BackupLedger): List<BackupSource>? =
        if (VaultImportHold.isOpen(vaultDir)) null else run.sources(items, config.folderOnThisPhone, ledger)
}

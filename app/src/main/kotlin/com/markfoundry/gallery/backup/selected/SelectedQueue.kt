package com.markfoundry.gallery.backup.selected

import android.content.Context
import androidx.work.Data
import androidx.work.ListenableWorker
import com.markfoundry.gallery.backup.VaultImportHold
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * When the work for the set is queued, apart from Android so each rule is a unit test: [start] queues one piece of work for a destination
 * (`BackupScheduler.startSelected` on the phone: for the requests that wait for an unmetered network, or for those that may use mobile data).
 */
class SelectedQueue(private val store: SelectedStore, private val start: (target: String, mobileData: Boolean) -> Unit, private val now: () -> Long = System::currentTimeMillis) {
    @Volatile private var lastListingTryMs = 0L

    /** Queues the work for what waits of [target]: one piece for the requests that wait for an unmetered network, one for those that may use mobile data. Nothing waits: nothing is queued. */
    fun queue(target: String) {
        val set = store.set.value
        val wifi = set.requests.filter { it.target == target && !it.mobileData }.mapTo(HashSet()) { it.id }
        val waiting = set.rowsOf(target).filter { it.failure == null }
        if (waiting.any { it.requestId in wifi }) start(target, false)
        if (waiting.any { it.requestId !in wifi }) start(target, true)
    }

    /**
     * The app came to the front with [target] chosen: a set that waits with no work queued for it ([workActive] false: a kill came between writing a
     * request and queueing its work, or the library could not be read) is queued again, unless the user stopped it. A set that only waits for the
     * bucket's index is tried at most every [LISTING_GAP_MS]: an index that cannot be stored must not start a run at every return to the app.
     * True when it queued work.
     */
    fun onAppOpened(target: String, workActive: Boolean): Boolean {
        val set = store.set.value
        if (!set.resumesOnOpen(target, workActive)) return false
        if (set.rowsOf(target).none { it.failure == null && !it.uploaded }) {
            val t = now()
            if (lastListingTryMs != 0L && t >= lastListingTryMs && t - lastListingTryMs < LISTING_GAP_MS) return false
            lastListingTryMs = t
        }
        queue(target)
        return true
    }

    /**
     * The bucket's rules were changed and the selection's work was cancelled with the rest ([wasActive]): it is queued again under the new rules,
     * unless the user stopped it meanwhile. Work that was not active is not started.
     */
    fun afterRulesChanged(target: String, wasActive: Boolean) {
        if (wasActive && target !in store.set.value.held) queue(target)
    }

    /** "Back up" on the card after a Stop. */
    fun resume(target: String) {
        store.release(target)
        queue(target)
    }

    /** Retry: the failed files wait again. */
    fun retry(target: String) {
        store.retry(target)
        queue(target)
    }

    companion object {
        const val LISTING_GAP_MS = 15 * 60_000L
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

    /**
     * What work that finds a run going does: a selection waits its turn (WorkManager tries it again after the back-off), it is never dropped; work
     * for the folders has nothing to do, as before (the run that is going is theirs).
     */
    fun whenARunIsGoing(data: Data): ListenableWorker.Result = if (isSelected(data)) ListenableWorker.Result.retry() else ListenableWorker.Result.success()

    /** The run over the set for [target], or null for work that is not for a selection. */
    fun runFor(context: Context, data: Data, target: String, bucket: Boolean): SelectedRun? {
        val kind = data.getString(KEY) ?: return null
        return SelectedRun.of(SelectedBackups.store(context), target, mobileDataOnly = kind == MOBILE, bucket = bucket)
    }

    /** The files of this run, or null while an import into the Vault is unfinished (as for a run over the folders: `BackupPreflight.sources`). */
    fun sources(run: SelectedRun, config: BackupConfig, items: List<MediaItem>, vaultDir: File, ledger: BackupLedger): List<BackupSource>? =
        if (VaultImportHold.isOpen(vaultDir)) null else run.sources(items, config.folderOnThisPhone, ledger)

    /**
     * How many times in a row the library could not be read for a selection's work, in this process: the work's own attempt count also grows with
     * every wait behind a run, and would give up at the first failed read after three of those.
     */
    val libraryMisses = Misses()

    class Misses {
        private val count = AtomicInteger()

        /**
         * A read failed. True: try again later (at most [max] times in a row). False: give up, and the count starts again, so the next piece of
         * work has its own tries.
         */
        fun tryAgain(max: Int): Boolean {
            if (count.incrementAndGet() <= max) return true
            count.set(0)
            return false
        }

        fun read() = count.set(0)
    }
}

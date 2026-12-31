package com.markfoundry.gallery.backup.selected

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.log.Log
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupSkip
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * One run of the backup worker over the set of selected files, in place of the folders' files: [sources] is what the engine is given, [ledger]
 * is the ledger it writes through, and [ended] is told how it ended. Nothing here copies anything: the engine, the target, the checks and the
 * ledger rows are the ones of every run, so a file backed up from a selection is backed up for the album run too.
 *
 * A file leaves the set at the engine's own ledger write ([ledger]), never before. A run that went through every file ([BackupEnd.Complete])
 * leaves each file that is not at the destination in the set as failed, with the reason; a run that ended early leaves them waiting.
 */
class SelectedRun private constructor(private val store: SelectedStore, private val target: String, private val mobileDataOnly: Boolean, private val bucket: Boolean) {
    /** The files this run was given, by ledger key. */
    private val given = ConcurrentHashMap<String, BackupSource>()

    /** The ledger the engine writes to ([ledger]). */
    @Volatile private var written: BackupLedger? = null
    private val recorded: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val refusedForSize: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** Whether the work of [kind] ([SelectedWork.WIFI], [SelectedWork.MOBILE]) still has a file of this destination to take. */
    fun waitsFor(kind: String): Boolean = store.set.value.pendingIds(target, mobileDataOnly = kind == SelectedWork.MOBILE).isNotEmpty()

    /** The user stopped the set of this destination: work that Android runs again does nothing until "Back up" on the card releases it. */
    fun stopped(): Boolean = target in store.set.value.held

    /** Nothing of the set waits for this run: it has nothing to do and must leave no trace (no ending, no notification). */
    fun isEmpty(): Boolean = store.set.value.pendingIds(target, mobileDataOnly).isEmpty()

    /**
     * The files to hand to the engine: those of the set that wait, as the library has them now ([BackupSelection.explicit]: exactly these, and
     * no other file of their folders). A file that is no longer in the library has failed as gone, and one the destination refused for its size
     * and that has not changed since is too big without another try. The engine plans the rest itself, as for every run: a file its ledger has
     * and whose copy is there is not copied again.
     */
    fun sources(items: List<MediaItem>, insideFolder: String?, ledger: BackupLedger): List<BackupSource> {
        val wanted = store.set.value.pendingIds(target, mobileDataOnly)
        val sources = BackupSelection.explicit(items, wanted.toHashSet(), insideFolder)
        val found = sources.mapTo(HashSet()) { it.mediaId }
        for (id in wanted) if (id !in found) store.failed(target, id, SelectedFailure.GONE)
        val skipped = try {
            ledger.skipped(target)
        } catch (e: LedgerFull) {
            // The engine meets the same ledger next and ends the run for it.
            Log.w(TAG, "sources: the backup's list could not be read, the set is taken as it is")
            emptyMap()
        }
        val (refused, taken) = sources.partition { s -> skipped[s.key]?.let { it.sizeBytes == s.sizeBytes && it.modifiedMs == s.modifiedMs } == true }
        for (s in refused) store.failed(target, s.mediaId, SelectedFailure.TOO_BIG)
        given.clear()
        for (s in taken) given[s.key] = s
        Log.i(TAG, "sources: ${taken.size} selected files for this run, ${wanted.size - taken.size} settled without one")
        return taken
    }

    /**
     * [left] of what [sources] returned are not handed to the engine by this run (too big for a run in the background): they are not judged
     * by its ending and stay waiting in the set.
     */
    fun notGiven(left: Collection<BackupSource>) {
        for (s in left) given.remove(s.key)
    }

    /** [inner] for the engine of this run: every row it writes for a file of the set takes that file out of the set, after the row is written. */
    fun ledger(inner: BackupLedger): BackupLedger {
        written = inner
        return object : BackupLedger by inner {
            override fun record(target: String, record: BackupRecord) {
                inner.record(target, record)
                val id = given[record.key]?.mediaId ?: return
                recorded += id
                store.copied(this@SelectedRun.target, id, record)
                // A bucket's file is done only once the bucket's index lists it ([ended]); a drive's copy is where a restore reads it.
                if (bucket) store.uploaded(this@SelectedRun.target, listOf(id)) else store.done(this@SelectedRun.target, listOf(id))
            }

            override fun skip(target: String, skip: BackupSkip) {
                inner.skip(target, skip)
                given[skip.key]?.let { refusedForSize += it.mediaId }
            }
        }
    }

    /**
     * After the engine's run. Only a run that went through every file ([BackupEnd.Complete]) says how the files it did not record ended; one that
     * was stopped or lost the destination leaves them waiting. A file with no new row is done when the ledger had it and its copy is still at
     * the destination ([isThere], the destination's own answer: a drive's listing, what a bucket's check found): backed up before, or its row was
     * written just before a kill. Any other has failed, with the reason.
     *
     * **A file sent to a bucket is done only when the bucket's index lists it** ([listed], asked after the run has put its index down: the
     * destination tries once more to store it). While it does not, the files stay in the set as uploaded and not listed, whatever the run's
     * ending says, and the log says so: an object no index segment lists cannot be found by a restore.
     */
    fun ended(result: BackupResult, isThere: (BackupRecord) -> Boolean, listed: () -> Boolean) {
        if (result.end == BackupEnd.Complete) settleUnrecorded(isThere)
        if (!bucket) return
        if (store.set.value.rowsOf(target).none { it.uploaded }) return
        val waiting = if (vouchedFor()) store.set.value.rowsOf(target).count { it.uploaded } else -1
        if (waiting == 0) return
        // Until here the sent files counted as waiting: the answer of the index is what makes them done or "not listed". When the ledger cannot
        // vouch for them (it could not be read), the index is not asked and they are "not listed" too: never done, and never left waiting for ever.
        if (waiting > 0 && listed()) {
            store.listed(target)
        } else {
            store.asked(target)
            Log.w(TAG, "ended: the bucket's index does not list every file it was sent (or the backup's list could not be read): the selected files that were sent are not done")
        }
    }

    /**
     * Before the index is asked: a file marked as sent is listed only if the ledger still has the very row that was recorded for it (the same
     * object). When the bucket was set up again or its records were cleared, the ledger's rows and this phone's journal went, and an empty journal
     * answers "everything is listed": such a file is not done, it waits to be sent again. False when the ledger cannot say now: nothing is listed.
     * This guards against lost ledger rows only. A journal that is lost while the ledger and the set are kept is not seen here: nothing does that
     * today (the setup forgets the selections before it clears the bucket's records, and "Stop using" clears the ledger first).
     */
    private fun vouchedFor(): Boolean {
        val rows = try {
            written?.records(target) ?: return false
        } catch (e: LedgerFull) {
            return false
        }
        val set = store.set.value
        val copies = set.requests.filter { it.target == target }.associate { it.id to it.copies }
        val stale = set.rowsOf(target).filter { it.uploaded }.filter { row ->
            val copy = copies[row.requestId]?.get(row.item.mediaId)
            // By the key the ledger row itself carries: the key of the tap can differ from the run's (a file renamed since, or a twin with its
            // name that came or went), and the row was recorded under the run's.
            val now = copy?.let { rows[it.key] }
            copy == null || now == null || now.destPath != copy.destPath || now.sizeBytes != copy.sizeBytes || now.modifiedMs != copy.modifiedMs
        }
        if (stale.isNotEmpty()) {
            Log.w(TAG, "ended: ${stale.size} selected files were marked as sent and the backup's list no longer has their copy: they wait to be sent again")
            store.resend(target, stale.mapTo(LinkedHashSet()) { it.item.mediaId })
        }
        return true
    }

    private fun settleUnrecorded(isThere: (BackupRecord) -> Boolean) {
        val rest = given.values.filter { it.mediaId !in recorded }
        if (rest.isEmpty()) return
        val rows = try {
            written?.records(target).orEmpty()
        } catch (e: LedgerFull) {
            emptyMap()
        }
        val there = ArrayList<Long>()
        for (s in rest) {
            val row = rows[s.key]
            val present = row != null && row.sizeBytes == s.sizeBytes && row.modifiedMs == s.modifiedMs && try {
                isThere(row)
            } catch (e: IOException) {
                // The destination cannot say now (a drive that went away after the run): the file waits for the next run, it has not failed.
                continue
            } catch (e: RuntimeException) {
                // A provider that fails oddly cannot say either; settling the set must never end the worker.
                continue
            }
            if (present) {
                store.copied(target, s.mediaId, row!!)
                there += s.mediaId
            } else {
                store.failed(target, s.mediaId, if (s.mediaId in refusedForSize) SelectedFailure.TOO_BIG else SelectedFailure.NOT_COPIED)
            }
        }
        if (bucket) store.uploaded(target, there) else store.done(target, there)
    }

    companion object {
        private const val TAG = "BackupSelected"

        /** The run for the destination [target]. A set that was made for another destination cannot run any more and is dropped here. */
        fun of(store: SelectedStore, target: String, mobileDataOnly: Boolean, bucket: Boolean): SelectedRun {
            store.keepOnly(target)
            return SelectedRun(store, target, mobileDataOnly, bucket)
        }
    }
}

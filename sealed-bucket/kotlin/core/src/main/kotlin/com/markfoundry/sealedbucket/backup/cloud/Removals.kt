package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.BackupRunning
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.cloud.rust.RustReaders
import com.markfoundry.sealedbucket.domain.BackupRemoved
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest

/** What a request asks for (spec/CLOUD_DELETE.md sections 3.4 and 3.7). */
@SealedBucketInternal
sealed interface RemovalMode {
    /**
     * Delete from the backup, kept for [holdDays] before the objects are erased: 7, 30 or 90, or 0 for "Erase those within a day" (due as soon as it is
     * written; the objects go a day later).
     */
    data class Delete(val holdDays: Int = 30) : RemovalMode

    /** Erase a deleted item now: its objects go within a day. Only over the tombstone the user saw. */
    data object EraseNow : RemovalMode

    /** Undo a delete while the item can still be put back. Only over the tombstone the user saw. */
    data object PutBack : RemovalMode
}

/** What a request was answered with. */
@SealedBucketInternal
sealed interface Asked {
    /** Saved: [rowId] names it for a cancel. Nothing has reached the bucket. */
    data class Queued(val rowId: Long) : Asked

    /**
     * Nothing was saved: the destination cannot be used now, or the request is not one this writer takes. [alreadyAsked]: the ids a request that is
     * still waiting names already ("N of these are still waiting for an earlier request"); the earlier one is cancelled, or applied by a run, first.
     */
    data class Refused(val why: CloudWhy?, val alreadyAsked: Set<String> = emptySet()) : Asked
}

/** How a run of the writer ended. */
@SealedBucketInternal
enum class RemovalEnd {
    /** Everything that could be done was. */
    DONE,

    /** A backup or a restore is running: nothing was read or written. The run after it applies the queue. */
    BUSY,

    /** The bucket refused, is of a newer format or holds a different backup ([RemovalRun.why]): nothing was written, the requests stay queued. */
    CANNOT,

    /** The bucket could not be reached, or a request failed: what was not done stays queued. */
    UNREACHABLE,

    /** The bucket gave no time that can be read: nothing that needs its clock was written. */
    WAITING_FOR_TIME,

    /** The marker did not read back as 2, or changed under this run: no tombstone was written. */
    WAITING_FOR_MARKER,
}

/** What one run did, in counts (the words of section 13.1 are made of them; never an id). */
@SealedBucketInternal
class RemovalRun(
    val end: RemovalEnd,
    val why: CloudWhy? = null,
    /** Ids deleted (or sent to be erased) whose line is stored and whose ledger rows are settled. */
    val marked: Int = 0,
    val putBack: Int = 0,
    /** "N items were put back on another device and were not erased". */
    val putBackElsewhere: Int = 0,
    /** "N items were erased on another device and were not put back". */
    val erasedElsewhere: Int = 0,
    /** "N items were erased before they could be put back". */
    val erasedBefore: Int = 0,
    /** "N items could no longer be put back". */
    val tooLate: Int = 0,
    /** Ids for which there was nothing to write (deleted already, live already, no entry to write again). */
    val nothing: Int = 0,
    /** Ids left queued for the next run (a request about them was not answered). */
    val waiting: Int = 0,
    val purge: PurgeResult? = null,
)

/** What a settled removal tells the rest of the device. Each is a convenience: a restore and a library visit find the same out by themselves at their next read of the list. */
@SealedBucketInternal
interface RemovalSettled {
    /** These ids were deleted from the backup: a restore that waits for them ends them as deleted. */
    fun deleted(ids: Set<String>) {}

    /** The purge time of these ids has come, or their objects are gone: saved thumbnails and copies of them go. */
    fun gone(ids: Set<String>) {}

    object None : RemovalSettled
}

/**
 * **The one writer of deletions** (spec/CLOUD_DELETE.md sections 5 and 6): the only code that writes a tombstone, raises the marker for one, puts an item
 * back, or starts the purge. A request is first a row in a sealed queue of this destination and key ([RemovalQueue]); [run] applies the queue and is safe to
 * repeat after a kill at any point, because each row records the line it writes before it writes it and every step is decided again from a list read fresh.
 *
 * What is refused, and where:
 * - another destination or key: the queue and the records are stamped, and do not open ([RemovalQueue], [RemovalState]);
 * - a backup or a restore running: [BackupRunning.tryEnter], before anything is read;
 * - a newer format, a different backup: `repo.json` and the key object, read in this run, before the list;
 * - a list that cannot be read whole: the read throws and nothing is written (damage does not stop a tombstone, it stops the purge);
 * - a marker that does not read back as 2: no tombstone ([RemovalEnd.WAITING_FOR_MARKER]);
 * - no time from the bucket: nothing that needs a time ([RemovalEnd.WAITING_FOR_TIME]).
 */
@SealedBucketInternal
class Removals(
    private val s3: S3Client,
    private val keys: CloudKeys,
    private val code: CloudCode,
    private val index: CloudIndex,
    private val state: CloudState,
    private val queue: RemovalQueue,
    private val records: RemovalState,
    private val ledger: BackupLedger,
    private val targetId: String,
    /** The access key id: "this key cannot erase" is kept for it. */
    private val keyId: String,
    private val phoneNow: () -> Long = System::currentTimeMillis,
    private val running: BackupRunning = BackupRunning.global,
    private val settled: RemovalSettled = RemovalSettled.None,
    private val log: CoreLog = CoreLog.None,
) {
    /** The requests not applied yet. */
    fun pending(): List<RemovalRow> = queue.rows()

    /**
     * The ids with a put back that has not reached the bucket yet. A screen shows them as **waiting to be put back**, never as back in the backup: until
     * a run has written the put back, any other device may still erase them when their time comes. This phone's own purge leaves them alone meanwhile.
     */
    fun pendingPutBacks(): Set<String> = putBacksIn(queue.rows())

    private fun putBacksIn(rows: List<RemovalRow>): Set<String> =
        rows.filter { it.action == RemovalAction.PUT_BACK }.flatMapTo(LinkedHashSet()) { r -> r.items.map { it.id } }

    /**
     * Saves a request for [ids] and returns: **nothing reaches the bucket here**. [seen]: for Erase now and a put back, the winning tombstone of each id as the
     * user saw it; an id without one is refused. The one entry point of the screens (section 12.2, rule 1).
     */
    fun request(ids: Collection<String>, mode: RemovalMode, seen: Map<String, Tombstone> = emptyMap()): Asked {
        val distinct = ids.toCollection(LinkedHashSet())
        if (distinct.isEmpty() || distinct.any { !Purge.isId(it) }) return Asked.Refused(null)
        val (action, hold) = when (mode) {
            is RemovalMode.Delete -> RemovalAction.DELETE to mode.holdDays.also { if (it !in HOLDS) return Asked.Refused(null) }
            RemovalMode.EraseNow -> RemovalAction.ERASE_NOW to 0
            RemovalMode.PutBack -> RemovalAction.PUT_BACK to 0
        }
        if (action != RemovalAction.DELETE && distinct.any { seen[it]?.id != it }) return Asked.Refused(null)
        // A put back asked for while the item could still be put back, by the clock a screen goes by (the bucket's when this process has seen it,
        // the phone's otherwise), holds the id from then on.
        val screenClock = s3.clock.nowMs() ?: phoneNow()
        val items = distinct.map { id ->
            val saw = if (action == RemovalAction.DELETE) null else seen.getValue(id)
            RemovalItem(id, saw, holds = action == RemovalAction.PUT_BACK && RemovalRules.inTime(saw!!, screenClock, RemovalRules.PUT_BACK_MARGIN_MS))
        }
        return try {
            val row = queue.add(action, hold, items, phoneNow()) ?: return Asked.Refused(null, queue.asked(distinct))
            Asked.Queued(row.rowId)
        } catch (_: IOException) {
            Asked.Refused(null)
        }
    }

    /**
     * Undo before the bucket was reached: the ids of [rowId] that nothing was begun for leave the queue; how many. An id a run has taken (its line is
     * recorded, or its put back begun) is not counted and is not taken out, **also while that run is still going**: for those the undo is a put back
     * (of a delete) or a new delete (of a put back). Safe beside a run, from any writer of this destination.
     */
    fun cancel(rowId: Long): Int = queue.cancel(rowId)

    /**
     * "Back up again" for a file whose copy was deleted and can no longer be put back (section 5.4): its removed row is marked, and the next backup run
     * uploads it as a new copy, later than the tombstone. False: the ledger has no removed row of [key]. (While the item can still be put back, the
     * screen asks for a put back of its id instead.)
     */
    fun backUpAgain(key: String): Boolean {
        val row = ledger.removed(targetId)[key] ?: return false
        if (!row.again) ledger.recordRemoved(targetId, BackupRemoved(row.key, row.sizeBytes, row.modifiedMs, row.destPath, row.atMs, again = true))
        return true
    }

    /**
     * Applies the queue, settles what was marked, and (with [purge]) erases what has been due for a day. One function, in the order of section 5.2. A host
     * runs it on an unmetered network, after each backup run and at app start. [stop] is asked between ids.
     */
    fun run(purge: Boolean = true, stop: () -> Boolean = { false }): RemovalRun {
        // Never beside a backup or a restore: they read and write the same journal, state and ledger.
        if (!running.tryEnter()) return RemovalRun(RemovalEnd.BUSY)
        val tally = Tally()
        return try {
            // Read again at each run, with every other writer of them shut out: this writer may have been kept across a backup or another writer's run,
            // and must never save what it read before over what they saved since.
            index.reopen()
            state.reopen()
            records.reopen()
            if (!purge && queue.rows().isEmpty() && records.putBacks().isEmpty() && index.graves().isEmpty()) return RemovalRun(RemovalEnd.DONE)
            inside(purge, stop, tally)
        } catch (e: InterruptedIOException) {
            tally.run(RemovalEnd.UNREACHABLE)
        } catch (e: IOException) {
            val c = CloudErrors.classify(e)
            if (c is CloudFailure) tally.run(RemovalEnd.CANNOT, c.why) else tally.run(RemovalEnd.UNREACHABLE)
        } catch (e: LedgerFull) {
            tally.run(RemovalEnd.UNREACHABLE)
        } finally {
            running.exit()
            log.i(TAG, "run: marked=${tally.marked} putBack=${tally.putBack} erased=${tally.purge?.erased?.size ?: 0} kept=${tally.purge?.kept?.size ?: 0} cannotErase=${tally.purge?.cannotErase ?: false}")
        }
    }

    /** What step 4 found out about ids it wrote nothing for: put in the queue in one step after it. */
    private class Found {
        val marked = ArrayList<Pair<Long, String>>()
        val done = ArrayList<Pair<Long, String>>()
    }

    private class Tally {
        var marked = 0
        var putBack = 0
        var putBackElsewhere = 0
        var erasedElsewhere = 0
        var erasedBefore = 0
        var tooLate = 0
        var nothing = 0
        var waiting = 0
        var purge: PurgeResult? = null

        fun run(end: RemovalEnd, why: CloudWhy? = null) = RemovalRun(end, why, marked, putBack, putBackElsewhere, erasedElsewhere, erasedBefore, tooLate, nothing, waiting, purge)
    }

    private fun inside(purge: Boolean, stop: () -> Boolean, tally: Tally): RemovalRun {
        // Step 2: the repository, as a run looks at it. This also gives the bucket's clock its first answer.
        s3.list("", maxKeys = 1)
        var marker = s3.getMarker()
        if (marker != null && CloudRepo.isNewer(marker)) return tally.run(RemovalEnd.CANNOT, CloudWhy.NEWER_FORMAT)
        if (!opensToThisKey()) return tally.run(RemovalEnd.CANNOT, CloudWhy.WRONG_CODE)
        // Step 3: the list, whole and fresh from the bucket. A list that cannot be fetched throws: nothing is written.
        var read = index.read()
        var view = checkNotNull(read.view)
        val rows = queue.rows()
        // The ids put back by an earlier run: a look at them in this run is their second.
        val lookedAtBefore = records.putBacks()
        // A tombstone is to be written: a queued delete or Erase now, or one an earlier run left in the journal.
        val writesTombstones = rows.any { r -> r.action != RemovalAction.PUT_BACK && r.items.any { it.step == RemovalStep.QUEUED } } || index.graves().isNotEmpty()
        // The marker: repaired when it is missing or not this repository's, raised when a tombstone is to be written or the list already holds one,
        // given its raise time when it says 2 without one. Then it must be an accepted 2 of this code before any tombstone.
        val wanted = if (writesTombstones) CloudFormat.MARKER_MAX else CloudRepo.repairVersion(marker, view.raisesMarker, state.format())
        val now = marker?.let(RustReaders::readMarker) as? RustReaders.Marker.Accepted
        val ours = marker?.let(CloudRepo::parseRepo)?.isFor(code) == true
        val lacksTime = now?.version == CloudFormat.MARKER_MAX && now.raisedMs == null && (writesTombstones || purge)
        if (!ours || now == null || now.version < wanted || lacksTime) {
            val clock = s3.clock.nowMs()
            if (wanted == CloudFormat.MARKER_MAX && clock == null) return tally.run(RemovalEnd.WAITING_FOR_TIME)
            // Looked at again right before the write: a marker another device wrote while the list was read is never written over.
            if (!java.util.Arrays.equals(marker, s3.getMarker())) return tally.run(RemovalEnd.WAITING_FOR_MARKER)
            s3.put("repo.json", CloudRepo.repoJson(code, wanted, clock))
            marker = s3.getMarker()
        }
        // The gate (section 4): read back, accepted, 2, and this code's. Anything else and no tombstone is written; the requests stay queued.
        val back = marker?.let(RustReaders::readMarker) as? RustReaders.Marker.Accepted
        val isTwo = back?.version == CloudFormat.MARKER_MAX && marker?.let(CloudRepo::parseRepo)?.isFor(code) == true
        if (isTwo) state.sawFormat(CloudFormat.MARKER_MAX)
        if (writesTombstones && !isTwo) return tally.run(RemovalEnd.WAITING_FOR_MARKER)

        // Step 4: each queued id, by the rules, against that view. The rows are a copy of the queue as it was read here: an id is changed in the queue
        // only by its name, so what a screen cancelled or asked for since is neither written back nor lost.
        val putBacks = ArrayList<Pair<Pair<Long, String>, CloudEntry>>()
        val buried = ArrayList<Pair<Long, String>>()
        val found = Found()
        val waitingInJournal = index.graves()
        var wroteBy = 0L
        for (row in rows) {
            for (item in row.items) {
                if (item.step != RemovalStep.QUEUED) continue
                if (stop()) throw InterruptedIOException("stopped")
                // The writer clock is the bucket's own, asked for each line; without one nothing that needs a time is written.
                val clock = s3.clock.nowMs() ?: return tally.run(RemovalEnd.WAITING_FOR_TIME).also { queue.settle(found.marked, found.done) }
                wroteBy = maxOf(wroteBy, clock)
                val x = view.of(item.id)
                val ref = row.rowId to item.id
                when (row.action) {
                    RemovalAction.DELETE, RemovalAction.ERASE_NOW -> {
                        // Its tombstone is in the journal already (a kill before the segment was stored): stored below, never written twice.
                        if (item.wrote != null && item.wrote in waitingInJournal) {
                            buried += ref
                            continue
                        }
                        val w = if (row.action == RemovalAction.DELETE) {
                            RemovalRules.delete(x, item.id, clock, row.holdDays, item.wrote)
                        } else {
                            RemovalRules.eraseNow(x, item.id, clock, item.seen, kept(item))
                        }
                        when (w) {
                            // The row says what it writes before it writes it, in one step with "the id is still queued": an id a cancel took out
                            // since the queue was read is not written, and an id taken here is no longer a cancel's.
                            is Written.Del -> if (queue.claim(row.rowId, item.id, w.tombstone)) {
                                index.bury(w.tombstone)
                                buried += ref
                            }
                            is Written.Skip -> skipped(row, ref, w.why, tally, found)
                            is Written.Entry -> error("a delete writes no entry")
                        }
                    }
                    // A put back that has held the id since it was asked for is written however late, as one of an id the purge kept is: the look
                    // at its two objects below, and the one after its entry, say whether another device erased it meanwhile.
                    RemovalAction.PUT_BACK -> when (val w = RemovalRules.putBack(x, clock, item.seen, kept(item) || item.holds, RemovalRules.PUT_BACK_MARGIN_MS)) {
                        // Taken before its thumbnail is written, as a delete is before its line.
                        is Written.Entry -> if (queue.claim(row.rowId, item.id, null)) {
                            when (val made = putBack(item.id, w.entry)) {
                                is PutBack.Go -> putBacks += ref to made.entry
                                // The bucket did not answer: the id stays queued for the next run, and can be cancelled again.
                                PutBack.Retry -> queue.release(row.rowId, item.id)
                                PutBack.Erased -> {
                                    tally.erasedBefore++
                                    found.done += ref
                                }
                            }
                        }
                        is Written.Skip -> skipped(row, ref, w.why, tally, found)
                        is Written.Del -> error("a put back writes no tombstone")
                    }
                }
            }
        }
        queue.settle(found.marked, found.done)
        // The segment, at once. A tombstone is in the journal only when the marker read back as 2 above (a put back's entry is a version 1 line).
        check(isTwo || index.graves().isEmpty()) { "a tombstone under a marker that does not say 2" }
        // A put back is on record before its entry is stored: a kill right after the segment still leaves the look at its two objects to the next run.
        for ((ref, _) in putBacks) records.putBack(ref.second, again = true)
        index.flushRemoval(putBacks.map { it.second })
        queue.settle(marked = buried + putBacks.map { it.first })

        // Step 5: the list read again, and every marked id settled by what it says now. Always after this run stored a line (the list read in step 3 does
        // not hold it: a delete would read as put back elsewhere, an Erase now as still held), whether or not this run goes on to the purge.
        val storedNow = buried.isNotEmpty() || putBacks.isNotEmpty() || found.marked.isNotEmpty()
        if (storedNow || rows.any { r -> r.items.any { it.step == RemovalStep.MARKED } } || records.putBacks().isNotEmpty() || purge) {
            read = index.read()
            view = checkNotNull(read.view)
        }
        // Never earlier than the clock this run wrote by: `Date` has whole seconds, so the answer to the read above can set the bucket clock back by
        // up to a second, and a line written due at once would read as still held.
        val clock = maxOf(s3.clock.nowMs() ?: return tally.run(RemovalEnd.WAITING_FOR_TIME), wroteBy)
        val deleted = LinkedHashSet<String>()
        val due = LinkedHashSet<String>()
        val settledNow = ArrayList<Pair<Long, String>>()
        for (row in queue.rows()) {
            for (item in row.items) {
                if (item.step != RemovalStep.MARKED) continue
                val x = view.of(item.id)
                if (row.action == RemovalAction.PUT_BACK) {
                    if (!x.deleted) {
                        ledger.unremove(targetId, OBJECTS + item.id)
                        tally.putBack++
                    } else {
                        tally.erasedElsewhere++
                    }
                } else if (x.deleted) {
                    ledger.markRemoved(targetId, OBJECTS + item.id, x.tombstone!!.atMs)
                    deleted += item.id
                    if (x.tombstone.purgeAfterMs <= clock) due += item.id
                    tally.marked++
                } else {
                    tally.putBackElsewhere++
                }
                settledNow += row.rowId to item.id
            }
        }
        queue.settle(done = settledNow)
        if (deleted.isNotEmpty()) settled.deleted(deleted)

        // A put back is looked at once more, in the run that made it and in the next one: its original must still be there.
        if (checkPutBacks(view, isTwo, tally, lookedAtBefore - putBacks.mapTo(HashSet()) { it.first.second })) {
            read = index.read()
            view = checkNotNull(read.view)
        }

        // Step 6: the purge, by the earlier of the two clocks, over the list as it is now.
        if (purge) {
            val purgeClock = s3.clock.nowMs()?.let { minOf(it, phoneNow()) }
            val bucket = BucketPurge(s3)
            // Nothing is asked about what is gone, and nothing is erased of an id with a put back in the queue: one that waits (the bucket did not
            // answer for it), and one this run just found too late or erased elsewhere, which the user is told of before a later run erases it.
            val already = records.erased() + putBacksIn(rows) + putBacksIn(queue.rows())
            if (purgeClock != null && view.purgeable(purgeClock).count { it !in already } > PER_ID_AT_MOST) bucket.preload()
            val result = Purge.run(purgeClock, marker?.let(RustReaders::readMarker), view, read.segmentsAt, bucket, already, records.cannotErase(keyId), stop)
            tally.purge = result
            if (result.paused == null) {
                records.record(result, view.deleted.associate { it.tombstone.id to it.tombstone }, keyId)
                due += result.erased
            }
        }
        if (due.isNotEmpty()) settled.gone(due)
        tally.waiting = queue.rows().sumOf { it.items.size }
        return tally.run(RemovalEnd.DONE)
    }

    private sealed interface PutBack {
        class Go(val entry: CloudEntry) : PutBack

        data object Retry : PutBack

        data object Erased : PutBack
    }

    /** The key object opens to this phone's own key. One that is missing or opens to another is a different backup: nothing is written, and it is not made again here. */
    private fun opensToThisKey(): Boolean {
        val obj = s3.getKeyObject() ?: return false
        val mine = keys.master()
        val opened = try {
            CloudRepo.unwrapMaster(code, obj)
        } catch (_: CloudCryptoException) {
            mine.fill(0)
            return false
        }
        return MessageDigest.isEqual(opened, mine).also {
            opened.fill(0)
            mine.fill(0)
        }
    }

    /** This phone's purge kept the id under the very tombstone the user saw. */
    private fun kept(item: RemovalItem): Boolean = item.seen != null && records.keptUnder(item.id) == item.seen

    /** Nothing was written for the id of [ref], for [why]: it is counted for the words and leaves the queue, or (its own line is there) goes on to be settled. */
    private fun skipped(row: RemovalRow, ref: Pair<Long, String>, why: SkipWhy, tally: Tally, found: Found) {
        when (why) {
            SkipWhy.WRITTEN -> {
                found.marked += ref
                return
            }
            // A put back of an id that is live: put back already (by this request before a kill, or elsewhere). The ledger is settled either way.
            SkipWhy.ALREADY_LIVE -> {
                found.marked += ref
                return
            }
            SkipWhy.PUT_BACK_ELSEWHERE -> tally.putBackElsewhere++
            SkipWhy.CHANGED -> if (row.action == RemovalAction.PUT_BACK) tally.erasedElsewhere++ else tally.nothing++
            SkipWhy.NOT_HELD -> tally.tooLate++
            // Deleted already: the ledger still has to say so.
            SkipWhy.ALREADY_DELETED -> {
                found.marked += ref
                return
            }
            SkipWhy.ALREADY_DUE, SkipWhy.NO_ENTRY, SkipWhy.AT_MAX -> tally.nothing++
        }
        found.done += ref
    }

    /**
     * What the bucket says of [name]: 200, 404, or 0 for an answer that decides nothing. **One "not found" decides nothing by itself**: an erase and an
     * empty thumbnail both follow from it, so it is believed only when a listing of the name does not show the object either.
     */
    private fun status(name: String): Int = try {
        when {
            s3.head(name) != null -> 200
            s3.list(name).objects.any { it.key == name } -> 0
            else -> 404
        }
    } catch (e: InterruptedIOException) {
        throw e
    } catch (e: IOException) {
        if (CloudErrors.classify(e) is CloudFailure) throw e
        0
    }

    /** The newest data version of the original that the bucket still keeps (its name was only hidden), or null. */
    private fun versionLeft(id: String): String? = s3.versions(OBJECTS + id)?.get(OBJECTS + id)?.filter { !it.marker && it.id != null }?.maxByOrNull { it.modifiedMs }?.id

    private fun emptyThumb(id: String): ByteArray {
        val master = keys.master()
        try {
            return CloudSeal.seal(master, CloudFormat.KIND_THUMB, CloudKeys.fromHex(id)!!, ByteArray(0))
        } finally {
            master.fill(0)
        }
    }

    /**
     * The bucket's side of a put back (section 5.2, step 4), before its entry: the two objects are looked at, whatever the screen said; the thumbnail is
     * written again (so the purge sees something of the id newer than the tombstone's segment even if the index line is lost); and the entry to write is
     * returned. Nothing is written when the original is gone for good ([PutBack.Erased]) or the bucket did not answer ([PutBack.Retry]).
     */
    private fun putBack(id: String, entry: CloudEntry): PutBack {
        var left: String? = null
        val o = status(OBJECTS + id)
        if (o == 404) left = versionLeft(id)
        var check = RemovalRules.check(true, o, if (o == 200 || left != null) status(THUMBS + id) else 404, left != null)
        if (check == RemovalRules.Check.COPY_BACK) {
            s3.copyBack(id, left!!)
            check = RemovalRules.check(true, 200, status(THUMBS + id), false)
        }
        var e = entry
        when (check) {
            RemovalRules.Check.RETRY -> return PutBack.Retry
            RemovalRules.Check.ERASED -> return PutBack.Erased
            RemovalRules.Check.EMPTY_THUMB -> {
                s3.put(THUMBS + id, emptyThumb(id))
                e = e.copy(thumbnail = false)
            }
            RemovalRules.Check.GO -> {
                // The same bytes, written again; an entry that says it has no thumbnail gets an empty one, which no reader opens.
                val bytes = if (e.thumbnail) s3.get(THUMBS + id) else null
                if (bytes == null) {
                    s3.put(THUMBS + id, emptyThumb(id))
                    e = e.copy(thumbnail = false)
                } else {
                    s3.put(THUMBS + id, bytes)
                }
            }
            else -> error("not an answer before a put back")
        }
        return PutBack.Go(e)
    }

    /**
     * The look after a put back (section 5.2, step 4), for every id on record: only a missing original hides the item again (a version left is copied
     * back first); a missing thumbnail is written again as an empty one. An id of [lookedAtBefore] (on record before this run, and not put back by it)
     * leaves the record after this look. True when a line was written (the list is read again).
     */
    private fun checkPutBacks(view: IndexView, isTwo: Boolean, tally: Tally, lookedAtBefore: Set<String>): Boolean {
        var wrote = false
        for (id in records.putBacks()) {
            if (view.of(id).deleted) {
                // Deleted again since (here or elsewhere): there is nothing of a put back left to look after.
                records.putBack(id, again = false)
                continue
            }
            val o = status(OBJECTS + id)
            val left = if (o == 404) versionLeft(id) else null
            when (RemovalRules.check(false, o, if (o == 200) status(THUMBS + id) else 404, left != null)) {
                RemovalRules.Check.RETRY -> continue
                RemovalRules.Check.COPY_BACK -> s3.copyBack(id, left!!)
                RemovalRules.Check.EMPTY_THUMB -> s3.put(THUMBS + id, emptyThumb(id))
                RemovalRules.Check.HIDE -> {
                    // Its original is gone and no version is left: it is hidden again, due at once, and said in the words.
                    val clock = s3.clock.nowMs()
                    if (!isTwo || clock == null) continue
                    val w = RemovalRules.delete(view.of(id), id, clock, 0)
                    if (w is Written.Del) {
                        index.bury(w.tombstone)
                        index.flushRemoval(emptyList())
                        ledger.markRemoved(targetId, OBJECTS + id, w.tombstone.atMs)
                        wrote = true
                    }
                    tally.erasedBefore++
                    records.putBack(id, again = false)
                    continue
                }
                else -> Unit
            }
            // Looked at in the run that put it back: once more in the next one, then the record goes.
            if (id in lookedAtBefore) records.putBack(id, again = false)
        }
        return wrote
    }

    private companion object {
        const val TAG = "Removals"
        const val OBJECTS = "o/"
        const val THUMBS = "t/"

        /** The holds a delete may ask for, in days (D1), and 0 for "Erase those within a day". */
        val HOLDS = setOf(0, 7, 30, 90)

        /** Up to this many ids are asked about one by one; past it the versions are listed whole (section 6.2). */
        const val PER_ID_AT_MOST = 50
    }
}

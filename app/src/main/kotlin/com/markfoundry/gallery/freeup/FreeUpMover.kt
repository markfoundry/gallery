package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.PhotoWriteLocks
import com.markfoundry.gallery.backup.TargetUnavailable
import com.markfoundry.gallery.convert.TrashWait
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import java.io.IOException
import kotlinx.coroutines.delay

/** The library item a record describes, enough of it for a Trash or Restore request (its Uri, name and folder). */
internal fun FreeUpRecord.item(): MediaItem = MediaItem(
    id = mediaId, isVideo = video, mime = mime, name = name, takenMs = takenMs, dateSource = DateSource.UNKNOWN, sizeBytes = sizeBytes,
    width = 0, height = 0, durationMs = 0, bucket = "", relativePath = folder, favorite = favorite, untyped = untyped,
)

/**
 * The move to Trash (design 4.1, 3.4, 4.5), from the screen: it may show Android's dialog. Batch by batch, at most
 * [FreeUpLimits.BATCH_SIZE] items, groups whole:
 * 1. the quick look: each copy still listed with its size ([CopyReader.look]);
 * 2. [FreeUpGate]: under the photos' locks ([PhotoWriteLocks.tryWithLocks]), each row read again (in the library, same size,
 *    DATE_MODIFIED and GENERATION_MODIFIED) and the whole file hashed again; it must be the checked bytes;
 * 3. [FreeUpState.MOVING] written, then the request sent ([TrashRequests.trash]) and waited for ([TrashWait]: two minutes, or a
 *    moment after an answer); the locks go when the wait ends;
 * 4. settled from MediaStore, never from the answer: in Trash and the bytes there are the checked ones ([AfterMove]) is
 *    [FreeUpState.IN_TRASH]; changed is put back; still in the library after an answer is declined ([FreeUpState.VERIFIED] again);
 *    with no answer it stays [FreeUpState.MOVING] for recovery. A group with a member that did not land is put back whole.
 * A batch that does not end [MoveEnd.DONE] ends the move. It never deletes anything.
 */
class FreeUpMover(
    private val store: FreeUpStore,
    private val local: LocalPort,
    private val copies: CopyReader,
    private val running: FreeUpRunning,
    private val now: () -> Long = System::currentTimeMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val batchSize: Int = FreeUpLimits.BATCH_SIZE,
    private val pollMs: Long = POLL_MS,
) {
    private class Tally(
        var end: MoveEnd = MoveEnd.DONE,
        var moved: Int = 0,
        var movedBytes: Long = 0,
        var trashEndsSec: Long = 0,
        var notMoved: Int = 0,
        var changed: Int = 0,
        var inUse: Int = 0,
        var copyMissing: Int = 0,
        var alreadyInTrash: Int = 0,
        var putBack: Int = 0,
        var waiting: Int = 0,
    ) {
        fun result(batch: String) = MoveResult(end, moved, movedBytes, trashEndsSec, notMoved, changed, inUse, copyMissing, alreadyInTrash, putBack, waiting, batch)
    }

    suspend fun move(requests: TrashRequests, stop: () -> Boolean, progress: (MoveProgress) -> Unit): MoveResult {
        if (!running.tryEnter()) return MoveResult(MoveEnd.BUSY)
        try {
            return moveAll(requests, stop, progress)
        } catch (e: FreeUpStoreFull) {
            return MoveResult(MoveEnd.NO_ROOM)
        } finally {
            running.exit()
        }
    }

    private suspend fun moveAll(requests: TrashRequests, stop: () -> Boolean, progress: (MoveProgress) -> Unit): MoveResult {
        if (!local.canReadOriginals) return MoveResult(MoveEnd.LOCATION_ACCESS_LOST)
        val dest = copies.destination
        // A check of another destination (or of this one under another stamp) proves nothing here: dropped at once.
        val stale = store.all().filter { it.state == FreeUpState.VERIFIED && (it.target != dest.target || it.stamp != dest.stamp) }
        store.remove(stale.map { it.storeKey })
        val batches = FreeUpRules.batches(store.of(dest.target), dest, now(), batchSize)
        if (batches.isEmpty()) return MoveResult(if (stale.isNotEmpty()) MoveEnd.DESTINATION_CHANGED else MoveEnd.NOTHING_TO_MOVE)
        try {
            copies.prepare()
        } catch (e: TargetUnavailable) {
            return MoveResult(MoveEnd.DESTINATION_GONE, notMoved = batches.sumOf { it.size })
        }
        val total = batches.sumOf { it.size }
        val moveId = "m${now()}"
        val tally = Tally()
        for ((n, batch) in batches.withIndex()) {
            if (stop()) {
                tally.end = MoveEnd.STOPPED
                tally.notMoved += batches.drop(n).sumOf { it.size }
                break
            }
            val end = one(batch, "$moveId/$n", requests, tally)
            progress(MoveProgress(tally.moved, total))
            if (end != MoveEnd.DONE) {
                tally.end = end
                tally.notMoved += batches.drop(n + 1).sumOf { it.size }
                break
            }
        }
        return tally.result(moveId)
    }

    /** The unit a record moves with: its group, or itself. */
    private fun unitOf(r: FreeUpRecord) = r.group.ifEmpty { "id:${r.mediaId}" }

    /** Of [ok], those whose whole group is in it: a group with a member left out stays whole on the phone. */
    private fun wholeGroups(batch: List<FreeUpRecord>, ok: Set<Long>): Set<Long> {
        val broken = batch.filter { it.mediaId !in ok }.mapTo(HashSet(), ::unitOf)
        return ok.filterTo(HashSet()) { id -> batch.first { it.mediaId == id }.let(::unitOf) !in broken }
    }

    private suspend fun one(batch: List<FreeUpRecord>, batchId: String, requests: TrashRequests, tally: Tally): MoveEnd {
        // 1. The copies are still there, with their sizes.
        val looks = try {
            copies.look(batch.associate { it.destPath to it.sizeBytes })
        } catch (e: TargetUnavailable) {
            tally.notMoved += batch.size
            return MoveEnd.DESTINATION_GONE
        }
        val changes = ArrayList<FreeUpRecord>()
        val looked = HashSet<Long>()
        for (r in batch) {
            when (looks[r.destPath]) {
                CopyLook.THERE -> looked += r.mediaId
                CopyLook.MISSING -> changes += r.copy(state = FreeUpState.NO_MATCH, why = FreeUpWhy.COPY_MISSING, sha256 = "", verifiedAt = 0).also { tally.copyMissing++ }
                CopyLook.OTHER_SIZE -> changes += r.copy(state = FreeUpState.NO_MATCH, why = FreeUpWhy.COPY_DIFFERENT, sha256 = "", verifiedAt = 0).also { tally.copyMissing++ }
                CopyLook.NOT_CHECKED, null -> tally.notMoved++
            }
        }
        store.put(changes)
        val candidates = batch.filter { it.mediaId in wholeGroups(batch, looked) }
        tally.notMoved += looked.size - candidates.size
        if (candidates.isEmpty()) return MoveEnd.DONE
        // 2 and 3, under the locks: looked at once more, written MOVING, asked, waited for.
        val asked = FreeUpGate.release(candidates, local) { sending, before ->
            tally.inUse += before.inUse
            tally.changed += before.changed
            tally.alreadyInTrash += before.left
            tally.notMoved += before.unread + before.partners
            store.put(before.settled)
            if (sending.isEmpty()) return@release null
            check(sending.size <= batchSize && sending.size <= FreeUpLimits.MAX_URIS) { "a batch is never bigger than the request Android takes" }
            val moving = sending.map { it.copy(state = FreeUpState.MOVING, batch = batchId, sentAt = now()) }
            store.put(moving)
            val seen = requests.answered
            val seenUnasked = requests.unasked
            requests.trash(moving.map { it.item() })?.join()
            Asked(moving, before.rows, waitFor(moving.map { it.ref }, wantTrashed = true, requests, seen, seenUnasked))
        }
        return when (asked) {
            null -> MoveEnd.DONE
            Gated.AccessLost -> MoveEnd.LOCATION_ACCESS_LOST
            // 4. What MediaStore says now.
            is Asked -> settle(asked, requests, tally)
        }
    }

    /** What the gate sent and what came of the wait. */
    private class Asked(val sent: List<FreeUpRecord>, val before: Map<Long, LocalRow>, val wait: TrashWait.End) : Gated

    private suspend fun settle(asked: Asked, requests: TrashRequests, tally: Tally): MoveEnd {
        val t = now()
        val landed = HashMap<Long, FreeUpRecord>()
        val changed = ArrayList<FreeUpRecord>()
        val stayed = ArrayList<FreeUpRecord>()
        val updates = ArrayList<FreeUpRecord>()
        var waiting = 0
        for (r in asked.sent) {
            val row = try {
                local.row(r.ref)
            } catch (e: IOException) {
                waiting++
                continue
            }
            when {
                row == null -> updates += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.GONE).also { tally.alreadyInTrash++ }
                row.trashed -> when (AfterMove.check(local, r, row, asked.before[r.mediaId])) {
                    AfterMove.Verdict.SAME -> landed[r.mediaId] = r.copy(state = FreeUpState.IN_TRASH, why = null, trashedAt = t, expiresSec = row.expiresSec)
                    // Never ours to count: it waits as LEFT until it is put back (written before the Restore request).
                    AfterMove.Verdict.CHANGED -> changed += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.CHANGED_WHILE_MOVED, trashedAt = t, expiresSec = row.expiresSec)
                    AfterMove.Verdict.UNKNOWN -> waiting++
                }
                asked.wait.settlesAsAnswered -> stayed += r.copy(state = FreeUpState.VERIFIED, batch = "", sentAt = 0)
                else -> waiting++
            }
        }
        // A group leaves whole: one member that did not land puts the others back.
        val incomplete = asked.sent.filter { it.mediaId !in landed }.mapTo(HashSet(), ::unitOf)
        val repair = landed.values.filter { unitOf(it) in incomplete }
        repair.forEach { landed.remove(it.mediaId) }
        store.put(updates + stayed + changed + landed.values + repair)
        tally.waiting += waiting
        tally.notMoved += stayed.size
        if (changed.isNotEmpty() || repair.isNotEmpty()) {
            val back = restore(changed + repair, requests)
            tally.putBack += back.count { it.why == FreeUpWhy.CHANGED_WHILE_MOVED && it.state == FreeUpState.PUT_BACK }
            tally.notMoved += back.count { it.why == FreeUpWhy.TAKEN_BACK }
            // A member of a broken group that could not be taken out of Trash is still a checked item there: it counts as moved.
            back.filter { it.state == FreeUpState.IN_TRASH }.forEach { landed[it.mediaId] = it }
        }
        tally.moved += landed.size
        tally.movedBytes += landed.values.sumOf { it.sizeBytes }
        landed.values.map { it.expiresSec }.filter { it > 0 }.minOrNull()?.let { e -> tally.trashEndsSec = if (tally.trashEndsSec == 0L) e else minOf(tally.trashEndsSec, e) }
        return when (asked.wait) {
            TrashWait.End.DONE -> if (stayed.isEmpty()) MoveEnd.DONE else MoveEnd.DECLINED
            TrashWait.End.ANSWERED -> if (stayed.isEmpty() && waiting == 0) MoveEnd.DONE else MoveEnd.DECLINED
            TrashWait.End.NOT_ASKED -> MoveEnd.COULD_NOT_ASK
            TrashWait.End.WAITED_OUT, TrashWait.End.CANCELLED -> MoveEnd.NO_ANSWER
        }
    }

    /**
     * Takes [items] out of Trash and returns each as MediaStore has it after: back in the library is [FreeUpState.PUT_BACK]; one
     * that changed while moved and is still in Trash stays [FreeUpState.LEFT]; a group member still in Trash stays
     * [FreeUpState.IN_TRASH].
     */
    private suspend fun restore(items: List<FreeUpRecord>, requests: TrashRequests): List<FreeUpRecord> {
        val seen = requests.answered
        val seenUnasked = requests.unasked
        requests.restore(items.map { it.item() })?.join()
        waitFor(items.map { it.ref }, wantTrashed = false, requests, seen, seenUnasked)
        val out = items.map { r ->
            val looked = runCatching { local.row(r.ref) }
            val row = looked.getOrNull()
            when {
                // Not known: as if it were still in Trash, so it is never counted as back.
                looked.isFailure -> r.stillInTrash()
                row == null -> r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.GONE)
                !row.trashed -> r.copy(state = FreeUpState.PUT_BACK, why = r.why ?: FreeUpWhy.TAKEN_BACK)
                else -> r.stillInTrash()
            }
        }
        store.put(out)
        return out
    }

    private fun FreeUpRecord.stillInTrash(): FreeUpRecord =
        if (why == FreeUpWhy.CHANGED_WHILE_MOVED) copy(state = FreeUpState.LEFT) else copy(state = FreeUpState.IN_TRASH, why = null)

    /** Waits until every one of [refs] is in Trash ([wantTrashed]) or out of it, an answer was seen a moment ago, or the time is up. */
    private suspend fun waitFor(refs: List<LocalRef>, wantTrashed: Boolean, requests: TrashRequests, seen: Int, seenUnasked: Int): TrashWait.End {
        val wait = TrashWait(now())
        while (true) {
            val all = refs.all { ref -> runCatching { local.row(ref)?.trashed }.getOrNull() == wantTrashed }
            if (!all && requests.unasked > seenUnasked) return TrashWait.End.NOT_ASKED
            wait.poll(now(), all, requests.answered > seen, cancelled = false)?.let { return it }
            pause(pollMs)
        }
    }

    /** "Put them back": the items of the move [batch] that are in Trash are taken out again. Their count, from MediaStore. */
    suspend fun putBack(requests: TrashRequests, batch: String): Int = locked {
        val items = store.all().filter { it.state == FreeUpState.IN_TRASH && (it.batch == batch || it.batch.startsWith("$batch/")) }
        if (items.isEmpty()) 0 else restore(items.map { it.copy(why = FreeUpWhy.TAKEN_BACK) }, requests).count { it.state == FreeUpState.PUT_BACK }
    } ?: 0

    /** Items whose bytes in Trash were not the checked ones (found by recovery) are taken out of Trash. Their count. */
    suspend fun putBackChanged(requests: TrashRequests): Int = locked {
        val items = store.all().filter { it.state == FreeUpState.LEFT && it.why == FreeUpWhy.CHANGED_WHILE_MOVED }
            .filter { r -> runCatching { local.row(r.ref)?.trashed }.getOrNull() == true }
        if (items.isEmpty()) 0 else restore(items, requests).count { it.state == FreeUpState.PUT_BACK }
    } ?: 0

    private suspend fun <T> locked(block: suspend () -> T): T? {
        if (!running.tryEnter()) return null
        try {
            return block()
        } catch (e: FreeUpStoreFull) {
            return null
        } finally {
            running.exit()
        }
    }

    companion object {
        const val POLL_MS = 500L
    }
}

/** What [FreeUpGate.release] hands back: what the request did, or that location access was lost (nothing was sent). */
internal sealed interface Gated {
    data object AccessLost : Gated
}

/**
 * The last look before a Trash request (design 1.3, 3.5): taken under the photos' locks, which are held until [send] returns (the
 * end of the request's wait), so no Replace original, turn or date write slips in between. The only way into a Trash request.
 */
internal object FreeUpGate {
    /** The look, counted: [settled] are the records whose state it changed (changed, gone, in Trash), [rows] the row values just before. */
    class Before(
        val settled: List<FreeUpRecord>,
        val rows: Map<Long, LocalRow>,
        val inUse: Int,
        val changed: Int,
        val left: Int,
        val unread: Int,
        val partners: Int,
    )

    suspend fun release(batch: List<FreeUpRecord>, local: LocalPort, send: suspend (sending: List<FreeUpRecord>, before: Before) -> Gated?): Gated? =
        PhotoWriteLocks.tryWithLocks(batch.map { it.mediaId }) { held ->
            val settled = ArrayList<FreeUpRecord>()
            val rows = HashMap<Long, LocalRow>()
            val ok = HashSet<Long>()
            var inUse = 0
            var changed = 0
            var left = 0
            var unread = 0
            for (r in batch) {
                if (r.mediaId !in held) {
                    inUse++
                    continue
                }
                val row = try {
                    local.row(r.ref)
                } catch (e: IOException) {
                    unread++
                    continue
                }
                when {
                    row == null -> settled += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.GONE).also { left++ }
                    row.trashed -> settled += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.ALREADY_IN_TRASH).also { left++ }
                    row.sizeBytes != r.sizeBytes || row.modifiedSec * 1000 != r.modifiedMs || row.generation != r.generation ->
                        settled += r.copy(state = FreeUpState.NO_MATCH, why = FreeUpWhy.PHOTO_CHANGED, sha256 = "", verifiedAt = 0).also { changed++ }
                    else -> {
                        val read = try {
                            BracketedRead.read(local, r.ref, trashed = false)
                        } catch (e: LocationAccessLost) {
                            return@tryWithLocks Gated.AccessLost
                        }
                        when {
                            read is LocalRead.Read && read.row == row && read.print.size == r.sizeBytes && read.print.sha256 == r.sha256 -> {
                                ok += r.mediaId
                                rows[r.mediaId] = row
                            }
                            read is LocalRead.Read || read == LocalRead.Changing ->
                                settled += r.copy(state = FreeUpState.NO_MATCH, why = FreeUpWhy.PHOTO_CHANGED, sha256 = "", verifiedAt = 0).also { changed++ }
                            read == LocalRead.Gone -> settled += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.ALREADY_IN_TRASH).also { left++ }
                            else -> unread++
                        }
                    }
                }
            }
            // A group leaves whole: a member that is not going keeps the others (they stay checked).
            val units = batch.groupBy { it.group.ifEmpty { "id:${it.mediaId}" } }
            val sending = ArrayList<FreeUpRecord>()
            var partners = 0
            for (members in units.values) {
                if (members.all { it.mediaId in ok }) sending += members else partners += members.count { it.mediaId in ok }
            }
            send(sending, Before(settled, rows, inUse, changed, left, unread, partners))
        }
}

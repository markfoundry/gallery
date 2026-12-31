package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.Fingerprint
import com.markfoundry.gallery.actions.PhotoWriteLocks
import com.markfoundry.gallery.convert.TrashWait
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.sealedbucket.backup.TargetUnavailable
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
 *    A bucket's copies are looked at once more right before the request (after the photos were read again), and every batch
 *    checks the 24 hours of each photo's check again there ([FreeUpRules.isValid]): a photo whose check is older by then is not
 *    sent and is counted apart ([MoveResult.expired]), while the others still go.
 * 5. a bucket only: the copies of every photo in Trash with no look since it got there ([AfterMoveLook]: this batch's, a late
 *    Allow's, one a kill left) are looked at again; those gone or changed (an erase on another device in between) are filed under
 *    their move's "gone" batch ([MoveResult.goneBatch]), so the screen offers to put exactly those back. One that cannot be looked at
 *    is counted ([MoveResult.notLookedAfter]) and said, and looked at again by the next session.
 * A batch that does not end [MoveEnd.DONE] ends the move. It never deletes anything.
 *
 * [elapsed] times every wait (never the wall clock, which can be set back); [sent] remembers when each request went out, for
 * recovery's wait. [current] is the destination as `backup.json` and the mounted volumes say now, asked before every batch: a
 * change, or the drive gone, ends the move. [offered]: when given, the ids the rules offer now with their group's size in the
 * library, so an item checked on Monday and put in an album on Tuesday stays (only those and whole groups of them move). [counted]:
 * when given, the ids the confirm counted ([FreeUpSummary.verifiedIds]): one checked since it was built stays ([MoveResult.notCounted]),
 * so the move never sends what the confirm's words were not about. [inFull]: the
 * kept choices' "Check videos in full": a copy only spot-checked is then not enough ([FreeUpRules.isValid]) and stays for a new check.
 * [otherTrashAt]: when this app last sent another feature's Trash request ([InAppTrash.lastAt]); by default one just did, so the gate
 * takes nothing of an earlier request in Trash as ours, in the late Allow's window or after it ([FreeUpRules.noOtherTrashSince]).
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
    private val elapsed: () -> Long = now,
    private val sent: SentTimes = SentTimes(),
    private val current: () -> Pair<FreeUpDestination?, FreeUpRefusal?> = { copies.destination to null },
    private val offered: Map<Long, Int>? = null,
    private val counted: Set<Long>? = null,
    private val inFull: Boolean,
    /** What each offered item's ledger row says of its upload now ([MovePlan.proofs]); null: no Quick-checked record moves. */
    private val proofs: Map<Long, UploadProof>? = null,
    private val otherTrashAt: () -> Long = { Long.MAX_VALUE },
) {
    private data class Tally(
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
        var notOffered: Int = 0,
        var notCounted: Int = 0,
        var landedEarlier: Int = 0,
        var copyGone: Int = 0,
        var notLookedAfter: Int = 0,
        var expired: Int = 0,
        var changedThenTrashed: Int = 0,
        val moveId: String = "",
    ) {
        fun result(batch: String) = MoveResult(
            end, moved, movedBytes, trashEndsSec, notMoved, changed, inUse, copyMissing, alreadyInTrash, putBack, waiting, batch, notOffered, landedEarlier,
            copyGone = copyGone, goneBatch = if (copyGone > 0) goneBatchOf(moveId) else "", notLookedAfter = notLookedAfter, expired = expired,
            notCounted = notCounted, changedThenTrashed = changedThenTrashed,
        )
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
        // One whose request went out stays for recovery: if a late Allow trashed it, its bytes there decide.
        val stale = store.all().filter { it.state == FreeUpState.VERIFIED && !it.askedOnce && (it.target != dest.target || it.stamp != dest.stamp) }
        store.remove(stale.map { it.storeKey })
        val here = store.of(dest.target)
        // Read as far as the choices ask now ([inFull]): a spot-checked copy is not enough once "Check videos in full" is on. Only what
        // the confirm counted ([counted]); a group with a member it did not count stays whole.
        val batches = FreeUpRules.batches(if (counted == null) here else here.filter { it.mediaId in counted }, dest, now(), batchSize, offered, inFull, proofs != null, proofs)
        val byRules = FreeUpRules.batches(here, dest, now(), batchSize, offered, inFull, proofs != null, proofs).sumOf { it.size }
        // Checked, but not what the rules offer now (an album, a tag, a date since, or other choices): it stays.
        // Quick-checked, and the ledger row no longer says what it said at the check (backed up again since): counted by the summary
        // (it has no ledger), not moved here. It stays, and is said with those that stay, so the count asked for is accounted for.
        // One count of both: everything the summary counts (checked, by the choices' method) less what the rules move now, so a record
        // that is not offered and whose row changed too is in it once, not in neither.
        val notOffered = FreeUpRules.batches(here, dest, now(), batchSize, inFull = inFull, quick = proofs != null).sumOf { it.size } - byRules
        // Checked since the confirm was built (a request settled back to checked, a check that ended): it stays too.
        val notCounted = byRules - batches.sumOf { it.size }
        if (batches.isEmpty()) {
            return MoveResult(if (stale.isNotEmpty()) MoveEnd.DESTINATION_CHANGED else MoveEnd.NOTHING_TO_MOVE, notOffered = notOffered, notCounted = notCounted)
        }
        try {
            copies.prepare()
        } catch (e: TargetUnavailable) {
            return MoveResult(MoveEnd.DESTINATION_GONE, notMoved = batches.sumOf { it.size })
        }
        val total = batches.sumOf { it.size }
        val moveId = "m${now()}"
        var tally = Tally(notOffered = notOffered, notCounted = notCounted, moveId = moveId)
        // Photos that reached Trash with no look after it (a late Allow or a kill, settled before this move): looked at first.
        lookAfter(tally)
        for ((n, batch) in batches.withIndex()) {
            if (stop()) {
                tally.end = MoveEnd.STOPPED
                tally.notMoved += batches.drop(n).sumOf { it.size }
                break
            }
            // The destination as it is now: another one chosen, the card formatted again, or the drive gone, and nothing more goes.
            val (nowDest, why) = current()
            if (nowDest == null || nowDest.target != dest.target || nowDest.stamp != dest.stamp) {
                tally.end = if (why == FreeUpRefusal.NOT_CONNECTED) MoveEnd.DESTINATION_GONE else MoveEnd.DESTINATION_CHANGED
                tally.notMoved += batches.drop(n).sumOf { it.size }
                break
            }
            val before = tally.copy()
            val end = try {
                one(batch, "$moveId/$n", requests, tally)
            } catch (e: FreeUpStoreFull) {
                // No room for the list before this batch's request (every later write is guarded): none of it went. The batches
                // before it stay counted, with the move's id, so the screen can say what is in Trash and put it back.
                tally = before.copy(end = MoveEnd.NO_ROOM, notMoved = before.notMoved + batches.drop(n).sumOf { it.size })
                break
            }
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
        // 1. The copies are still there, with their sizes (and, for a bucket, the hashes they were checked with).
        val looks = try {
            lookAt(batch)
        } catch (e: TargetUnavailable) {
            tally.notMoved += batch.size
            return MoveEnd.DESTINATION_GONE
        }
        val looked = sortLooks(batch, looks, tally)
        val candidates = batch.filter { it.mediaId in wholeGroups(batch, looked) }
        tally.notMoved += looked.size - candidates.size
        if (candidates.isEmpty()) return MoveEnd.DONE
        // 2 and 3, under the locks: looked at once more, written MOVING, asked, waited for.
        var changedEarlier: List<FreeUpRecord> = emptyList()
        val asked = FreeUpGate.release(candidates, local, now(), otherTrashAt()) { sending, before ->
            tally.inUse += before.inUse
            // A late Allow that trashed a photo changed since its check is counted once (below): as put back, or as changed when its
            // Restore is declined; never in both.
            tally.changed += before.changed
            tally.alreadyInTrash += before.left
            tally.changedThenTrashed += before.changedThenTrashed
            tally.landedEarlier += before.landedEarlier
            tally.notMoved += before.unread + before.partners
            store.put(before.settled)
            changedEarlier = before.changedInTrash
            if (sending.isEmpty()) return@release null
            val going = lastLook(sending, tally) ?: return@release Gated.Gone
            if (going.isEmpty()) return@release null
            check(going.size <= batchSize && going.size <= FreeUpLimits.MAX_URIS) { "a batch is never bigger than the request Android takes" }
            val asking = now()
            // A photo moved before, put back and checked again has had no look after this move yet.
            val moving = going.map { it.copy(state = FreeUpState.MOVING, batch = batchId, sentAt = asking, firstSentAt = asking, lookedAfter = false) }
            store.put(moving)
            sent.mark(moving.map { it.storeKey }, elapsed())
            // A request Android cannot show is counted before the job ends; an answer only after it (the counts are the process's, and
            // the job can wait behind another action's dialogs, whose answers must not end this wait).
            val seenUnasked = requests.unasked
            requests.trash(moving.map { it.item() })?.join()
            val seen = requests.answered
            // Only now is the request out: the app's bulk-action lock may have held it behind another action's dialogs. Its time is
            // taken again for the end of a late Allow's window; the first stays its start (FreeUpRules.answers).
            val out = moving.map { it.copy(sentAt = now()) }
            try {
                store.put(out)
            } catch (e: FreeUpStoreFull) {
                // Not written: on disk they keep the first time, which a kill now would settle by; the live settle uses these.
            }
            sent.mark(out.map { it.storeKey }, elapsed())
            Asked(out, before.rows, waitFor(out.map { it.ref }, wantTrashed = true, requests, seen, seenUnasked))
        }
        val end = when (asked) {
            null -> MoveEnd.DONE
            Gated.AccessLost -> MoveEnd.LOCATION_ACCESS_LOST
            Gated.Gone -> MoveEnd.DESTINATION_GONE
            // 4. What MediaStore says now.
            is Asked -> settle(asked, requests, tally)
        }
        // 5. A bucket's copies of what is in Trash with no look since (this batch's, and what a late Allow put there) are looked at.
        lookAfter(tally)
        // A late Allow of an earlier request that trashed a photo changed since its check: out of Trash again, never left there.
        if (changedEarlier.isNotEmpty()) {
            val back = restore(changedEarlier, requests)
            tally.putBack += back.count { it.state == FreeUpState.PUT_BACK }
            // Declined: still in Trash with no checked copy, counted as changed so the screen says it.
            tally.changed += back.count { it.isChangedLeft }
        }
        return end
    }

    /** Step 5 ([AfterMoveLook]) for a bucket: what it found is counted, and what it could not look at is what the page says. */
    private fun lookAfter(tally: Tally) {
        if (!copies.destination.isBucket) return
        val count = try {
            AfterMoveLook.run(store, copies, tally.moveId)
        } catch (e: FreeUpStoreFull) {
            // Nothing was marked: each stays as it was, not looked at, and is looked at again next time.
            AfterLookCount(pending = AfterMoveLook.pending(store.of(copies.destination.target)).size)
        }
        tally.copyGone += count.gone
        tally.notLookedAfter = count.pending
    }

    /** Sorts [records] by [looks]: those whose copy is there (their ids); one gone or changed is kept on the phone, one not looked at stays checked. */
    private fun sortLooks(records: List<FreeUpRecord>, looks: Map<String, CopyLook>, tally: Tally): Set<Long> {
        val changes = ArrayList<FreeUpRecord>()
        val there = HashSet<Long>()
        for (r in records) {
            when (looks[r.destPath]) {
                CopyLook.THERE -> there += r.mediaId
                CopyLook.MISSING -> changes += r.copy(state = FreeUpState.NO_MATCH, why = FreeUpWhy.COPY_MISSING, sha256 = "", verifiedAt = 0).also { tally.copyMissing++ }
                CopyLook.OTHER_SIZE -> changes += r.copy(state = FreeUpState.NO_MATCH, why = FreeUpWhy.COPY_DIFFERENT, sha256 = "", verifiedAt = 0).also { tally.copyMissing++ }
                CopyLook.NOT_CHECKED, null -> tally.notMoved++
            }
        }
        store.put(changes)
        return there
    }

    /**
     * Right before Android is asked, after the photos were read again (which can take a while): [sending] still within the 24 hours of its
     * check, and for a bucket its copy looked at once more. What fails stays on the phone with its group whole: an expired check is counted
     * apart ([Tally.expired]: it needs a new check). Null when the bucket cannot be looked at now (no unmetered network): nothing is asked.
     */
    private fun lastLook(sending: List<FreeUpRecord>, tally: Tally): List<FreeUpRecord>? {
        val dest = copies.destination
        val t = now()
        val (fresh, old) = sending.partition { FreeUpRules.movable(it, dest, t, inFull, proofs) }
        tally.expired += old.size
        val there = if (!dest.isBucket || fresh.isEmpty()) {
            fresh.mapTo(HashSet()) { it.mediaId }
        } else {
            val looks = try {
                lookAt(fresh)
            } catch (e: TargetUnavailable) {
                tally.notMoved += fresh.size
                return null
            }
            sortLooks(fresh, looks, tally)
        }
        val going = sending.filter { it.mediaId in wholeGroups(sending, there) }
        tally.notMoved += there.size - going.size
        return going
    }

    /**
     * The copies of [records] looked at: with the hashes they were checked with when the reader knows them ([HashedLook]), and the tags
     * their read-backs gave ([FreeUpRecord.copyTag]), else the sizes.
     */
    private fun lookAt(records: List<FreeUpRecord>): Map<String, CopyLook> {
        val hashed = copies as? HashedLook ?: return copies.look(records.associate { it.destPath to it.sizeBytes })
        fun prints(of: List<FreeUpRecord>) = of.associate { it.destPath to Fingerprint(it.sizeBytes, it.sha256) }
        // A Quick-checked copy was never read back: it is looked at as its check looked at it (the same method, no weaker one).
        val (quick, read) = records.partition { it.readLevel == ReadLevel.QUICK }
        val out = HashMap<String, CopyLook>()
        if (read.isNotEmpty()) out += hashed.lookHashed(prints(read), FreeUpRules.copyTags(read))
        if (quick.isNotEmpty()) out += hashed.lookQuick(prints(quick), FreeUpRules.copyTags(quick))
        return out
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
                // Not visible is not gone (access taken back, a card removed): it waits as MOVING for recovery.
                row == null && !local.absenceIsGone(r.volume) -> waiting++
                row == null -> updates += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.GONE).also { tally.alreadyInTrash++ }
                row.trashed -> when (AfterMove.check(local, r, row, asked.before[r.mediaId])) {
                    AfterMove.Verdict.SAME -> landed[r.mediaId] = r.copy(state = FreeUpState.IN_TRASH, why = null, trashedAt = t, expiresSec = row.expiresSec)
                    // Never ours to count: it waits as LEFT until it is put back (written before the Restore request).
                    AfterMove.Verdict.CHANGED -> changed += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.CHANGED_WHILE_MOVED, trashedAt = t, expiresSec = row.expiresSec)
                    AfterMove.Verdict.UNKNOWN -> waiting++
                }
                // Declined: checked as before, its request remembered (an Allow that still comes is checked in Trash).
                asked.wait.settlesAsAnswered -> stayed += r.copy(state = FreeUpState.VERIFIED)
                else -> waiting++
            }
        }
        // A group leaves whole: one member that did not land puts the others back.
        val incomplete = asked.sent.filter { it.mediaId !in landed }.mapTo(HashSet(), ::unitOf)
        val repair = landed.values.filter { unitOf(it) in incomplete }
        repair.forEach { landed.remove(it.mediaId) }
        // With no room this is not written and the changed ones are still put back: on disk they stay MOVING, which recovery
        // settles again and a delete confirm treats as unknown. The move then ends NO_ROOM, with this batch's counts.
        val written = putIfRoom(updates + stayed + changed + landed.values + repair)
        tally.waiting += waiting
        tally.notMoved += stayed.size
        if (changed.isNotEmpty() || repair.isNotEmpty()) {
            val back = restore(changed + repair, requests)
            tally.putBack += back.count { it.why == FreeUpWhy.CHANGED_WHILE_MOVED && it.state == FreeUpState.PUT_BACK }
            tally.changed += back.count { it.isChangedLeft }
            tally.notMoved += back.count { it.why == FreeUpWhy.TAKEN_BACK }
            // A member of a broken group that could not be taken out of Trash is still a checked item there: it counts as moved.
            back.filter { it.state == FreeUpState.IN_TRASH }.forEach { landed[it.mediaId] = it }
        }
        tally.moved += landed.size
        tally.movedBytes += landed.values.sumOf { it.sizeBytes }
        landed.values.map { it.expiresSec }.filter { it > 0 }.minOrNull()?.let { e -> tally.trashEndsSec = if (tally.trashEndsSec == 0L) e else minOf(tally.trashEndsSec, e) }
        if (!written) return MoveEnd.NO_ROOM
        return when (asked.wait) {
            TrashWait.End.DONE -> if (stayed.isEmpty()) MoveEnd.DONE else MoveEnd.DECLINED
            TrashWait.End.ANSWERED -> if (stayed.isEmpty() && waiting == 0) MoveEnd.DONE else MoveEnd.DECLINED
            TrashWait.End.NOT_ASKED -> MoveEnd.COULD_NOT_ASK
            TrashWait.End.WAITED_OUT, TrashWait.End.CANCELLED -> MoveEnd.NO_ANSWER
        }
    }

    /**
     * Takes [items] out of Trash in requests of at most [batchSize], groups whole ([FreeUpRules.putBackChunks]), one after the other.
     * It stops at the first request that did not bring every item of it back (declined, no answer, could not ask): the rest stay
     * where they are, in Trash under their records, for the next try. Returns the settled records of the requests sent, each as
     * MediaStore has it after: back in the library is [FreeUpState.PUT_BACK]; one that changed while moved and is still in Trash
     * stays [FreeUpState.LEFT]; a group member still in Trash stays [FreeUpState.IN_TRASH].
     */
    private suspend fun restore(items: List<FreeUpRecord>, requests: TrashRequests, onSent: () -> Unit = {}): List<FreeUpRecord> {
        val out = ArrayList<FreeUpRecord>(items.size)
        for (chunk in FreeUpRules.putBackChunks(items, batchSize)) {
            val settled = restoreOnce(chunk, requests, onSent)
            out += settled
            if (settled.any { it.state == FreeUpState.IN_TRASH || it.isChangedLeft }) break
        }
        return out
    }

    private suspend fun restoreOnce(items: List<FreeUpRecord>, requests: TrashRequests, onSent: () -> Unit): List<FreeUpRecord> {
        val seenUnasked = requests.unasked
        requests.restore(items.map { it.item() })?.join()
        val seen = requests.answered
        // Out: Android showed it (or media management did it), so a start that sent it does not ask again in this process.
        if (requests.unasked == seenUnasked) onSent()
        waitFor(items.map { it.ref }, wantTrashed = false, requests, seen, seenUnasked)
        val out = items.map { r ->
            val looked = runCatching { local.row(r.ref) }
            val row = looked.getOrNull()
            when {
                // Not known: as if it were still in Trash, so it is never counted as back.
                looked.isFailure -> r.stillInTrash()
                row == null && !local.absenceIsGone(r.volume) -> r.stillInTrash()
                // Gone while it was in Trash (an Empty trash at the same moment): freed, as recovery would say.
                row == null && r.state == FreeUpState.IN_TRASH -> r.copy(state = FreeUpState.FREED, why = null, freedAt = now())
                row == null -> r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.GONE)
                !row.trashed -> r.copy(state = FreeUpState.PUT_BACK, why = r.why ?: FreeUpWhy.TAKEN_BACK)
                else -> r.stillInTrash()
            }
        }
        putIfRoom(out)
        return out
    }

    /**
     * Writes [records] after a batch's answer or a put back, or not when the phone has no room: what Android did stands either way,
     * and the next settle files it again from MediaStore (a photo out of Trash is put back). Putting back is the safe way, so a full
     * disk never stops it. False when they were not written.
     */
    private fun putIfRoom(records: List<FreeUpRecord>): Boolean = try {
        store.put(records)
        true
    } catch (e: FreeUpStoreFull) {
        // Not written: see above.
        false
    }

    private fun FreeUpRecord.stillInTrash(): FreeUpRecord =
        if (why == FreeUpWhy.CHANGED_WHILE_MOVED) copy(state = FreeUpState.LEFT) else copy(state = FreeUpState.IN_TRASH, why = null)

    /**
     * Waits until every one of [refs] is in Trash ([wantTrashed]) or out of it (or gone from view: then there is nothing more to wait
     * for, and the settling decides), an answer was seen a moment ago, or the time is up, on the [elapsed] clock.
     */
    private suspend fun waitFor(refs: List<LocalRef>, wantTrashed: Boolean, requests: TrashRequests, seen: Int, seenUnasked: Int): TrashWait.End {
        val wait = TrashWait(elapsed())
        while (true) {
            val all = refs.all { ref -> runCatching { local.row(ref) }.fold({ it == null || it.trashed == wantTrashed }, { false }) }
            if (!all && requests.unasked > seenUnasked) return TrashWait.End.NOT_ASKED
            wait.poll(elapsed(), all, requests.answered > seen, cancelled = false)?.let { return it }
            pause(pollMs)
        }
    }

    /**
     * "Put them back": the items of the move [batch] that are in Trash are taken out again, [batchSize] a request. Their rows are read
     * first (one query): only a photo still as it was moved ([FreeUpRules.stillAsMoved]) is put back. One taken out by hand and
     * trashed again (by the Vault, say) is not Free up space's any more and stays where it is; one already out of Trash counts as
     * back; one deleted from Trash is freed. How many came back of how many, from MediaStore; what is still in Trash is put back by
     * the next call. A MediaStore that does not answer puts back nothing.
     */
    suspend fun putBack(requests: TrashRequests, batch: String): PutBackResult = putBackOf(requests) { it.batch == batch || it.batch.startsWith("$batch/") }

    /** "Put them back" for a bucket's photos in Trash with no look after their move ([AfterMoveLook.isPending]): exactly those. */
    suspend fun putBackNotLooked(requests: TrashRequests): PutBackResult = putBackOf(requests, AfterMoveLook::isPending)

    private suspend fun putBackOf(requests: TrashRequests, pick: (FreeUpRecord) -> Boolean): PutBackResult = locked {
        fun inBatch(r: FreeUpRecord) = r.state == FreeUpState.IN_TRASH && pick(r)
        val items = store.all().filter(::inBatch)
        if (items.isEmpty()) return@locked PutBackResult(0, 0, 0)
        val rows = try {
            local.rows(items.map { it.ref })
        } catch (e: IOException) {
            return@locked PutBackResult(0, items.size, items.size)
        }
        val sending = ArrayList<FreeUpRecord>()
        val settled = ArrayList<FreeUpRecord>()
        for (r in items) {
            if (r.mediaId !in rows) continue // its row cannot be believed: unknown, it stays
            val row = rows[r.mediaId]
            when {
                row == null && !local.absenceIsGone(r.volume) -> Unit
                row == null -> settled += r.copy(state = FreeUpState.FREED, why = null, freedAt = now())
                !row.trashed -> settled += r.copy(state = FreeUpState.PUT_BACK, why = FreeUpWhy.TAKEN_BACK)
                FreeUpRules.stillAsMoved(r, row) -> sending += r.copy(why = FreeUpWhy.TAKEN_BACK)
                else -> settled += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.PHOTO_CHANGED)
            }
        }
        putIfRoom(settled)
        val restored = if (sending.isEmpty()) emptyList() else restore(sending, requests)
        val back = (settled + restored).count { it.state == FreeUpState.PUT_BACK }
        // What is left from the records as settled here, not the store's: with no room it was not written.
        val after = (settled + restored).associateBy { it.storeKey }
        val left = items.count { inBatch(after[it.storeKey] ?: it) }
        PutBackResult(back, items.size, left, gone = items.size - back - left)
    } ?: PutBackResult(0, 0, 0, busy = true)

    /** Items whose bytes in Trash were not the checked ones (found by recovery) are taken out of Trash. Their count. */
    suspend fun putBackChanged(requests: TrashRequests): Int = tryPutBackChanged(requests) ?: 0

    /**
     * The start-up put back ([StartUp.putBackOnce]): [putBackChanged], and whether it ran: its Restore request went out (no dialog
     * of the process failed to open while it was sent; [onSent] is called then, whatever the answer), or none is left in Trash to
     * put back. False when another job held the engine, MediaStore could not be read, or the request could not be shown: then the
     * next start offers again.
     */
    suspend fun putBackChangedAtStart(requests: TrashRequests, onSent: () -> Unit = {}): Boolean = locked {
        val items = changedInTrashOrNull() ?: return@locked false
        if (items.isEmpty()) return@locked true
        var out = false
        restore(items, requests) {
            out = true
            onSent()
        }
        out || changedInTrashOrNull()?.isEmpty() == true
    } ?: false

    /** [putBackChanged], or null when another job held the engine (nothing was looked at). */
    suspend fun tryPutBackChanged(requests: TrashRequests): Int? = locked {
        val items = changedInTrash()
        if (items.isEmpty()) 0 else restore(items, requests).count { it.state == FreeUpState.PUT_BACK }
    }

    /**
     * The photos moved to Trash after they changed that are still in the very trash they were found in ([FreeUpRules.sameTrash]):
     * one taken out by hand and trashed again later (by the Vault, say) is never put back. One MediaStore query; none on a failure.
     */
    fun changedInTrash(): List<FreeUpRecord> = changedInTrashOrNull().orEmpty()

    /** [changedInTrash], or null when MediaStore did not answer (not known: nothing is put back, and nothing counts as done). */
    fun changedInTrashOrNull(): List<FreeUpRecord>? {
        val left = store.all().filter { it.isChangedLeft }
        if (left.isEmpty()) return emptyList()
        val rows = try {
            local.rows(left.map { it.ref })
        } catch (e: IOException) {
            return null
        }
        return left.filter { r -> rows[r.mediaId]?.let { FreeUpRules.sameTrash(r, it) } == true }
    }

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

        private const val GONE = "/gone"

        /** The batch the photos of move [moveId] whose copies were gone after it are filed under ([MoveResult.goneBatch]). */
        fun goneBatchOf(moveId: String): String = moveId + GONE

        fun isGoneBatch(batch: String): Boolean = batch.endsWith(GONE)
    }
}

/** What [FreeUpGate.release] hands back: what the request did, or that location access was lost (nothing was sent). */
internal sealed interface Gated {
    data object AccessLost : Gated

    /** The bucket could not be looked at right before the request (no unmetered network): nothing was asked. */
    data object Gone : Gated
}

/**
 * The last look before a Trash request (design 1.3, 3.5): taken under the photos' locks, which are held until [send] returns (the
 * end of the request's wait), so no Replace original, turn or date write slips in between. The only way into a Trash request.
 */
internal object FreeUpGate {
    /**
     * The look, counted: [settled] are the records whose state it changed (changed, gone, in Trash), [rows] the row values just
     * before. [landedEarlier]: in Trash already from an earlier request of ours, in its late Allow's window or answered late as
     * [FreeUpRules.mayBeLateAllow] allows, its bytes there the checked ones (now IN_TRASH); [changedInTrash]: in Trash from an earlier
     * request within that window but changed since the check (now LEFT, to be put back); [changedThenTrashed]: in Trash from within a
     * day of an earlier request of ours, not taken as its Allow, and not the checked bytes ([FreeUpWhy.CHANGED_THEN_TRASHED]: said,
     * never put back, and not in [left]).
     */
    class Before(
        val settled: List<FreeUpRecord>,
        val rows: Map<Long, LocalRow>,
        val inUse: Int,
        val changed: Int,
        val left: Int,
        val unread: Int,
        val partners: Int,
        val landedEarlier: Int = 0,
        val changedInTrash: List<FreeUpRecord> = emptyList(),
        val changedThenTrashed: Int = 0,
    )

    /** [otherTrashAt]: when this app last sent another feature's Trash request ([InAppTrash.lastAt]). */
    suspend fun release(batch: List<FreeUpRecord>, local: LocalPort, nowMs: Long, otherTrashAt: Long, send: suspend (sending: List<FreeUpRecord>, before: Before) -> Gated?): Gated? =
        PhotoWriteLocks.tryWithLocks(batch.map { it.mediaId }) { held ->
            val settled = ArrayList<FreeUpRecord>()
            val rows = HashMap<Long, LocalRow>()
            val ok = HashSet<Long>()
            var inUse = 0
            var changed = 0
            var left = 0
            var unread = 0
            var landedEarlier = 0
            var changedThenTrashed = 0
            val changedInTrash = ArrayList<FreeUpRecord>()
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
                    row == null && !local.absenceIsGone(r.volume) -> unread++
                    row == null -> settled += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.GONE).also { left++ }
                    // In Trash soon after a request of ours (an Allow that came late): ours only if its bytes there are the checked ones.
                    // Not when another Trash request of the app went out since ours: whose trash it is cannot be told (below, LEFT).
                    row.trashed && r.askedOnce && FreeUpRules.answers(r, row) && FreeUpRules.noOtherTrashSince(r, otherTrashAt) -> when (AfterMove.check(local, r, row, before = null)) {
                        AfterMove.Verdict.SAME -> settled += r.copy(state = FreeUpState.IN_TRASH, why = null, trashedAt = nowMs, expiresSec = row.expiresSec).also { landedEarlier++ }
                        AfterMove.Verdict.CHANGED ->
                            r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.CHANGED_WHILE_MOVED, trashedAt = nowMs, expiresSec = row.expiresSec).let {
                                settled += it
                                changedInTrash += it
                            }
                        AfterMove.Verdict.UNKNOWN -> unread++
                    }
                    // Long after: a dialog answered late only within a day and with no other Trash request of this app since (decided
                    // before the read); then ours when its bytes there are the checked ones, with a look after to come. Not ours but
                    // within that day: read only to tell one that changed, said and never put back. Unreadable now: left as it is.
                    row.trashed && r.askedOnce && FreeUpRules.mayBeOurTrash(r, row) -> {
                        val claim = FreeUpRules.mayBeLateAllow(r, row, otherTrashAt)
                        when (AfterMove.inTrash(local, r, row)) {
                            AfterMove.InTrash.CHECKED_BYTES -> settled += if (claim) {
                                r.copy(state = FreeUpState.IN_TRASH, why = null, trashedAt = nowMs, expiresSec = row.expiresSec, lookedAfter = false).also { landedEarlier++ }
                            } else {
                                r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.ALREADY_IN_TRASH).also { left++ }
                            }
                            AfterMove.InTrash.SAME_ROW -> settled += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.ALREADY_IN_TRASH).also { left++ }
                            AfterMove.InTrash.CHANGED ->
                                settled += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.CHANGED_THEN_TRASHED, trashedAt = nowMs, expiresSec = row.expiresSec).also { changedThenTrashed++ }
                            AfterMove.InTrash.UNKNOWN -> unread++
                        }
                    }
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
            send(sending, Before(settled, rows, inUse, changed, left, unread, partners, landedEarlier, changedInTrash, changedThenTrashed))
        }
}

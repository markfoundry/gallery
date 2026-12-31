package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.Fingerprint
import com.markfoundry.sealedbucket.backup.TargetUnavailable
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** [done] of [total] items looked at, [bytesDone] of [bytesTotal]. */
data class CheckProgress(val done: Int, val total: Int, val bytesDone: Long, val bytesTotal: Long)

/**
 * What a check is told while it runs. [stop]: the user or the system stopped it. [hold]: a reason to end at the next item (a backup
 * started, a Vault import opened, the destination changed), or null. [between]: the pacer, asked after each item; false pauses the
 * check (it goes on in the next run). [progress] after each item. [longReads]: a long read (an item over the checker's `longOver`) may
 * start now; false leaves it for a later run (the check is not in the foreground, or it was restarted too often).
 */
class CheckControl(
    val stop: () -> Boolean = { false },
    val hold: () -> CheckEnd? = { null },
    val between: () -> Boolean = { true },
    val progress: (CheckProgress) -> Unit = {},
    val longReads: () -> Boolean = { true },
)

/**
 * How a check ended: [verified] and [noMatch] are the items it settled this time, of [total] it had to look at. [busy]: another job ran.
 * [waitingLong]: items left for a long read that could not start ([CheckControl.longReads]), not looked at. [quick]: of [verified],
 * those the Quick check took without reading them back. [quickDropped]: a copy the Quick check read back was wrong or could not be
 * read, so it stopped: every Quick-checked item was checked again by a full read-back, and so was the rest.
 */
data class CheckResult(
    val end: CheckEnd,
    val verified: Int = 0,
    val noMatch: Int = 0,
    val looked: Int = 0,
    val total: Int = 0,
    val busy: Boolean = false,
    val waitingLong: Int = 0,
    val quick: Int = 0,
    val quickDropped: Boolean = false,
)

/**
 * The Quick check of a run (docs/FREE_UP_SPACE.md section 16), given only when the kept choices ask for it and the destination's
 * reader can ask the cloud about an object without reading it ([looks]). An item passes it only when all of these hold; else its
 * copy is read back as a full check does, and nothing passes by default:
 *  (a) its ledger row keeps the SHA-256 of the bytes its upload sealed and the cloud's tag of the stored object ([FreeUpRules.uploadProof]);
 *  (b) the cloud reports that object now, with the size those bytes make and the same tag ([HashedLook.lookHashed]: a request with no body);
 *  (c) the phone's file, read whole now, has that SHA-256 and length;
 *  (d) the cloud's list of lost objects does not name it (the same look).
 * Items that pass wait together, [window] at most; then one of them, picked by [pick] (an index below the count it is given, at
 * random: not the first files only), is read back as a full check does. Only when that read-back matches are the others filed as
 * checked ([ReadLevel.QUICK]). When the copy does not match or cannot be read, the Quick check stops for good: [dropped] is told
 * (the kept choices go back to the full read-back, with the refused copy's key, [FreeUpStore.refusedKey], or null when no read
 * was made), every Quick-checked record is taken back, and those items and the rest are read back. A read-back that failed on
 * the phone's side (the photo changed or could not be read) says nothing of the copy: another of the waiting items is read back.
 */
class QuickCheck(
    val looks: HashedLook,
    val window: Int = FreeUpLimits.QUICK_WINDOW,
    val pick: (Int) -> Int = RANDOM,
    val dropped: (refused: String?) -> Unit = {},
) {
    companion object {
        /** Any of them, each as likely: which copy is read back cannot be told beforehand. */
        val RANDOM: (Int) -> Int = { kotlin.random.Random.nextInt(it) }
    }
}

/**
 * The check (design 1.4): each candidate's original bytes read whole and bracketed ([BracketedRead]), then its copy listed afresh
 * and read back ([CopyReader.read]: whole, or a bucket's large item spot-checked by its first and last parts, which are compared
 * with this file's bytes there), then the photo's row looked at once more. Only equal hashes and lengths, with the photo unchanged
 * in between, make it [FreeUpState.VERIFIED] with how far its copy was read ([FreeUpRecord.readLevel]), bound to the destination
 * and the time. A read that does not say how far it went, or a spot check with no parts, is not a check. Anything else is
 * [FreeUpState.NO_MATCH] with its reason, and the photo stays. [FreeUpState.CHECKING] is written before each item, so a kill leaves
 * it for recovery to make a candidate again.
 *
 * A drive that goes away, location access taken back, a hold or a stop end the check; the item it was on goes back to being a
 * candidate. A write to the store that fails ends it as [CheckEnd.NO_ROOM].
 *
 * A bucket's copy over 32 MiB may be spot-checked ([ReadLevel.SPOT]): its first and last parts are then compared with this file's
 * bytes at the same offsets too, and the record says so. [inFull] ("Check videos in full"): such a record is not a valid check
 * ([FreeUpRules.isValid]), so it is read again, whole. [longOver]: items over this many bytes are a long read (a whole read of a big
 * video from a bucket): they are checked after the others, and only while [CheckControl.longReads] says so.
 *
 * [quick]: the Quick check, when the choices ask for it ([QuickCheck]); null reads every copy back. An item waiting for its
 * window's read-back stays [FreeUpState.CHECKING]: a kill, a stop or a lost network files none of them.
 */
class FreeUpChecker(
    private val store: FreeUpStore,
    private val local: LocalPort,
    private val copies: CopyReader,
    private val running: FreeUpRunning,
    private val now: () -> Long = System::currentTimeMillis,
    private val inFull: Boolean,
    private val longOver: Long = Long.MAX_VALUE,
    private val quick: QuickCheck? = null,
) {
    /** The states a check never writes over: the item is in a step of its own. */
    private val busy = setOf(FreeUpState.MOVING, FreeUpState.IN_TRASH, FreeUpState.EMPTYING, FreeUpState.FREED, FreeUpState.RESTORED)

    private class End(val end: CheckEnd) : Exception(null, null, false, false)

    /** One item's file as read on the phone now: its row before and after the read, and the hash and length of its bytes. */
    private class Local(val c: FreeUpCandidate, val checking: FreeUpRecord, val seen: FreeUpRecord, val row: LocalRow, val print: Fingerprint, val refused: Boolean = false)

    /** An item settled by the phone's side alone ([record] null: it left the library). */
    private class Settled(val record: FreeUpRecord?)

    fun check(candidates: List<FreeUpCandidate>, control: CheckControl): CheckResult {
        if (!running.tryEnter()) return CheckResult(CheckEnd.STOPPED, busy = true)
        try {
            return run(candidates, control)
        } finally {
            running.exit()
        }
    }

    private fun run(candidates: List<FreeUpCandidate>, control: CheckControl): CheckResult {
        if (!local.canReadOriginals) return CheckResult(CheckEnd.LOCATION_ACCESS_LOST)
        try {
            copies.prepare()
        } catch (e: TargetUnavailable) {
            return CheckResult(CheckEnd.DESTINATION_GONE)
        }
        val dest = copies.destination
        val todo = candidates.filter { c ->
            val r = store.get(dest.target, c.item.id)
            when {
                c.record.destPath.isBlank() -> false
                r == null -> true
                r.state in busy -> false
                // Its Quick check was taken back while a Trash request was out: the record waits for recovery to settle that request
                // (a late Allow, or its time running out), and is not written over by a new check meanwhile. The rules do not offer it either.
                FreeUpRules.waitsForRecovery(r) -> false
                // Checked already (as far as these choices ask, by a method they take), and the photo is as it was then: nothing to read again.
                FreeUpRules.isValid(r, dest, now(), inFull, quick = quick != null) && r.sizeBytes == c.item.sizeBytes && r.modifiedMs == c.item.modifiedSec * 1000 -> false
                else -> true
            }
        }.sortedBy { it.item.sizeBytes > longOver } // the long reads last: a stop in one costs no other item
        return Run(dest, todo, control).go()
    }

    /** One run over [todo]: its counts, and the Quick check's items that wait for their window's read-back. */
    private inner class Run(private val dest: FreeUpDestination, private val todo: List<FreeUpCandidate>, private val control: CheckControl) {
        private val bytesTotal = todo.sumOf { it.item.sizeBytes }
        private var bytesDone = 0L
        private var verified = 0
        private var noMatch = 0
        private var looked = 0
        private var waitingLong = 0
        private var quickVerified = 0
        private var quickDropped = false
        private var quickNow = quick != null && dest.isBucket

        /** The copies a read-back refused whose own record may not have been filed (a kill, a full phone), as the choices keep them. */
        private val keptRefused: MutableSet<String> = if (dest.isBucket) store.refusedCopies().toMutableSet() else HashSet()
        private val stopNow = { control.stop() || control.hold() != null }

        /** Passed (a) and (c), waiting for the cloud's look and the window's read-back; each is [FreeUpState.CHECKING] in the store. */
        private val pending = ArrayList<Pair<Local, UploadProof>>()

        /** Filed as Quick-checked by this run: read back in full should the Quick check stop. */
        private val quickDone = ArrayList<FreeUpCandidate>()
        private val queue = ArrayDeque(todo)

        private fun result(end: CheckEnd) = CheckResult(end, verified, noMatch, looked, todo.size, waitingLong = waitingLong, quick = quickVerified, quickDropped = quickDropped)

        fun go(): CheckResult {
            control.progress(CheckProgress(0, todo.size, 0, bytesTotal))
            var current: FreeUpRecord? = null
            try {
                while (true) {
                    val c = queue.removeFirstOrNull()
                    if (c == null) {
                        // The last items of a Quick check: their read-back, which may put Quick-checked items back in the queue.
                        if (pending.isEmpty()) break
                        closeWindow()
                        continue
                    }
                    control.hold()?.let { throw End(it) }
                    if (control.stop()) throw End(CheckEnd.STOPPED)
                    // A long read that cannot run now is left as it is, for a run that can (its record untouched). The Quick check
                    // may still take such an item without a long read; only its read-back waits ([readBack]).
                    if (!quickNow && c.item.sizeBytes > longOver && !control.longReads()) {
                        waitingLong++
                        continue
                    }
                    val checking = recordOf(c, dest)
                    // A copy a read-back found wrong or could not vouch for is never taken on the cloud's word: its record stays as
                    // it is (not written over by this step, so a kill here keeps it) until a full read-back settles it.
                    val refused = dest.isBucket && FreeUpRules.copyRefused(store.get(dest.target, c.item.id), FreeUpStore.refusedKey(dest.target, c.record.destPath), keptRefused)
                    if (!refused) {
                        put(checking)
                        current = checking
                    }
                    val paced = when (val l = localOf(c, checking, dest, refused)) {
                        // The phone's side alone settled it: a refused copy's record is not written over by that (it left the library: gone).
                        is Settled -> settle(checking, if (refused && l.record != null) store.get(dest.target, c.item.id) else l.record, c.item.sizeBytes)
                        is Local -> {
                            val proof = if (quickNow && !refused) proofOf(l) else null
                            if (proof == null) {
                                readBack(l)
                            } else {
                                pending += l to proof
                                current = null
                                if (pending.size < quick!!.window) continue
                                closeWindow()
                                true
                            }
                        }
                        else -> error("unreachable")
                    }
                    current = null
                    if (paced && !queueDone() && !control.between()) {
                        // Paused: the items that wait get their read-back first, so none is left half checked.
                        closeWindow()
                        throw End(control.hold() ?: if (control.stop()) CheckEnd.STOPPED else CheckEnd.PAUSED)
                    }
                }
            } catch (e: End) {
                // The items it was on go back to being candidates: nothing is known about them.
                runCatching { store.remove(pending.map { it.first.checking.storeKey } + listOfNotNull(current?.storeKey)) }
                pending.clear()
                val end = if (e.end == CheckEnd.STOPPED) control.hold() ?: CheckEnd.STOPPED else e.end
                return result(end)
            }
            return result(CheckEnd.DONE)
        }

        private fun queueDone() = queue.isEmpty() && pending.isEmpty()

        private fun put(record: FreeUpRecord) = try {
            store.put(record)
        } catch (e: FreeUpStoreFull) {
            throw End(CheckEnd.NO_ROOM)
        }

        /** Files [settled] for the item of [checking] (null: it left the library) and counts it. True: an item was settled. */
        private fun settle(checking: FreeUpRecord, settled: FreeUpRecord?, bytes: Long): Boolean {
            try {
                if (settled == null) store.remove(listOf(checking.storeKey)) else store.put(settled)
            } catch (e: FreeUpStoreFull) {
                throw End(CheckEnd.NO_ROOM)
            }
            when (settled?.state) {
                FreeUpState.VERIFIED -> verified++
                FreeUpState.NO_MATCH -> noMatch++
                else -> Unit
            }
            looked++
            bytesDone += bytes
            control.progress(CheckProgress(looked, todo.size, bytesDone, bytesTotal))
            return true
        }

        /** (a) and (c): the ledger row's upload record, when the file read now has that hash and length. */
        private fun proofOf(l: Local): UploadProof? =
            FreeUpRules.uploadProof(l.c.record)?.takeIf { it.sha256 == l.print.sha256 && l.c.record.sizeBytes == l.print.size && FreeUpRules.quickTakes(l.print.size, inFull) }

        /** The copy read back as a full check does, and the item settled; a long read that cannot run now is left for a run that can. */
        private fun readBack(l: Local): Boolean {
            if (l.c.item.sizeBytes > longOver && !control.longReads()) {
                leave(l)
                return false
            }
            val back = full(l, dest, stopNow)
            // A refused copy stays refused until a read-back matches: a reason of the phone's side (the photo changed meanwhile) does not clear it.
            val kept = if (l.refused && back.state == FreeUpState.NO_MATCH && !FreeUpRules.copyRefused(back)) store.get(dest.target, l.c.item.id) ?: back else back
            return settle(l.checking, kept, l.c.item.sizeBytes).also {
                // Read back and the same: the copy is no longer among those kept as refused (its record says so from here).
                val key = FreeUpStore.refusedKey(dest.target, l.c.record.destPath)
                if (back.state == FreeUpState.VERIFIED && keptRefused.remove(key)) store.unrefuse(key)
            }
        }

        private fun leave(l: Local) {
            try {
                if (!l.refused) store.remove(listOf(l.checking.storeKey))
            } catch (e: FreeUpStoreFull) {
                throw End(CheckEnd.NO_ROOM)
            }
            waitingLong++
        }

        /**
         * The items that wait: (b) and (d) asked of the cloud in one look, then one of those that passed read back. It matched: the
         * others are filed Quick-checked. It did not, or could not be read: the Quick check stops ([drop]) and each is read back.
         * An item the look did not vouch for, or whose row changed meanwhile, is read back at once.
         */
        private fun closeWindow() {
            if (pending.isEmpty()) return
            val window = pending.toList()
            val looks = try {
                quick!!.looks.lookQuick(
                    window.associate { (l, _) -> l.c.record.destPath to l.print },
                    window.associate { (l, proof) -> l.c.record.destPath to proof.tag },
                )
            } catch (e: TargetUnavailable) {
                throw End(CheckEnd.DESTINATION_GONE)
            }
            val passed = ArrayList<Local>()
            for ((l, _) in window) {
                if (looks[l.c.record.destPath] == CopyLook.THERE && rowStill(l)) passed += l
            }
            for ((l, _) in window) if (l !in passed) settleWaiting(l) { readBack(l) }
            if (passed.isEmpty()) return
            // The read-back of one of them: one that can be read now when there is one (a long read may not start in the background).
            var canary = passed[0]
            var back: FreeUpRecord? = null
            while (true) {
                val readable = passed.filter { it.c.item.sizeBytes <= longOver || control.longReads() }
                canary = readable.ifEmpty { passed }.let { it[quick!!.pick(it.size).coerceIn(0, it.size - 1)] }
                back = if (readable.isEmpty()) null else full(canary, dest, stopNow)
                if (back == null || back.state == FreeUpState.VERIFIED || FreeUpRules.copyRefused(back)) break
                // The phone's side failed (the photo changed or could not be read while its copy was): that says nothing of the copy,
                // so it is this item's answer alone and another of those that wait is read back.
                val own = back
                settleWaiting(canary) { settle(canary.checking, own, canary.c.item.sizeBytes) }
                passed.remove(canary)
                if (passed.isEmpty()) return
            }
            if (back?.state == FreeUpState.VERIFIED) {
                settleWaiting(canary) { settle(canary.checking, back, canary.c.item.sizeBytes) }
                for (l in passed) {
                    if (l === canary) continue
                    val proof = window.first { it.first === l }.second
                    val record = l.seen.copy(state = FreeUpState.VERIFIED, why = null, sha256 = l.print.sha256, verifiedAt = now(), copyTag = proof.tag, readLevel = ReadLevel.QUICK)
                    settleWaiting(l) { settle(l.checking, record, l.c.item.sizeBytes) }
                    quickVerified++
                    quickDone += l.c
                }
            } else {
                drop(canary, back)
                for (l in passed) if (l !== canary) settleWaiting(l) { readBack(l) }
            }
        }

        /** [l] leaves the waiting items as [block] settles it; should [block] end the check, it is still among those to make candidates again. */
        private fun settleWaiting(l: Local, block: () -> Unit) {
            block()
            pending.removeAll { it.first === l }
        }

        private fun rowStill(l: Local): Boolean = try {
            local.row(l.checking.ref) == l.row
        } catch (e: IOException) {
            false
        }

        /**
         * The Quick check stops for this run and for the choices: the copy of [canary] read back was not the phone's file, or could
         * not be read ([back] null: no read could start), so the cloud's word is not taken for any item. In an order that fails
         * safe when a write fails part way (a full phone): first the kept choices go back to the full read-back
         * ([QuickCheck.dropped]: choices that cannot be kept are unreadable, and then nothing moves); then the read-back's own
         * answer is filed; then every Quick-checked record of this destination that is not in Trash yet is taken back
         * ([FreeUpRecord.revoked], never a check again: one whose Trash request went out too, which keeps its level and its
         * request times so that a late Allow is settled and said as what it was), so none of them moves again without a new
         * check. Those this run filed are read back by it. The copy the read-back refused is kept with the choices, in the same
         * write, so a kill before its own record is filed does not let it pass a later Quick check.
         */
        private fun drop(canary: Local, back: FreeUpRecord?) {
            quickNow = false
            quickDropped = true
            val refused = if (back != null && FreeUpRules.copyRefused(back)) FreeUpStore.refusedKey(dest.target, canary.c.record.destPath) else null
            if (refused != null) keptRefused += refused
            quick!!.dropped(refused)
            settleWaiting(canary) { if (back == null) leave(canary) else settle(canary.checking, back, canary.c.item.sizeBytes) }
            put(store.of(dest.target).filter { it.readLevel == ReadLevel.QUICK && it.state in unsettled }.map { it.copy(revoked = true) })
            for (c in quickDone) {
                verified--
                looked--
                bytesDone -= c.item.sizeBytes
            }
            quickVerified = 0
            queue.addAll(quickDone)
            quickDone.clear()
        }

        private fun put(records: List<FreeUpRecord>) = try {
            store.put(records)
        } catch (e: FreeUpStoreFull) {
            throw End(CheckEnd.NO_ROOM)
        }
    }

    /** A Quick-checked record in these states can still go to Trash on its stamp: a stop of the Quick check takes the stamp away. */
    private val unsettled = setOf(FreeUpState.VERIFIED, FreeUpState.MOVING)

    private fun recordOf(c: FreeUpCandidate, dest: FreeUpDestination) = FreeUpRecord(
        target = dest.target, stamp = dest.stamp, mediaId = c.item.id, key = c.source.key, name = c.item.name, folder = c.item.relativePath,
        mime = c.item.mime, video = c.item.isVideo, untyped = c.item.untyped, sizeBytes = c.item.sizeBytes,
        modifiedMs = c.item.modifiedSec * 1000, generation = 0, sha256 = "", destPath = c.record.destPath, favorite = c.item.favorite,
        takenMs = c.item.takenMs, group = c.group, state = FreeUpState.CHECKING, groupSize = c.groupSize, destName = dest.name,
    )

    private fun noMatch(r: FreeUpRecord, why: FreeUpWhy) = r.copy(state = FreeUpState.NO_MATCH, why = why, sha256 = "", verifiedAt = 0, copyTag = "")

    /** The phone's side of one item: its file read whole and bracketed, and the rules that need no copy. [Settled] when they decide; throws [End] to end the check. */
    private fun localOf(c: FreeUpCandidate, checking: FreeUpRecord, dest: FreeUpDestination, refused: Boolean = false): Any {
        val read = try {
            BracketedRead.read(local, checking.ref, trashed = false)
        } catch (e: LocationAccessLost) {
            throw End(CheckEnd.LOCATION_ACCESS_LOST)
        }
        val (row, print) = when (read) {
            is LocalRead.Read -> read.row to read.print
            LocalRead.Gone -> return Settled(null)
            LocalRead.Changing -> return Settled(noMatch(checking, FreeUpWhy.PHOTO_CHANGED))
            LocalRead.NotRead -> return Settled(noMatch(checking, FreeUpWhy.PHOTO_NOT_READ))
        }
        val seen = checking.copy(sizeBytes = row.sizeBytes, modifiedMs = row.modifiedSec * 1000, generation = row.generation, volume = row.volume)
        // A bucket has no volume on this phone: the volume rules are a drive's.
        if (!dest.isBucket && FreeUpRules.sameVolume(row.volume, dest.volumeId)) return Settled(noMatch(seen, FreeUpWhy.SAME_VOLUME))
        // The ledger row describes the photo as it is now, or the copy is of something else.
        if (row.sizeBytes != c.record.sizeBytes || row.modifiedSec * 1000 != c.record.modifiedMs) return Settled(noMatch(seen, FreeUpWhy.NOT_BACKED_UP_AS_NOW))
        return Local(c, checking, seen, row, print, refused)
    }

    /** The full read-back of one item whose file was read ([l]): its settled record; throws [End] to end the check. */
    private fun full(l: Local, dest: FreeUpDestination, stop: () -> Boolean): FreeUpRecord {
        val c = l.c
        val checking = l.checking
        val seen = l.seen
        val row = l.row
        val print = l.print
        val copy = try {
            copies.read(c.record.destPath, print.size, stop)
        } catch (e: TargetUnavailable) {
            throw End(CheckEnd.DESTINATION_GONE)
        }
        val back = when (copy) {
            is CopyRead.Read -> copy
            CopyRead.Missing -> return noMatch(seen, FreeUpWhy.COPY_MISSING)
            is CopyRead.OtherSize -> return noMatch(seen, FreeUpWhy.COPY_DIFFERENT)
            CopyRead.NotChecked -> return noMatch(seen, FreeUpWhy.COPY_NOT_CHECKED)
            CopyRead.NoChecksum -> return noMatch(seen, FreeUpWhy.NO_CHECKSUM)
            CopyRead.Stopped -> throw End(CheckEnd.STOPPED)
        }
        if (back.print.size != print.size || back.print.sha256 != print.sha256) return noMatch(seen, FreeUpWhy.COPY_DIFFERENT)
        // How far the copy was read must be known, and a spot check must have parts to compare: else nothing was checked. A reader
        // never gives the Quick check's level: that is this checker's alone to file.
        if (back.level == ReadLevel.NONE || back.level == ReadLevel.QUICK || (back.level == ReadLevel.SPOT && back.parts.isEmpty())) return noMatch(seen, FreeUpWhy.COPY_NOT_CHECKED)
        // A spot check's first and last parts against this file's bytes at the same offsets (the checksum alone is the backup's word).
        if (back.parts.isNotEmpty()) {
            when (sameParts(checking.ref, back.parts)) {
                true -> Unit
                false -> return noMatch(seen, FreeUpWhy.COPY_DIFFERENT)
                null -> return noMatch(seen, FreeUpWhy.PHOTO_NOT_READ)
            }
        }
        // The two reads belong together only if the photo did not change while the copy was read.
        val after = try {
            local.row(checking.ref)
        } catch (e: IOException) {
            return noMatch(seen, FreeUpWhy.PHOTO_NOT_READ)
        }
        if (after != row) return noMatch(seen, FreeUpWhy.PHOTO_CHANGED)
        val folder = c.record.destPath.substringBeforeLast('/', "")
        val copyPath = if (folder.isEmpty()) back.name else "$folder/${back.name}"
        return seen.copy(state = FreeUpState.VERIFIED, why = null, sha256 = print.sha256, destPath = copyPath, verifiedAt = now(), copyTag = back.tag, readLevel = back.level)
    }

    /**
     * The phone's file read at each of [parts]' offsets: true when every part's bytes hash to what the read-back gave, false when one does
     * not, null when the file could not be read (a change meanwhile is the row's look after this, as for the whole read).
     */
    private fun sameParts(ref: LocalRef, parts: List<CopyPart>): Boolean? = try {
        local.openOriginal(ref, trashed = false).use { input ->
            var at = 0L
            var same = true
            for (p in parts.sortedBy { it.offset }) {
                val bytes = ByteArray(p.length)
                if (!skipFully(input, p.offset - at) || !readFully(input, bytes)) return@use null
                at = p.offset + p.length
                val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
                if (hash != p.sha256) same = false
            }
            same
        }
    } catch (e: LocationAccessLost) {
        throw End(CheckEnd.LOCATION_ACCESS_LOST)
    } catch (e: IOException) {
        null
    } catch (e: RuntimeException) {
        // A SecurityException, or a provider that fails oddly: not read.
        null
    }

    private fun skipFully(input: InputStream, count: Long): Boolean {
        var left = count
        while (left > 0) {
            val n = input.skip(left)
            if (n > 0) left -= n else if (input.read() < 0) return false else left--
        }
        return true
    }

    private fun readFully(input: InputStream, into: ByteArray): Boolean {
        var got = 0
        while (got < into.size) {
            val n = input.read(into, got, into.size - got)
            if (n < 0) return false
            got += n
        }
        return true
    }
}

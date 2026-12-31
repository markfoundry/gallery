package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.Fingerprint
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The Quick check (docs/FREE_UP_SPACE.md section 16) against a fake bucket session: an item passes it only with an upload record on
 * its ledger row (a), the cloud reporting that object now (b), the phone's file hashing to the record now (c) and the object not
 * on the lost list (d); every other item is read back as a full check does. One item of each window is read back, and a read-back
 * that fails stops the Quick check. A Quick-checked record moves only where the choices ask for the Quick check.
 */
class QuickCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    private val clock = FakeClock()
    private val lib = FakeLibrary(clock)
    private val session = FakeBucketSession()
    private val dest = FakeBucketSession.DEST
    /** The object ids being deleted from the cloud, as the reader is told at each read and look (null: not known now). */
    private var leaving: Set<String>? = emptySet()
    private val reader = BucketCopyReader(dest, session) { leaving }
    private val store by lazy { storeIn(tmp.root) }
    private val requests = FakeRequests(lib)
    private var dropped = 0

    private fun path(id: Long) = FakeBucketSession.pathOf(id)

    private fun sha(bytes: ByteArray) = Fingerprint.of(bytes.inputStream()).sha256

    /** A tag of a checksum's form, one per object: what a cloud answers for one write. */
    private fun tag(id: Long) = "%032x".format(id)

    /** Photo [id] on the phone, its copy in the bucket under the tag `tag<id>`, and its ledger row: with the upload's record when [proof]. */
    private fun photo(id: Long, proof: Boolean = true, size: Int = 64): FreeUpCandidate {
        val bytes = FakeLibrary.bytesOf(id, size)
        val item = lib.add(id, bytes)
        session.copies[path(id)] = bytes.copyOf()
        session.etags[path(id)] = tag(id)
        val c = candidate(item, destPath = path(id))
        return if (proof) c.copy(record = c.record.copy(sha256 = sha(bytes), copyTag = tag(id))) else c
    }

    private fun checker(pick: (Int) -> Int = { 0 }, window: Int = FreeUpLimits.QUICK_WINDOW, longOver: Long = Long.MAX_VALUE, quick: Boolean = true, inFull: Boolean = false) = FreeUpChecker(
        store, lib, reader, FreeUpRunning(), clock::now, inFull = inFull, longOver = longOver,
        quick = if (quick) QuickCheck(reader, window, pick) { dropped++ } else null,
    )

    private fun record(id: Long) = store.get(dest.target, id)

    private fun level(id: Long) = record(id)?.readLevel

    // --------------------------------------------------------------------------------------------- the four conditions

    @Test
    fun anItemWithAnUploadRecordTheCloudStillReportsPassesWithoutItsCopyBeingReadAndOneOfThemIsReadBack() {
        val all = (1L..5L).map { photo(it) }
        val r = checker(pick = { 2 }).check(all, CheckControl())
        assertEquals(CheckEnd.DONE, r.end)
        assertEquals(5, r.verified)
        assertEquals(4, r.quick)
        assertFalse(r.quickDropped)
        // Only the one picked was read back; the cloud was asked about all five in one look, with the hash and the tag of each upload.
        assertEquals(listOf(path(3)), session.verifies)
        assertEquals(listOf(all.associate { it.record.destPath to Fingerprint(64, it.record.sha256!!) }), session.looks)
        assertEquals(listOf((1L..5L).associate { path(it) to tag(it) }), session.lookTags)
        assertEquals(ReadLevel.WHOLE, level(3))
        for (id in listOf(1L, 2L, 4L, 5L)) {
            val rec = record(id)!!
            assertEquals(FreeUpState.VERIFIED, rec.state)
            assertEquals(ReadLevel.QUICK, rec.readLevel)
            assertEquals(tag(id), rec.copyTag)
            assertEquals(sha(lib.bytes(id)), rec.sha256)
            assertEquals(clock.t, rec.verifiedAt)
        }
        assertEquals(0, dropped)
    }

    @Test
    fun conditionA_aRowWithNoUploadRecordOrHalfOfOneIsReadBackInFullNeverPassed() {
        val none = photo(1, proof = false)
        val noTag = photo(2).let { it.copy(record = it.record.copy(copyTag = null)) }
        val noSha = photo(3).let { it.copy(record = it.record.copy(sha256 = null)) }
        val blankTag = photo(4).let { it.copy(record = it.record.copy(copyTag = " ")) }
        val notAHash = photo(5).let { it.copy(record = it.record.copy(sha256 = it.record.sha256!!.uppercase())) }
        val short = photo(6).let { it.copy(record = it.record.copy(sha256 = it.record.sha256!!.take(40))) }
        val r = checker().check(listOf(none, noTag, noSha, blankTag, notAHash, short), CheckControl())
        assertEquals(CheckEnd.DONE, r.end)
        assertEquals(0, r.quick)
        // Each copy was read back, and the cloud was never asked to vouch for one.
        assertEquals((1L..6L).map(::path), session.verifies)
        assertTrue(session.looks.isEmpty())
        for (id in 1L..6L) assertEquals(ReadLevel.WHOLE, level(id))
    }

    @Test
    fun conditionB_aCopyTheCloudReportsUnderAnotherTagOrNotAtAllOrCannotBeAskedAboutIsNeverPassed() {
        val all = (1L..5L).map { photo(it) }
        // 1: written again since its upload (another tag). 2: gone. 3: the request failed. 4: a cloud that gives no tag. 5: as recorded.
        session.etags[path(1)] = tag(901)
        session.copies.remove(path(2))
        session.lookAnswers[path(3)] = CopyLook.NOT_CHECKED
        session.etags.remove(path(4))
        val r = checker().check(all, CheckControl())
        assertEquals(CheckEnd.DONE, r.end)
        // None of the four is Quick-checked: each was read back, and that decided. The fifth passed and, alone, was the one read back.
        assertEquals(0, r.quick)
        assertEquals(setOf(path(1), path(2), path(3), path(4), path(5)), session.verifies.toSet())
        assertEquals(ReadLevel.WHOLE, level(1))
        assertEquals(FreeUpWhy.COPY_MISSING, record(2)!!.why)
        assertEquals(ReadLevel.WHOLE, level(3))
        assertEquals(ReadLevel.WHOLE, level(4))
        assertTrue(store.of(dest.target).none { it.readLevel == ReadLevel.QUICK })
    }

    @Test
    fun conditionC_aFileThatIsNotTheBytesItsUploadRecordedIsNeverPassed() {
        val same = photo(1)
        // The row records the hash of other bytes than the file holds now (same size, same time): the upload sealed something else.
        val other = photo(2).let { it.copy(record = it.record.copy(sha256 = sha(FakeLibrary.bytesOf(99, 64)))) }
        val r = checker().check(listOf(same, other), CheckControl())
        assertEquals(CheckEnd.DONE, r.end)
        assertEquals(0, r.quick)
        // The cloud was asked about the first only; the second was read back.
        assertEquals(listOf(setOf(path(1))), session.looks.map { it.keys })
        assertTrue(path(2) in session.verifies)
        assertEquals(ReadLevel.WHOLE, level(2))
    }

    @Test
    fun conditionC_aFileThatChangesBetweenItsHashAndTheCloudsAnswerIsNeverPassed() {
        val all = (1L..3L).map { photo(it) }
        session.onLook = { lib.edit(2) }
        val r = checker().check(all, CheckControl())
        assertEquals(CheckEnd.DONE, r.end)
        assertEquals(FreeUpState.NO_MATCH, record(2)!!.state)
        assertTrue(record(2)!!.why in setOf(FreeUpWhy.PHOTO_CHANGED, FreeUpWhy.COPY_DIFFERENT))
        assertEquals(1, r.quick)
    }

    @Test
    fun conditionD_anObjectOnTheLostListNeverPassesThoughItsTagAndSizeAreAsRecorded() {
        val all = (1L..3L).map { photo(it) }
        session.lost += path(2)
        val r = checker().check(all, CheckControl())
        assertEquals(CheckEnd.DONE, r.end)
        assertEquals(FreeUpState.NO_MATCH, record(2)!!.state)
        assertEquals(FreeUpWhy.COPY_MISSING, record(2)!!.why)
        assertEquals(setOf(1L, 3L), store.of(dest.target).filter { it.state == FreeUpState.VERIFIED }.map { it.mediaId }.toSet())
    }

    @Test
    fun aFullCheckNeverAsksTheCloudToVouchAndFilesNoQuickRecord() {
        val all = (1L..3L).map { photo(it) }
        val r = checker(quick = false).check(all, CheckControl())
        assertEquals(3, r.verified)
        assertEquals(0, r.quick)
        assertTrue(session.looks.isEmpty())
        assertEquals((1L..3L).map(::path), session.verifies)
        assertTrue(store.of(dest.target).all { it.readLevel == ReadLevel.WHOLE })
    }

    @Test
    fun aDriveIsNeverQuickCheckedWhateverTheChoicesSay() {
        val copies = FakeCopies()
        val item = lib.add(1)
        copies.files["2025/11/${item.name}"] = lib.bytes(1).copyOf()
        val c = candidate(item).let { it.copy(record = it.record.copy(sha256 = sha(lib.bytes(1)), copyTag = tag(1))) }
        val r = FreeUpChecker(store, lib, copies, FreeUpRunning(), clock::now, inFull = false, quick = QuickCheck(reader)).check(listOf(c), CheckControl())
        assertEquals(1, r.verified)
        assertEquals(0, r.quick)
        assertTrue(session.looks.isEmpty())
        assertEquals(ReadLevel.WHOLE, store.get(copies.destination.target, 1)!!.readLevel)
    }

    // ------------------------------------------------------------------------------------------------- the read-back

    @Test
    fun oneOfEveryWindowIsReadBackAndNotOnlyTheFirstFiles() {
        val all = (1L..45L).map { photo(it) }
        val r = checker(pick = { it - 1 }, window = 20).check(all, CheckControl())
        assertEquals(CheckEnd.DONE, r.end)
        assertEquals(45, r.verified)
        assertEquals(42, r.quick)
        // Three windows (20, 20 and the last 5), one read-back each: here the last of each.
        assertEquals(listOf(path(20), path(40), path(45)), session.verifies)
        assertEquals(listOf(20, 20, 5), session.looks.map { it.size })
    }

    @Test
    fun withNoPickGivenTheOneReadBackIsAnyOfItsWindowNotAFixedPlace() {
        // 30 windows of 20 with the checker's own pick: one read-back in each, and not at the same place every time (a pick that
        // always took the first, or any fixed place, would give one place 30 times; a random one does that once in 20 to the 29th).
        val all = (1L..600L).map { photo(it) }
        val r = FreeUpChecker(store, lib, reader, FreeUpRunning(), clock::now, inFull = false, quick = QuickCheck(reader)).check(all, CheckControl())
        assertEquals(570, r.quick)
        assertEquals(30, session.verifies.size)
        val ids = session.verifies.map { p -> (1L..600L).first { path(it) == p } }
        val places = ids.mapIndexed { window, id -> (id - 1 - window * 20L).toInt() }
        assertTrue(places.toString(), places.all { it in 0..19 })
        assertTrue(places.toString(), places.toSet().size >= 5)
        // The pick itself: every index below the count, and more than one of them.
        val picks = (1..400).map { QuickCheck.RANDOM(20) }
        assertTrue(picks.all { it in 0..19 })
        assertEquals(20, picks.toSet().size)
        assertEquals(0, QuickCheck.RANDOM(1))
        assertEquals(FreeUpLimits.BATCH_SIZE / 10, FreeUpLimits.QUICK_WINDOW)
    }

    // ------------------------------------------------------------- what the cloud's word is not taken for (the strict look)

    @Test
    fun anArchivedObjectIsNeverPassedThoughItsLengthAndTagAreAsRecorded() {
        val all = (1L..3L).map { photo(it) }
        session.archived += path(2)
        val r = checker(pick = { 0 }).check(all, CheckControl())
        assertEquals(CheckEnd.DONE, r.end)
        // The Quick check asked with its own, stricter look; photo 2 was not taken on it and was read back.
        assertEquals(listOf((1L..3L).map(::path).toSet()), session.strictLooks)
        assertTrue(path(2) in session.verifies)
        assertEquals(ReadLevel.WHOLE, level(2))
        assertEquals(ReadLevel.QUICK, level(3))
    }

    @Test
    fun theMoveLooksAtAQuickCheckedCopyTheStrictWayAndAtAReadBackOneAsBefore() {
        val all = (1L..3L).map { photo(it) }
        checker(pick = { 0 }).check(all, CheckControl())
        session.strictLooks.clear()
        session.looks.clear()
        // Photo 3's object went to an archive between its check and the move.
        session.archived += path(3)
        val r = move(mover(proofsOf(all)))
        assertEquals(listOf(listOf(1L, 2L)), requests.trashCalls)
        assertEquals(2, r.moved)
        assertTrue(lib.trashed(3) != true)
        // The copies not read back (2 and 3) were looked at strictly; the one read back (1) never was.
        assertTrue(session.strictLooks.isNotEmpty() && session.strictLooks.all { path(1) !in it })
        assertEquals(setOf(path(2), path(3)), session.strictLooks.first())
        assertTrue(session.looks.any { it.keys == setOf(path(1)) })
    }

    @Test
    fun withCheckVideosInFullAnItemOverTheSpotCheckSizeIsReadBackNotQuickChecked() {
        assertEquals(BucketCopies.readBack(inFull = false).wholeUpTo, FreeUpLimits.SPOT_OVER)
        assertTrue(FreeUpRules.quickTakes(FreeUpLimits.SPOT_OVER + 1, inFull = false))
        assertTrue(FreeUpRules.quickTakes(FreeUpLimits.SPOT_OVER, inFull = true))
        assertFalse(FreeUpRules.quickTakes(FreeUpLimits.SPOT_OVER + 1, inFull = true))
        // The checker: with the switch on, the big item is read back and the small ones are Quick-checked.
        val big = photo(1, size = (FreeUpLimits.SPOT_OVER + 1).toInt())
        val small = listOf(photo(2), photo(3))
        val r = checker(pick = { 0 }, inFull = true).check(listOf(big) + small, CheckControl())
        assertEquals(CheckEnd.DONE, r.end)
        assertEquals(ReadLevel.WHOLE, level(1))
        assertTrue(session.strictLooks.all { path(1) !in it })
        assertEquals(ReadLevel.QUICK, level(3))
        // The stamp: a Quick-checked record of an item that size is refused while the switch is on, as a spot check is.
        val quick = record(3)!!
        val t = clock.t + 1000
        assertTrue(FreeUpRules.isValid(quick, dest, t, inFull = true, quick = true))
        val large = quick.copy(sizeBytes = FreeUpLimits.SPOT_OVER + 1)
        assertTrue(FreeUpRules.isValid(large, dest, t, inFull = false, quick = true))
        assertFalse(FreeUpRules.isValid(large, dest, t, inFull = true, quick = true))
        assertFalse(FreeUpRules.movable(large, dest, t, inFull = true, proofs = mapOf(3L to UploadProof(large.sha256, large.copyTag))))
    }

    @Test
    fun aReadBackThatDoesNotMatchStopsTheQuickCheckAndEveryItemIsReadBackInFull() {
        val all = (1L..30L).map { photo(it) }
        // Checked by an earlier Quick check and still valid: not in this run's work, dropped with the rest.
        val earlier = photo(77)
        assertEquals(1, checker().check(listOf(earlier), CheckControl()).verified)
        val solo = photo(78)
        store.put(record(77)!!.copy(mediaId = 78, readLevel = ReadLevel.QUICK, copyTag = tag(78), key = solo.source.key))
        session.verifies.clear()
        session.looks.clear()
        // Photo 15's object holds other bytes of the same length behind the tag and size its upload recorded: only reading it tells.
        session.copies[path(15)] = FakeLibrary.bytesOf(99, 64)
        session.lookAnswers[path(15)] = CopyLook.THERE
        val r = checker(pick = { 4 }, window = 10).check(all, CheckControl())
        assertEquals(CheckEnd.DONE, r.end)
        assertTrue(r.quickDropped)
        assertEquals(1, dropped)
        assertEquals(0, r.quick)
        assertEquals(29, r.verified)
        assertEquals(1, r.noMatch)
        assertEquals(30, r.looked)
        assertEquals(FreeUpWhy.COPY_DIFFERENT, record(15)!!.why)
        // No Quick-checked record is left, of this run or an earlier one; every item of the run was read back.
        assertTrue(store.all().none { it.readLevel == ReadLevel.QUICK && !it.revoked })
        assertTrue(record(78)!!.revoked)
        assertEquals((1L..30L).map(::path).toSet(), session.verifies.toSet())
        for (id in (1L..30L) - 15L) assertEquals("photo $id", ReadLevel.WHOLE, level(id))
        // After the stop the cloud was not asked to vouch for anything more: the first two windows only.
        assertEquals(2, session.looks.size)
    }

    @Test
    fun aReadBackThatCannotBeMadeStopsTheQuickCheckToo() {
        val all = (1L..4L).map { photo(it) }
        session.answers[path(1)] = BucketRead.NotChecked
        val r = checker(pick = { 0 }).check(all, CheckControl())
        assertEquals(CheckEnd.DONE, r.end)
        assertTrue(r.quickDropped)
        assertEquals(1, dropped)
        assertEquals(FreeUpWhy.COPY_NOT_CHECKED, record(1)!!.why)
        for (id in 2L..4L) assertEquals(ReadLevel.WHOLE, level(id))
        assertEquals(0, r.quick)
    }

    /** [id] checked by an earlier Quick check and still valid, in [state], with a Trash request out when [sent]. */
    private fun earlierQuick(id: Long, state: FreeUpState = FreeUpState.VERIFIED, sent: Boolean = false): FreeUpCandidate {
        val c = photo(id)
        store.put(
            FreeUpRecord(
                dest.target, dest.stamp, id, c.source.key, c.item.name, c.item.relativePath, c.item.mime, false, false, 64, c.item.modifiedSec * 1000, 10 + id,
                sha(lib.bytes(id)), path(id), false, c.item.takenMs, "", state, verifiedAt = clock.t - 60_000, copyTag = tag(id), readLevel = ReadLevel.QUICK,
                sentAt = if (sent) clock.t - 30_000 else 0, firstSentAt = if (sent) clock.t - 30_000 else 0, batch = if (sent) "m1" else "",
            ),
        )
        return c
    }

    @Test
    fun whenTheQuickCheckStopsEveryQuickStampNotInTrashIsTakenBackTheAskedOnesTooAndNoneMovesAgain() {
        earlierQuick(50)
        earlierQuick(51, sent = true)
        earlierQuick(52, state = FreeUpState.MOVING, sent = true)
        earlierQuick(53, state = FreeUpState.IN_TRASH, sent = true)
        session.answers[path(1)] = BucketRead.NotSame
        val now = listOf(photo(1), photo(2))
        val r = checker().check(now, CheckControl())
        assertTrue(r.quickDropped)
        // Taken back, not made into something else: the level still says how each was checked.
        for (id in 50L..52L) assertTrue("record $id", record(id)!!.revoked && level(id) == ReadLevel.QUICK)
        assertFalse(record(53)!!.revoked)
        // A request that went out keeps its times, for a late Allow to be settled; one already in Trash is history and stays as filed.
        assertTrue(record(51)!!.askedOnce && record(52)!!.askedOnce)
        assertEquals(FreeUpState.MOVING, record(52)!!.state)
        assertEquals(ReadLevel.QUICK, level(53))
        // A declined request settles back to checked with its times: it must not move on the stamp it lost, under any choices.
        val t = clock.t + 1000
        for (id in 50L..51L) {
            assertFalse(FreeUpRules.isValid(record(id)!!, dest, t, inFull = false, quick = true))
            assertFalse(FreeUpRules.movable(record(id)!!, dest, t, inFull = false, proofs = mapOf(id to UploadProof(record(id)!!.sha256, tag(id)))))
        }
        move(mover(proofsOf((50L..52L).map { photo(it) } + now)))
        assertTrue(requests.trashCalls.flatten().none { it in 50L..52L })
    }

    /** A recovery step (every move starts with one), with no other Trash request of the app since any of ours. */
    private fun recover() = FreeUpRecovery(store, lib, FreeUpRunning(), clock.t - 10 * 60_000, clock::now, otherTrashAt = { 0L }).recover(dest)

    @Test
    fun aStampTakenBackWhileItsTrashRequestWasOutIsKeptForTheLateAllowInEitherOrderAndSaidAsQuickChecked() {
        val c50 = earlierQuick(50)
        val c51 = earlierQuick(51, sent = true)
        earlierQuick(54, sent = true)
        session.answers[path(1)] = BucketRead.NotSame
        assertTrue(checker().check(listOf(photo(1), photo(2)), CheckControl()).quickDropped)
        for (id in listOf(50L, 51L, 54L)) assertTrue("record $id", record(id)!!.revoked)
        // 54: the late Allow landed before any recovery ran. 51: recovery runs first (every move's start runs one).
        lib.trash(54)
        recover()
        // Not asked for: a candidate again. Asked for and not in Trash: kept as it is, for the Allow that may still come.
        assertNull(record(50))
        assertEquals(FreeUpState.VERIFIED, record(51)!!.state)
        assertTrue(record(51)!!.revoked && record(51)!!.askedOnce && level(51) == ReadLevel.QUICK)
        // In Trash by our request: filed there with the level it had (never read back), its look after the move still to make.
        assertEquals(FreeUpState.IN_TRASH, record(54)!!.state)
        assertEquals(ReadLevel.QUICK, level(54))
        assertFalse(record(54)!!.lookedAfter)
        // It is never a check again, for the summary, the offer or a move, and a new check does not write its record over.
        val t = clock.t + 1000
        assertFalse(FreeUpRules.isValid(record(51)!!, dest, t, inFull = false, quick = true))
        assertFalse(FreeUpRules.movable(record(51)!!, dest, t, inFull = false, proofs = mapOf(51L to UploadProof(record(51)!!.sha256, tag(51)))))
        assertEquals(0, FreeUpCounts.summaryOf(store, dest, t, null).verifiedQuick)
        val before = record(51)
        checker(quick = false).check(listOf(c50, c51), CheckControl())
        assertEquals(before, record(51))
        assertEquals(ReadLevel.WHOLE, level(50))
        recover()
        assertEquals(before, record(51))
        // Then its late Allow lands: the same.
        lib.trash(51)
        recover()
        assertEquals(FreeUpState.IN_TRASH, record(51)!!.state)
        assertEquals(ReadLevel.QUICK, level(51))
        // The Trash note counts both as Quick-checked and never says their copies were verified against.
        val inTrash = listOf(record(51)!!, record(54)!!)
        val note = FreeUpCounts.trashNote(inTrash, listOf(51L, 54L), dest, rows = inTrash.associate { it.mediaId to lib.row(it.ref) })!!
        assertEquals(2, note.count)
        assertEquals(2, note.quick)
        val line = FreeUpTrashText.confirmLine(note, java.util.Locale.UK, java.util.TimeZone.getTimeZone("UTC"))
        assertFalse(line, line.contains("verified"))
        assertTrue(line, line.contains("It did not read the copy back."))
        // Kept across a restart, and a file from before the field reads as not taken back.
        store.put(before!!)
        store.compact()
        assertEquals(before, storeIn(tmp.root).get(dest.target, 51))
        assertFalse(FreeUpStore.decode(FreeUpStore.encode(before.copy(revoked = false)))!!.revoked)
        assertFalse(FreeUpStore.encode(before.copy(revoked = false)).has("revoked"))
    }

    private class Killed : RuntimeException()

    @Test
    fun theRefusedCopyIsKeptWithTheChoicesInOneWriteSoAKillBeforeItsRecordCannotLetItPassAgain() {
        assertTrue(store.saveOptions(FreeUpOptions(method = CheckMethod.QUICK)))
        val all = (1L..4L).map { photo(it) }
        // Photo 3's object holds other bytes behind the tag and size its upload recorded; it is the one read back.
        session.copies[path(3)] = FakeLibrary.bytesOf(99, 64)
        session.lookAnswers[path(3)] = CopyLook.THERE
        // The process dies right after the choices were kept: the read-back's own record is never written.
        val dying = FreeUpChecker(store, lib, reader, FreeUpRunning(), clock::now, inFull = false, quick = QuickCheck(reader, 20, { 2 }) { assertTrue(FreeUpRules.keepFull(store, it)); throw Killed() })
        try {
            dying.check(all, CheckControl())
            org.junit.Assert.fail("the kill")
        } catch (e: Killed) {
            // as planned
        }
        val key = FreeUpStore.refusedKey(dest.target, path(3))
        assertEquals(setOf(key), store.refusedCopies())
        assertEquals(CheckMethod.FULL, store.options()!!.method)
        assertEquals(FreeUpState.CHECKING, record(3)!!.state)
        recover()
        assertNull(record(3))
        // The user picks Quick again: the save from Choose keeps the refused copy, and takes only the stop's mark away.
        assertTrue(store.saveOptions(FreeUpOptions(method = CheckMethod.QUICK)))
        assertFalse(store.quickStopped())
        assertEquals(setOf(key), storeIn(tmp.root).refusedCopies())
        // The cloud still vouches for it, and it is not the one picked: it is read back all the same, and found out.
        val again = checker(pick = { 0 }).check(all, CheckControl())
        assertFalse(again.quickDropped)
        assertEquals(FreeUpWhy.COPY_DIFFERENT, record(3)!!.why)
        assertEquals(listOf(ReadLevel.WHOLE, ReadLevel.QUICK, ReadLevel.QUICK), listOf(1L, 2L, 4L).map(::level))
        assertEquals(setOf(key), store.refusedCopies())
        // Backed up again and read back the same: only then is it no longer kept as refused, and the choices are as they were.
        session.copies[path(3)] = lib.bytes(3).copyOf()
        session.lookAnswers.remove(path(3))
        checker(pick = { 0 }).check(all, CheckControl())
        assertEquals(ReadLevel.WHOLE, level(3))
        assertEquals(emptySet<String>(), store.refusedCopies())
        assertEquals(FreeUpOptions(method = CheckMethod.QUICK), store.options())
        // A stop with no copy read (no read could start) keeps none.
        assertTrue(FreeUpRules.keepFull(store, null))
        assertEquals(emptySet<String>(), store.refusedCopies())
        assertTrue(store.quickStopped())
    }

    @Test
    fun aReadBackThatFailsOnThePhonesSideIsThatItemsAnswerAloneAndAnotherIsReadBack() {
        val all = (1L..4L).map { photo(it) }
        // Photo 1 is picked, and it is edited while its copy is read: nothing is known of the copy by that.
        session.onVerify = { p -> if (p == path(1) && lib.trashed(1) == false) { session.onVerify = null; lib.edit(1) } }
        val r = checker(pick = { 0 }).check(all, CheckControl())
        assertEquals(CheckEnd.DONE, r.end)
        assertFalse(r.quickDropped)
        assertEquals(0, dropped)
        assertEquals(FreeUpState.NO_MATCH, record(1)!!.state)
        assertFalse(FreeUpRules.copyRefused(record(1)))
        // The next of those that waited was read back instead, and only then were the others filed.
        assertEquals(listOf(path(1), path(2)), session.verifies)
        assertEquals(listOf(ReadLevel.WHOLE, ReadLevel.QUICK, ReadLevel.QUICK), (2L..4L).map(::level))
        assertEquals(2, r.quick)
    }

    @Test
    fun aStopOnAPhoneThatCannotWriteItsListStillKeepsTheFullChoicesFirstSoNoQuickStampCounts() {
        assertTrue(store.saveOptions(FreeUpOptions(method = CheckMethod.QUICK)))
        val all = (1L..4L).map { photo(it) }
        // The second window's read-back finds another file; from just before it the list can no longer be written (a full phone).
        session.answers[path(3)] = BucketRead.NotSame
        var windows = 0
        val pick = { _: Int ->
            if (++windows == 2) File(store.dir, FreeUpStore.JOURNAL).let { j -> j.delete(); assertTrue(j.mkdirs()) }
            0
        }
        var kept: Boolean? = null
        val check = FreeUpChecker(store, lib, reader, FreeUpRunning(), clock::now, inFull = false, quick = QuickCheck(reader, 2, pick) { kept = FreeUpRules.keepFull(store) })
        val r = check.check(all, CheckControl())
        assertEquals(CheckEnd.NO_ROOM, r.end)
        assertTrue(r.quickDropped)
        // The choices went back to Full before any write of the list was tried: the first window's Quick stamp is still on disk as it
        // was (it could not be rewritten), and counts nowhere.
        assertEquals(true, kept)
        assertEquals(CheckMethod.FULL, store.options()!!.method)
        assertTrue(store.quickStopped())
        assertEquals(ReadLevel.QUICK, level(2))
        val s = FreeUpCounts.summaryOf(store, dest, clock.t + 1000, null)
        assertEquals(0, s.verifiedQuick)
        assertEquals(setOf(1L), s.verifiedIds)
        assertNull(FreeUpRules.movePlan(store.options()!!, all).proofs)
    }

    // ------------------------------------------------------------------------- a copy a read-back refused stays refused

    /** Photo 3's object holds other bytes behind the tag and size its upload recorded, and a Quick check's read-back found it. */
    private fun refusedByAReadBack(): List<FreeUpCandidate> {
        val all = (1L..4L).map { photo(it) }
        session.copies[path(3)] = FakeLibrary.bytesOf(99, 64)
        session.lookAnswers[path(3)] = CopyLook.THERE
        assertTrue(checker(pick = { 2 }).check(all, CheckControl()).quickDropped)
        assertEquals(FreeUpWhy.COPY_DIFFERENT, record(3)!!.why)
        session.looks.clear()
        session.verifies.clear()
        lib.opens.clear()
        return all
    }

    @Test
    fun aCopyAReadBackFoundWrongNeverPassesALaterQuickCheckThoughTheCloudStillVouchesForIt() {
        val all = refusedByAReadBack()
        // The user picks Quick again. The cloud still answers the upload's tag and size for photo 3, and another item is the one read back.
        store.remove(store.all().filter { it.mediaId != 3L }.map { it.storeKey })
        val r = checker(pick = { 0 }).check(all, CheckControl())
        assertEquals(CheckEnd.DONE, r.end)
        assertFalse(r.quickDropped)
        // Photo 3 was never among those the cloud was asked to vouch for: it was read back, and is kept again.
        assertTrue(session.looks.none { path(3) in it.keys })
        assertTrue(path(3) in session.verifies)
        assertEquals(FreeUpState.NO_MATCH, record(3)!!.state)
        assertEquals(FreeUpWhy.COPY_DIFFERENT, record(3)!!.why)
        assertEquals(2, r.quick)
    }

    @Test
    fun aRefusedCopyStaysRefusedThroughAStopAKillOrAPhotoThatCannotBeReadAndOnlyAMatchingReadBackClearsIt() {
        val all = refusedByAReadBack()
        val three = all.filter { it.item.id == 3L }
        // A stop during its read-back (a kill leaves the same on disk): the record is as it was, not a step in progress.
        assertEquals(CheckEnd.STOPPED, checker().check(three, CheckControl(stop = { lib.opens.isNotEmpty() })).end)
        assertEquals(FreeUpWhy.COPY_DIFFERENT, storeIn(tmp.root).get(dest.target, 3)!!.why)
        // The photo cannot be read this time: that says nothing of its copy, and does not clear it.
        lib.unreadable = setOf(3L)
        checker().check(three, CheckControl())
        assertEquals(FreeUpWhy.COPY_DIFFERENT, record(3)!!.why)
        lib.unreadable = emptySet()
        // Still not taken on the cloud's word.
        session.looks.clear()
        checker().check(three, CheckControl())
        assertTrue(session.looks.isEmpty())
        assertEquals(FreeUpWhy.COPY_DIFFERENT, record(3)!!.why)
        // The copy is the file again (backed up anew), and a read-back matches: checked, by that read-back.
        session.copies[path(3)] = lib.bytes(3).copyOf()
        val r = checker().check(three, CheckControl())
        assertEquals(1, r.verified)
        assertEquals(ReadLevel.WHOLE, level(3))
    }

    @Test
    fun aLostNetworkOrAStopWhileItemsWaitFilesNoneOfThem() {
        val all = (1L..5L).map { photo(it) }
        // The network goes after the files were read and before the cloud answers: the check ends, and none of the five is filed.
        lib.onOpen[5L] = { session.metered = true }
        val check = checker()
        assertEquals(CheckEnd.DESTINATION_GONE, check.check(all, CheckControl()).end)
        assertTrue(store.all().isEmpty())
        // A stop during the read-back: the same.
        session.metered = false
        var stop = false
        session.onLook = { stop = true }
        val r = checker().check(all, CheckControl(stop = { stop }))
        assertEquals(CheckEnd.STOPPED, r.end)
        assertEquals(0, r.verified)
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun aPauseReadsOneOfTheWaitingItemsBackFirstSoNoneIsLeftHalfChecked() {
        val all = listOf(photo(1), photo(2), photo(3, proof = false), photo(4))
        val r = checker(pick = { 1 }).check(all, CheckControl(between = { false }))
        assertEquals(CheckEnd.PAUSED, r.end)
        // 3 was read back in full, then the pause: 1 and 2 waited, 2 was read back for them, 1 is Quick-checked. 4 was not reached.
        assertEquals(listOf(path(3), path(2)), session.verifies)
        assertEquals(ReadLevel.QUICK, level(1))
        assertEquals(ReadLevel.WHOLE, level(2))
        assertEquals(ReadLevel.WHOLE, level(3))
        assertNull(record(4))
    }

    @Test
    fun aLongItemPassesWithoutALongReadAndTheReadBackTakesOneThatCanBeReadNow() {
        val big = listOf(photo(1, size = 400), photo(2, size = 400))
        val small = listOf(photo(3), photo(4))
        val r = checker(pick = { 0 }, longOver = 100).check(big + small, CheckControl(longReads = { false }))
        assertEquals(CheckEnd.DONE, r.end)
        assertEquals(listOf(path(3)), session.verifies)
        assertEquals(3, r.quick)
        assertEquals(ReadLevel.QUICK, level(1))
        assertEquals(ReadLevel.QUICK, level(2))
        assertEquals(0, r.waitingLong)
    }

    @Test
    fun whenNoWaitingItemCanBeReadBackNowTheQuickCheckStopsAndTheyWaitForALongRead() {
        val big = listOf(photo(1, size = 400), photo(2, size = 400))
        val r = checker(longOver = 100).check(big, CheckControl(longReads = { false }))
        assertEquals(CheckEnd.DONE, r.end)
        assertTrue(r.quickDropped)
        assertEquals(2, r.waitingLong)
        assertTrue(session.verifies.isEmpty())
        assertTrue(store.all().isEmpty())
    }

    // ------------------------------------------------------------------------------------- the stamp and where it counts

    @Test
    fun aQuickCheckedRecordCountsOnlyWhereTheChoicesAskForTheQuickCheck() {
        checker(pick = { 0 }).check((1L..3L).map { photo(it) }, CheckControl())
        val quick = record(2)!!
        val whole = record(1)!!
        assertEquals(ReadLevel.QUICK, quick.readLevel)
        val t = clock.t + 1000
        // Never by default, nor with Check videos in full on or off; only when the caller says the choices ask for it.
        assertFalse(FreeUpRules.isValid(quick, dest, t, inFull = false))
        assertFalse(FreeUpRules.isValid(quick, dest, t, inFull = true))
        assertTrue(FreeUpRules.isValid(quick, dest, t, inFull = false, quick = true))
        assertTrue(FreeUpRules.isValid(quick, dest, t, inFull = true, quick = true))
        // A read-back counts under either method (it is the stronger one).
        assertTrue(FreeUpRules.isValid(whole, dest, t, inFull = false))
        assertTrue(FreeUpRules.isValid(whole, dest, t, inFull = false, quick = true))
        // The 24 hours, the destination and the tag hold for it as for any check.
        assertFalse(FreeUpRules.isValid(quick, dest, quick.verifiedAt + FreeUpLimits.VALID_MS, inFull = false, quick = true))
        assertFalse(FreeUpRules.isValid(quick, dest.copy(stamp = "repo:other"), t, inFull = false, quick = true))
        assertFalse(FreeUpRules.isValid(quick.copy(copyTag = ""), dest, t, inFull = false, quick = true))
        assertFalse(FreeUpRules.isValid(quick.copy(target = FakeCopies.DEST.target, stamp = FakeCopies.DEST.stamp), FakeCopies.DEST, t, inFull = false, quick = true))
        // The summary counts it only under the Quick check, and says how many.
        val records = store.all()
        assertEquals(1, FreeUpCounts.summary(records, dest, t, inFull = false).verified)
        val s = FreeUpCounts.summary(records, dest, t, inFull = false, quick = true)
        assertEquals(3, s.verified)
        assertEquals(2, s.verifiedQuick)
    }

    @Test
    fun aFullCheckReadsAQuickCheckedItemBackAgain() {
        val all = (1L..3L).map { photo(it) }
        checker(pick = { 0 }).check(all, CheckControl())
        session.verifies.clear()
        val r = checker(quick = false).check(all, CheckControl())
        assertEquals(2, r.verified)
        assertEquals(listOf(path(2), path(3)), session.verifies)
        assertTrue(store.all().all { it.readLevel == ReadLevel.WHOLE })
        // And a Quick check after it reads nothing again: a read-back is enough for it.
        session.verifies.clear()
        assertEquals(0, checker().check(all, CheckControl()).looked)
        assertTrue(session.verifies.isEmpty())
    }

    // ---------------------------------------------------------------------------------------------------- the move

    private fun mover(proofs: Map<Long, UploadProof>?) = FreeUpMover(
        store, lib, reader, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, current = { dest to null }, inFull = false, proofs = proofs,
    )

    private fun move(m: FreeUpMover) = runBlocking { withTimeout(20_000) { m.move(requests, { false }) {} } }

    private fun proofsOf(candidates: List<FreeUpCandidate>) = FreeUpRules.movePlan(FreeUpOptions(method = CheckMethod.QUICK), candidates).proofs

    @Test
    fun aRecordThatIsNotOfferedAndWhoseRowChangedTooIsCountedOnceWithThoseThatStay() {
        val all = (1L..4L).map { photo(it) }
        checker(pick = { 0 }).check(all, CheckControl())
        // Since the check: 3's row was written again (another tag), 4's too and 4 is no longer offered (an album), 2 is only no longer offered.
        val now = all.map { c -> if (c.item.id >= 3L) c.copy(record = c.record.copy(copyTag = tag(900 + c.item.id))) else c }
        val m = FreeUpMover(
            store, lib, reader, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, current = { dest to null },
            offered = mapOf(1L to 1, 3L to 1), inFull = false, proofs = proofsOf(now),
        )
        val r = move(m)
        assertEquals(listOf(listOf(1L)), requests.trashCalls)
        assertEquals("the four the summary counted are one moved and three that stay", 3, r.notOffered)
        assertEquals(4, r.moved + r.notOffered)
    }

    @Test
    fun aMixedBatchMovesExactlyTheProvenOnes() {
        // 1 to 4 pass the Quick check (1 is read back); 5 has no upload record and is read back; 6's copy is not the file.
        val all = (1L..4L).map { photo(it) } + photo(5, proof = false) + photo(6, proof = false)
        session.copies[path(6)] = FakeLibrary.bytesOf(98, 64)
        checker(pick = { 0 }).check(all, CheckControl())
        assertEquals(listOf(ReadLevel.WHOLE, ReadLevel.QUICK, ReadLevel.QUICK, ReadLevel.QUICK, ReadLevel.WHOLE), (1L..5L).map(::level))
        assertEquals(FreeUpState.NO_MATCH, record(6)!!.state)
        // Since its check, 3's ledger row was written again by another upload (another tag), and 4's lost its record.
        val now = all.map { c ->
            when (c.item.id) {
                3L -> c.copy(record = c.record.copy(copyTag = tag(903)))
                4L -> c.copy(record = c.record.copy(sha256 = null, copyTag = null))
                else -> c
            }
        }
        val r = move(mover(proofsOf(now)))
        assertEquals(MoveEnd.DONE, r.end)
        assertEquals(listOf(listOf(1L, 2L, 5L)), requests.trashCalls)
        // The two the summary counted and the move left are said with those that stay, so the count asked for is accounted for.
        assertEquals(2, r.notOffered)
        for (id in listOf(3L, 4L, 6L)) assertTrue("photo $id stays", lib.trashed(id) != true)
        // Every look of the move asked the cloud with the tag each upload recorded.
        assertTrue(session.strictLooks.isNotEmpty() && session.lookTags.filter { path(2) in it.keys }.all { it[path(2)] == tag(2) })
    }

    @Test
    fun aMoveUnderTheFullChoicesTakesNoQuickCheckedRecord() {
        val all = (1L..3L).map { photo(it) }
        checker(pick = { 0 }).check(all, CheckControl())
        val r = move(mover(proofs = null))
        assertEquals(listOf(listOf(1L)), requests.trashCalls)
        assertEquals(1, r.moved)
        assertTrue(lib.trashed(2) != true && lib.trashed(3) != true)
        assertEquals(null, FreeUpRules.movePlan(FreeUpOptions(), all).proofs)
    }

    @Test
    fun aQuickCheckedCopyWrittenAgainOrLostBeforeTheMoveKeepsItsPhoto() {
        val all = (1L..4L).map { photo(it) }
        checker(pick = { 0 }).check(all, CheckControl())
        // Between the check and the move: 2's object was written again (another tag), 3's went on the lost list.
        session.etags[path(2)] = tag(902)
        session.lost += path(3)
        val r = move(mover(proofsOf(all)))
        assertEquals(listOf(listOf(1L, 4L)), requests.trashCalls)
        assertEquals(2, r.moved)
        assertTrue(lib.trashed(2) != true && lib.trashed(3) != true)
    }

    @Test
    fun putThemBackWorksForQuickMovedItemsTheSame() {
        val all = (1L..3L).map { photo(it) }
        checker(pick = { 0 }).check(all, CheckControl())
        val moved = move(mover(proofsOf(all)))
        assertEquals(3, moved.moved)
        val back = runBlocking { withTimeout(20_000) { mover(null).putBack(requests, moved.batch) } }
        assertEquals(3, back.back)
        assertTrue((1L..3L).all { lib.trashed(it) == false })
    }

    @Test
    fun recoveryKeepsAQuickCheckedRecordForTheOfferAndTheMoveToJudge() {
        val all = (1L..3L).map { photo(it) }
        checker(pick = { 0 }).check(all, CheckControl())
        FreeUpRecovery(store, lib, FreeUpRunning(), clock.t - 10 * 60_000, clock::now).recover(dest)
        assertEquals(ReadLevel.QUICK, level(2))
        assertEquals(FreeUpState.VERIFIED, record(2)!!.state)
    }

    // ------------------------------------------------------------------------ a delete from the cloud that waits

    private fun idOf(n: Long) = path(n).substringAfterLast('/')

    @Test
    fun theQuickCheckTakesNoCopyWithADeleteFromTheCloudThatWaits() {
        val all = (1L..3L).map { photo(it) }
        leaving = setOf(idOf(2))
        checker(pick = { 0 }).check(all, CheckControl())
        assertEquals(FreeUpState.NO_MATCH, record(2)?.state)
        assertEquals(FreeUpWhy.COPY_MISSING, record(2)?.why)
        assertEquals(FreeUpState.VERIFIED, record(1)?.state)
        assertEquals(FreeUpState.VERIFIED, record(3)?.state)
    }

    @Test
    fun aQuickCheckedRecordDoesNotOutliveADeleteSavedSince() {
        val all = (1L..3L).map { photo(it) }
        checker(pick = { 0 }).check(all, CheckControl())
        assertEquals("Quick-checked, never read back", ReadLevel.QUICK, level(2))
        // The Quick stamp is valid and its upload record unchanged; the delete was saved after the check.
        leaving = setOf(idOf(2))
        val r = move(mover(proofsOf(all)))
        assertEquals(listOf(listOf(1L, 3L)), requests.trashCalls)
        assertEquals(2, r.moved)
        assertEquals(FreeUpState.NO_MATCH, record(2)?.state)
    }
}

package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.Fingerprint
import com.markfoundry.gallery.actions.PhotoWriteLocks
import com.markfoundry.gallery.convert.TrashWait
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
 * The move to Trash (design 4.1, 3.4, 4.5) against the fake library and requests: every result is what the library holds
 * afterwards, never what a dialog said; nothing changes on a doubt; it never deletes.
 */
class FreeUpMoverTest {
    @get:Rule val tmp = TemporaryFolder()

    private val clock = FakeClock()
    private val lib = FakeLibrary(clock)
    private val copies = FakeCopies()
    private val requests = FakeRequests(lib)
    private val dest = FakeCopies.DEST
    private val store by lazy { storeIn(tmp.root) }
    private val running = FreeUpRunning()

    /** No other Trash request of the app since any request of these tests: a late Allow can be told from another feature's trash. */
    private val noneSince: () -> Long = { 0L }

    /** [otherTrashAt]: when the app last sent another feature's Trash request; by default, as in the app's own default, just now. */
    private fun mover(c: CopyReader = copies, otherTrashAt: () -> Long = { Long.MAX_VALUE }, counted: Set<Long>? = null) =
        FreeUpMover(store, lib, c, running, clock::now, pause = { clock.t += it; yield() }, counted = counted, otherTrashAt = otherTrashAt, inFull = false)

    /** [n] photos checked a moment ago at the current destination, with their copies on the drive. */
    private fun checked(ids: LongRange, size: Int = 64, group: (Long) -> String = { "" }): List<FreeUpRecord> {
        val out = ids.map { id ->
            val bytes = FakeLibrary.bytesOf(id, size)
            val item = lib.add(id, bytes)
            val row = lib.entries.getValue(id).row
            val path = "2025/11/${item.name}"
            copies.files[path] = bytes.copyOf()
            FreeUpRecord(
                dest.target, dest.stamp, id, item.relativePath + item.name, item.name, item.relativePath, item.mime, false, false,
                row.sizeBytes, row.modifiedSec * 1000, row.generation, Fingerprint.of(bytes.inputStream()).sha256, path, false,
                item.takenMs, group(id), FreeUpState.VERIFIED, verifiedAt = clock.t - 60_000,
                groupSize = if (group(id).isEmpty()) 1 else ids.count { group(it) == group(id) },
                readLevel = ReadLevel.WHOLE,
            )
        }
        store.put(out)
        return out
    }

    private fun move(stop: () -> Boolean = { false }, otherTrashAt: () -> Long = { Long.MAX_VALUE }, counted: Set<Long>? = null) =
        runBlocking { withTimeout(20_000) { mover(otherTrashAt = otherTrashAt, counted = counted).move(requests, stop) {} } }

    private fun stateOf(id: Long) = store.get(dest.target, id)?.state

    /** The result's count of moved items is what the library has in Trash, among [ids]. */
    private fun assertMovedIsWhatIsInTrash(r: MoveResult, ids: LongRange) {
        assertEquals(ids.count { lib.trashed(it) == true && stateOf(it) == FreeUpState.IN_TRASH }, r.moved)
        assertEquals(ids.count { lib.trashed(it) == true && stateOf(it) == FreeUpState.IN_TRASH }, ids.count { stateOf(it) == FreeUpState.IN_TRASH })
    }

    @Test
    fun checkedItemsGoToTrashAndAreCheckedThereAgain() {
        checked(1L..3L)
        val r = move()
        assertEquals(MoveEnd.DONE, r.end)
        assertEquals(3, r.moved)
        assertEquals(3 * 64L, r.movedBytes)
        assertTrue(r.trashEndsSec > 0)
        assertEquals(listOf(listOf(1L, 2L, 3L)), requests.trashCalls)
        (1L..3L).forEach { assertEquals(FreeUpState.IN_TRASH, stateOf(it)) }
        // Read at the gate, and again in Trash.
        assertEquals(3, lib.opens.count { !it.second })
        assertEquals(3, lib.opens.count { it.second })
        assertMovedIsWhatIsInTrash(r, 1L..3L)
    }

    @Test
    fun neverMoreThanTwoHundredInOneRequestAndADenyOnTheThirdLeavesExactlyFourHundred() {
        checked(1L..10_000L, size = 16)
        requests.trashAnswers = ArrayDeque(listOf(FakeRequests.Answer.ALLOW, FakeRequests.Answer.ALLOW, FakeRequests.Answer.DENY))
        val r = move()
        assertTrue(requests.trashCalls.all { it.size <= 200 })
        assertEquals(3, requests.trashCalls.size)
        assertEquals(MoveEnd.DECLINED, r.end)
        assertEquals(400, r.moved)
        assertEquals(400, (1L..10_000L).count { lib.trashed(it) == true })
        assertEquals(9_600, (1L..10_000L).count { stateOf(it) == FreeUpState.VERIFIED })
        assertEquals(9_600, r.notMoved)
        assertMovedIsWhatIsInTrash(r, 1L..10_000L)
    }

    @Test
    fun aFileEditedBetweenTheCheckAndTheMoveIsKeptEvenWhenTheRowDoesNotShowIt() {
        checked(1L..3L)
        lib.edit(1)
        lib.editSilently(2)
        val r = move()
        assertEquals(listOf(listOf(3L)), requests.trashCalls)
        assertEquals(2, r.changed)
        assertEquals(FreeUpWhy.PHOTO_CHANGED, store.get(dest.target, 1)!!.why)
        assertEquals(FreeUpWhy.PHOTO_CHANGED, store.get(dest.target, 2)!!.why)
        assertEquals(false, lib.trashed(1))
        assertEquals(false, lib.trashed(2))
    }

    @Test
    fun aFileEditedWhileTheDialogIsUpIsPutBack() {
        checked(1L..2L)
        requests.onAsk = { lib.edit(2) }
        val r = move()
        assertEquals(1, r.moved)
        assertEquals(1, r.putBack)
        assertEquals(listOf(listOf(2L)), requests.restoreCalls)
        assertEquals(FreeUpState.PUT_BACK, stateOf(2))
        assertEquals(FreeUpWhy.CHANGED_WHILE_MOVED, store.get(dest.target, 2)!!.why)
        assertEquals(false, lib.trashed(2))
        assertMovedIsWhatIsInTrash(r, 1L..2L)
    }

    @Test
    fun aFileEditedWhileTheDialogIsUpIsPutBackEvenWhenThePhoneRunsOutOfRoom() {
        checked(1L..2L)
        requests.onAsk = {
            lib.edit(2)
            val journal = File(store.dir, FreeUpStore.JOURNAL)
            journal.delete()
            assertTrue(journal.mkdirs()) // the disk fills while the dialog is up: no write of the list works from here
        }
        val r = move()
        assertEquals(listOf(listOf(2L)), requests.restoreCalls) // the changed photo still goes back: no checked copy
        assertEquals(false, lib.trashed(2))
        assertEquals(1, r.putBack)
        assertEquals(MoveEnd.NO_ROOM, r.end) // not "done": the list could not be written
        assertEquals(1, r.moved) // the batch's counts, from MediaStore
        assertEquals(FreeUpState.MOVING, stateOf(2)) // not written: recovery settles it, a delete confirm says it cannot tell
    }

    @Test
    fun aDiskThatFillsBetweenBatchesKeepsTheCountsAndTheIdOfWhatMoved() {
        for (full in listOf(1, 2)) { // before batch 2 of 2, and before batch 3 of 3
            val t = TemporaryFolder().apply { create() }
            val s = storeIn(t.root)
            val l = FakeLibrary(clock)
            val c = FakeCopies()
            val ids = 1L..(full + 1).toLong()
            for (id in ids) {
                val bytes = FakeLibrary.bytesOf(id, 64)
                val item = l.add(id, bytes)
                val row = l.entries.getValue(id).row
                c.files["2025/11/${item.name}"] = bytes.copyOf()
                s.put(FreeUpRecord(dest.target, dest.stamp, id, item.relativePath + item.name, item.name, item.relativePath, item.mime, false, false,
                    row.sizeBytes, row.modifiedSec * 1000, row.generation, Fingerprint.of(bytes.inputStream()).sha256, "2025/11/${item.name}", false,
                    item.takenMs, "", FreeUpState.VERIFIED, verifiedAt = clock.t - 60_000, readLevel = ReadLevel.WHOLE))
            }
            val q = FakeRequests(l)
            val m = FreeUpMover(s, l, c, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, batchSize = 1, inFull = false)
            val r = runBlocking {
                withTimeout(20_000) {
                    m.move(q, { false }) { p ->
                        if (p.moved == full) File(s.dir, FreeUpStore.JOURNAL).let { j -> j.delete(); assertTrue(j.mkdirs()) }
                    }
                }
            }
            assertEquals(MoveEnd.NO_ROOM, r.end)
            assertEquals(full, r.moved) // what is in Trash, still said: Open Trash and Put them back stay
            assertEquals(1, r.notMoved) // the batch that could not be written, and none after it
            assertTrue(r.batch.isNotEmpty())
            assertEquals(full, q.trashCalls.size)
            assertEquals(ids.map { it <= full }, ids.map { l.trashed(it) })
            t.delete()
        }
    }

    @Test
    fun whenTrashCannotBeReadTheRowValuesDecideAfterTheMove() {
        lib.trashReadable = false
        checked(1L..2L)
        requests.onAsk = { lib.edit(2, sameSecond = false) }
        val r = move()
        assertEquals(1, r.moved)
        assertEquals(FreeUpState.PUT_BACK, stateOf(2))
    }

    @Test
    fun aDialogThatSaysYesButMovedNothingMovedNothing() {
        checked(1L..2L)
        requests.defaultAnswer = FakeRequests.Answer.LIE_ALLOW
        val r = move()
        assertEquals(0, r.moved)
        assertEquals(MoveEnd.DECLINED, r.end)
        assertEquals(FreeUpState.VERIFIED, stateOf(1))
        assertEquals(2, r.notMoved)
    }

    @Test
    fun itemsThatMovedWithNoAnswerSeenAreCountedFromMediaStore() {
        checked(1L..2L)
        requests.defaultAnswer = FakeRequests.Answer.MOVES_SILENTLY
        val r = move()
        assertEquals(MoveEnd.DONE, r.end)
        assertEquals(2, r.moved)
        assertMovedIsWhatIsInTrash(r, 1L..2L)
    }

    @Test
    fun aKillWhileTheDialogIsUpFindsTheBatchMovingOnDisk() {
        checked(1L..2L)
        var onDisk: List<FreeUpRecord?> = emptyList()
        // What a process killed with the dialog up leaves behind: the journal as it was when the request went out.
        requests.onAsk = { storeIn(tmp.root).let { s -> onDisk = listOf(s.get(dest.target, 1), s.get(dest.target, 2)) } }
        move()
        assertEquals(listOf(FreeUpState.MOVING, FreeUpState.MOVING), onDisk.map { it?.state })
        assertTrue(onDisk.all { it != null && it.batch.isNotEmpty() && it.sentAt > 0 })
    }

    @Test
    fun noAnswerLeavesTheBatchMovingAfterTheWaitAndRecoverySettlesALateAllow() {
        checked(1L..2L)
        requests.defaultAnswer = FakeRequests.Answer.NOTHING
        val start = clock.t
        val r = move(otherTrashAt = noneSince)
        assertEquals(MoveEnd.NO_ANSWER, r.end)
        assertEquals(2, r.waiting)
        assertEquals(0, r.moved)
        assertTrue(clock.t - start >= TrashWait.TIMEOUT_MS)
        assertEquals(FreeUpState.MOVING, stateOf(1))
        // The process dies with the dialog up; the user taps Allow later.
        lib.trash(1)
        lib.trash(2)
        FreeUpRecovery(storeIn(tmp.root), lib, FreeUpRunning(), clock.t, otherTrashAt = noneSince).recover(dest)
        val after = storeIn(tmp.root)
        assertEquals(FreeUpState.IN_TRASH, after.get(dest.target, 1)?.state)
        assertEquals(FreeUpState.IN_TRASH, after.get(dest.target, 2)?.state)
    }

    @Test
    fun aRequestThatCouldNotBeShownEndsAtOnceAndMovesNothing() {
        checked(1L..2L)
        requests.defaultAnswer = FakeRequests.Answer.UNASKED
        val start = clock.t
        val r = move()
        assertEquals(MoveEnd.COULD_NOT_ASK, r.end)
        assertTrue(clock.t - start < TrashWait.TIMEOUT_MS)
        assertEquals(FreeUpState.VERIFIED, stateOf(1))
        assertEquals(FreeUpState.VERIFIED, stateOf(2))
    }

    @Test
    fun aDestinationChangedBetweenTheCheckAndTheMoveMovesNothing() {
        checked(1L..2L)
        val other = FakeCopies(dest.copy(stamp = "vol:9999-0000", volumeId = "9999-0000"))
        val r = runBlocking { mover(other).move(requests, { false }) {} }
        assertEquals(MoveEnd.DESTINATION_CHANGED, r.end)
        assertTrue(requests.trashCalls.isEmpty())
        assertNull(stateOf(1))
    }

    @Test
    fun aCopyGoneFromTheDriveOrADriveUnpluggedMovesNothingOfIt() {
        checked(1L..2L)
        copies.files.remove("2025/11/IMG_1.jpg")
        val r = move()
        assertEquals(1, r.copyMissing)
        assertEquals(FreeUpWhy.COPY_MISSING, store.get(dest.target, 1)!!.why)
        assertEquals(listOf(listOf(2L)), requests.trashCalls)
        checked(3L..3L)
        copies.gone = true
        assertEquals(MoveEnd.DESTINATION_GONE, move().end)
        assertEquals(false, lib.trashed(3))
        // There when the move began, pulled before the batch's look: nothing of it is sent.
        copies.gone = false
        val pulled = object : CopyReader by copies {
            override fun look(copies: Map<String, Long>): Map<String, CopyLook> = throw com.markfoundry.sealedbucket.backup.TargetUnavailable("pulled")
        }
        val late = runBlocking { withTimeout(20_000) { mover(pulled).move(requests, { false }) {} } }
        assertEquals(MoveEnd.DESTINATION_GONE, late.end)
        assertEquals(1, late.notMoved)
        assertEquals(false, lib.trashed(3))
        assertEquals(listOf(listOf(2L)), requests.trashCalls)
    }

    @Test
    fun anItemSomethingElseTrashedIsLeftAndNeverCountedAsOurs() {
        checked(1L..2L)
        lib.trash(1) // the Vault, the converter or the user
        val r = move()
        assertEquals(1, r.alreadyInTrash)
        assertEquals(1, r.moved)
        assertEquals(FreeUpState.LEFT, stateOf(1))
        assertEquals(listOf(listOf(2L)), requests.trashCalls)
        // Trash emptied: only ours becomes freed, and only ours is in the Trash screen's note.
        assertEquals(1 to "Stick", FreeUpCounts.trashNote(store.all(), listOf(1L, 2L), dest, rows = lib.rows(store.all().map { it.ref }))?.let { it.count to it.destination })
        lib.delete(1)
        lib.delete(2)
        FreeUpRecovery(store, lib, FreeUpRunning(), clock.t).recover(dest)
        assertEquals(FreeUpState.LEFT, stateOf(1))
        assertEquals(FreeUpState.FREED, stateOf(2))
        assertEquals(1, FreeUpCounts.summary(store.all(), dest, clock.t, inFull = false).freed)
    }

    @Test
    fun aPhotoAnotherWriteHoldsIsInUseAndTheGateNeverWaitsForIt() = runBlocking {
        checked(1L..2L)
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val replace = launch(Dispatchers.Default) {
            PhotoWriteLocks.withLock(1L) {
                inside.complete(Unit)
                release.await()
            }
        }
        withTimeout(10_000) { inside.await() }
        val r = withTimeout(10_000) { mover().move(requests, { false }) {} }
        release.complete(Unit)
        replace.join()
        assertEquals(1, r.inUse)
        assertEquals(listOf(listOf(2L)), requests.trashCalls)
        assertEquals(FreeUpState.VERIFIED, stateOf(1))
    }

    @Test
    fun whileItsRequestIsUpAPhotoIsHeldAgainstOtherWrites() {
        checked(1L..1L)
        var heldElsewhere: Boolean? = null
        requests.onAsk = { heldElsewhere = runBlocking(Dispatchers.Default) { PhotoWriteLocks.tryWithLock(1L) { true } } == null }
        move()
        assertEquals(true, heldElsewhere)
        assertEquals(true, runBlocking { PhotoWriteLocks.tryWithLock(1L) { true } })
    }

    @Test
    fun aPairGoesWholeOrNotAtAll() {
        checked(1L..4L) { if (it <= 2) "pair" else "" }
        lib.edit(2) // one half changed: the other half stays too
        val r = move()
        assertEquals(listOf(listOf(3L, 4L)), requests.trashCalls)
        assertEquals(FreeUpState.VERIFIED, stateOf(1))
        assertEquals(false, lib.trashed(1))
        assertEquals(2, r.moved)
    }

    @Test
    fun aPairThatLandsHalfIsPutBackWhole() {
        checked(1L..2L) { "pair" }
        requests.defaultAnswer = FakeRequests.Answer.DENY
        requests.onAsk = { lib.trash(1) } // one went straight through, the dialog for the other was declined
        val r = move()
        assertEquals(0, r.moved)
        assertEquals(listOf(listOf(1L)), requests.restoreCalls)
        assertEquals(false, lib.trashed(1))
        assertEquals(false, lib.trashed(2))
        assertMovedIsWhatIsInTrash(r, 1L..2L)
    }

    @Test
    fun aCheckOlderThanADayIsNotMoved() {
        checked(1L..1L)
        clock.t += FreeUpLimits.VALID_MS
        assertEquals(MoveEnd.NOTHING_TO_MOVE, move().end)
        assertTrue(requests.trashCalls.isEmpty())
    }

    @Test
    fun aSecondMoveWhileOneRunsAndAStoreThatCannotBeWrittenMoveNothing() {
        checked(1L..1L)
        running.tryEnter()
        assertEquals(MoveEnd.BUSY, move().end)
        running.exit()
        val dir = store.dir
        dir.deleteRecursively()
        File(dir.path).writeText("not a folder")
        assertEquals(MoveEnd.NO_ROOM, move().end)
        assertTrue(requests.trashCalls.isEmpty())
    }

    @Test
    fun locationAccessTakenBackAtTheGateSendsNothing() {
        checked(1L..2L)
        lib.onOpen[1] = { lib.canReadOriginals = false }
        val r = move()
        assertEquals(MoveEnd.LOCATION_ACCESS_LOST, r.end)
        assertTrue(requests.trashCalls.isEmpty())
    }

    @Test
    fun stopBetweenBatchesLeavesTheRestChecked() {
        checked(1L..450L, size = 16)
        var batches = 0
        val r = runBlocking { mover().move(requests, { batches >= 1 }) { batches++ } }
        assertEquals(MoveEnd.STOPPED, r.end)
        assertEquals(200, r.moved)
        assertEquals(250, r.notMoved)
        assertEquals(250, (1L..450L).count { stateOf(it) == FreeUpState.VERIFIED })
    }

    @Test
    fun putThemBackTakesTheMoveOutOfTrash() {
        checked(1L..3L)
        val r = move()
        val back = runBlocking { mover().putBack(requests, r.batch) }
        assertEquals(PutBackResult(3, 3, 0), back)
        (1L..3L).forEach {
            assertEquals(false, lib.trashed(it))
            assertEquals(FreeUpState.PUT_BACK, stateOf(it))
        }
    }

    @Test
    fun recoveryMarksAChangedItemAndTheScreenPutsItBack() {
        checked(1L..1L)
        requests.defaultAnswer = FakeRequests.Answer.NOTHING
        move(otherTrashAt = noneSince)
        lib.edit(1)
        lib.trash(1)
        FreeUpRecovery(store, lib, FreeUpRunning(), clock.t, otherTrashAt = noneSince).recover(dest)
        assertEquals(FreeUpState.LEFT, stateOf(1))
        assertEquals(1, runBlocking { mover(otherTrashAt = noneSince).putBackChanged(requests) })
        assertEquals(false, lib.trashed(1))
        assertEquals(FreeUpState.PUT_BACK, stateOf(1))
    }

    @Test
    fun aChangedPhotoTrashedAgainBeforeRecoveryRanIsNeverPutBack() {
        checked(1L..1L)
        requests.defaultAnswer = FakeRequests.Answer.NOTHING
        move(otherTrashAt = noneSince)
        lib.edit(1)
        lib.trash(1)
        FreeUpRecovery(store, lib, FreeUpRunning(), clock.t, otherTrashAt = noneSince).recover(dest)
        assertEquals(FreeUpWhy.CHANGED_WHILE_MOVED, store.get(dest.target, 1)!!.why)
        // Taken out by hand and trashed again (by the Vault, say) a day later, with no recovery in between: another trash.
        lib.trashAgain(1, laterMs = 24 * 3600_000L)
        assertTrue(mover(otherTrashAt = noneSince).changedInTrash().isEmpty())
        assertEquals(0, runBlocking { mover(otherTrashAt = noneSince).putBackChanged(requests) })
        assertTrue(requests.restoreCalls.isEmpty())
        assertEquals(true, lib.trashed(1))
    }

    /** [ids] checked, and an earlier request for [asked] that was put back to checked when no answer came. */
    private fun askedBefore(ids: LongRange, asked: Long) {
        checked(ids)
        store.put(store.get(dest.target, asked)!!.copy(batch = "m0/0", sentAt = clock.t - 60_000))
    }

    @Test
    fun aLateAllowFoundAtTheGateIsCheckedInTrashAndNotAskedAgain() {
        askedBefore(1L..2L, asked = 1)
        lib.trash(1) // the earlier dialog was answered after all
        val r = move(otherTrashAt = noneSince)
        assertEquals(listOf(listOf(2L)), requests.trashCalls)
        assertEquals(FreeUpState.IN_TRASH, stateOf(1))
        assertEquals(1, r.landedEarlier)
        assertEquals(0, r.alreadyInTrash)
        assertTrue(lib.opens.contains(1L to true)) // its bytes were read in Trash
    }

    @Test
    fun aLateAllowOfAPhotoChangedSinceIsTakenOutOfTrashAtTheGate() {
        askedBefore(1L..2L, asked = 1)
        lib.edit(1)
        lib.trash(1)
        val r = move(otherTrashAt = noneSince)
        assertEquals(listOf(listOf(1L)), requests.restoreCalls)
        assertEquals(false, lib.trashed(1))
        assertEquals(FreeUpState.PUT_BACK, stateOf(1))
        assertEquals(FreeUpWhy.CHANGED_WHILE_MOVED, store.get(dest.target, 1)!!.why)
        assertEquals(1, r.putBack)
        assertEquals(1, r.moved)
    }

    @Test
    fun aDeclineKeepsTheRequestOnRecordSoALateAllowIsStillChecked() {
        checked(1L..1L)
        requests.defaultAnswer = FakeRequests.Answer.DENY
        val r = move()
        assertEquals(MoveEnd.DECLINED, r.end)
        val after = store.get(dest.target, 1)!!
        assertEquals(FreeUpState.VERIFIED, after.state)
        assertTrue(after.askedOnce)
        assertEquals("${r.batch}/0", after.batch)
    }

    @Test
    fun anItemTheRulesNoLongerOfferIsNotMoved() {
        checked(1L..3L)
        val r = runBlocking { FreeUpMover(store, lib, copies, running, clock::now, pause = { clock.t += it; yield() }, offered = mapOf(1L to 1, 3L to 1), inFull = false).move(requests, { false }) {} }
        assertEquals(listOf(listOf(1L, 3L)), requests.trashCalls)
        assertEquals(1, r.notOffered)
        assertEquals(FreeUpState.VERIFIED, stateOf(2))
    }

    @Test
    fun aPairWithOnlyOneHalfCheckedDoesNotMove() {
        checked(1L..2L) { "pair" }
        store.remove(listOf(store.get(dest.target, 2)!!.storeKey)) // the check stopped between the two
        val r = move()
        assertEquals(MoveEnd.NOTHING_TO_MOVE, r.end)
        assertTrue(requests.trashCalls.isEmpty())
    }

    @Test
    fun theDestinationIsAskedBeforeEveryBatch() {
        for ((answer, end) in listOf((null to FreeUpRefusal.NOT_CONNECTED) to MoveEnd.DESTINATION_GONE, (dest.copy(stamp = "vol:other") to null) to MoveEnd.DESTINATION_CHANGED)) {
            requests.trashCalls.clear()
            store.remove(store.all().map { it.storeKey })
            lib.entries.clear()
            checked(1L..3L)
            var asked = 0
            val mover = FreeUpMover(store, lib, copies, running, clock::now, pause = { clock.t += it; yield() }, batchSize = 1, current = { if (++asked == 1) dest to null else answer }, inFull = false)
            val r = runBlocking { withTimeout(20_000) { mover.move(requests, { false }) {} } }
            assertEquals(end, r.end)
            assertEquals(listOf(listOf(1L)), requests.trashCalls)
            assertEquals(2, r.notMoved)
        }
    }

    @Test
    fun aRowOutOfViewAfterTheRequestWaitsAsMovingAndIsNeverCountedGone() {
        checked(1L..1L)
        lib.absenceTells = false // photo access made partial while the dialog was up
        requests.onAsk = { ids -> ids.forEach(lib::delete) }
        val r = move()
        assertEquals(1, r.waiting)
        assertEquals(0, r.alreadyInTrash)
        assertEquals(FreeUpState.MOVING, stateOf(1))
    }

    @Test
    fun aRowThatLeavesTheLibraryEndsTheWaitAtOnce() {
        checked(1L..1L)
        requests.defaultAnswer = FakeRequests.Answer.NOTHING
        requests.onAsk = { ids -> ids.forEach(lib::delete) } // deleted by something else while the dialog was up
        val start = clock.t
        move()
        assertTrue(clock.t - start < TrashWait.TIMEOUT_MS)
        assertEquals(FreeUpState.LEFT, stateOf(1))
        assertEquals(FreeUpWhy.GONE, store.get(dest.target, 1)!!.why)
    }

    @Test
    fun putThemBackNeedsNoDrive() {
        checked(1L..2L)
        val r = move()
        val noDrive = FreeUpMover(store, lib, NoDrive, running, clock::now, pause = { clock.t += it; yield() }, inFull = false)
        assertEquals(2, runBlocking { noDrive.putBack(requests, r.batch) }.back)
        assertEquals(false, lib.trashed(1))
        // A move through it ends before anything is asked.
        checked(3L..3L)
        assertTrue(runBlocking { noDrive.move(requests, { false }) {} }.end != MoveEnd.DONE)
        assertEquals(1, requests.trashCalls.size)
    }

    @Test
    fun theWaitRunsOnTheElapsedClockWhateverTheWallClockDoes() {
        checked(1L..1L)
        requests.defaultAnswer = FakeRequests.Answer.NOTHING
        var elapsed = 0L
        var jumped = false
        val mover = FreeUpMover(
            store, lib, copies, running, clock::now, batchSize = FreeUpLimits.BATCH_SIZE, elapsed = { elapsed },
            pause = { ms ->
                elapsed += ms
                clock.t += ms
                if (!jumped) clock.t += 3_600_000 // the clock is set an hour ahead while the dialog is up
                jumped = true
                yield()
            },
            inFull = false,
        )
        val r = runBlocking { withTimeout(20_000) { mover.move(requests, { false }) {} } }
        assertEquals(MoveEnd.NO_ANSWER, r.end)
        assertTrue("waited ${elapsed} ms", elapsed >= TrashWait.TIMEOUT_MS)
    }

    @Test
    fun aPutBackWhoseRowIsOutOfViewIsStillInTrashNotGone() {
        checked(1L..1L)
        val r = move()
        lib.absenceTells = false
        lib.delete(1)
        assertEquals(0, runBlocking { mover().putBack(requests, r.batch) }.back)
        assertEquals(FreeUpState.IN_TRASH, stateOf(1))
    }

    @Test
    fun aRowOutOfViewAtTheGateIsUnknownNotGone() {
        checked(1L..2L)
        lib.absenceTells = false // a card taken out, or photo access made partial, since the check
        lib.delete(1)
        val r = move()
        assertEquals(listOf(listOf(2L)), requests.trashCalls)
        assertEquals(FreeUpState.VERIFIED, stateOf(1))
        assertEquals(0, r.alreadyInTrash)
        assertEquals(1, r.notMoved)
    }

    @Test
    fun anAllowTappedLongAfterAnEarlierRequestLandsTheCheckedBytesAsOursAtTheGate() {
        checked(1L..3L)
        val sent = clock.t - FreeUpLimits.LATE_ALLOW_MS - 60_000
        store.put(store.get(dest.target, 1)!!.copy(batch = "m0/0", sentAt = sent, firstSentAt = sent)) // its dialog stayed up past the wait
        store.put(store.get(dest.target, 2)!!.copy(batch = "m0/0", sentAt = sent, firstSentAt = sent))
        lib.trash(1) // Allow, eleven minutes after: the checked bytes
        lib.unreadable = setOf(2L)
        lib.trash(2) // the same, but its bytes in Trash cannot be read: the row values alone are not enough so late
        lib.trash(3) // never asked for by us: trashed by something else
        val r = move(otherTrashAt = { sent - 60_000 }) // no other Trash request of the app since the request
        assertTrue("nothing left to ask for", requests.trashCalls.isEmpty())
        assertEquals(FreeUpState.IN_TRASH, stateOf(1))
        assertFalse(store.get(dest.target, 1)!!.lookedAfter)
        assertEquals(1, r.landedEarlier)
        for (id in listOf(2L, 3L)) assertEquals(FreeUpState.LEFT to FreeUpWhy.ALREADY_IN_TRASH, store.get(dest.target, id)!!.let { it.state to it.why })
        assertEquals(2, r.alreadyInTrash)
        // Put them back takes it out of Trash by the move that asked for it.
        assertEquals(1, runBlocking { mover().putBack(requests, "m0") }.back)
        assertEquals(false, lib.trashed(1))
    }

    @Test
    fun aTrashLongAfterAnEarlierRequestIsNotTakenAsItsAllowAtTheGate() {
        checked(1L..2L)
        store.put(store.get(dest.target, 1)!!.copy(batch = "m0/0", sentAt = clock.t - 3_600_000)) // declined an hour ago
        lib.trash(1) // the Vault took it now
        val r = move()
        assertEquals(listOf(listOf(2L)), requests.trashCalls)
        assertEquals(FreeUpState.LEFT, stateOf(1))
        assertEquals(FreeUpWhy.ALREADY_IN_TRASH, store.get(dest.target, 1)!!.why)
        assertEquals(0, r.landedEarlier)
        assertEquals(1, r.alreadyInTrash)
    }

    @Test
    fun aVaultTrashSoonAfterADenyIsNotTakenAsItsAllowAtTheGate() {
        checked(1L..2L)
        store.put(store.get(dest.target, 1)!!.copy(batch = "m0/0", sentAt = clock.t - 3 * 60_000)) // declined three minutes ago
        lib.trash(1) // the Vault's request a minute later, inside the late Allow's window
        val r = move(otherTrashAt = { clock.t - 2 * 60_000 })
        assertEquals(listOf(listOf(2L)), requests.trashCalls)
        assertEquals(FreeUpState.LEFT to FreeUpWhy.ALREADY_IN_TRASH, store.get(dest.target, 1)!!.let { it.state to it.why })
        assertEquals(0, r.landedEarlier)
        assertTrue(lib.opens.any { it.first == 1L && it.second }) // read in Trash only to tell a changed one: the checked bytes, not ours
    }

    @Test
    fun aVaultTrashAfterADenyIsNotTakenAsALateAllowAtTheGate() {
        checked(1L..2L)
        store.put(store.get(dest.target, 1)!!.copy(batch = "m0/0", sentAt = clock.t - 3_600_000)) // declined an hour ago
        lib.trash(1) // the Vault's request, half an hour ago, trashed the very bytes that were checked
        val r = move(otherTrashAt = { clock.t - 30 * 60_000 })
        assertEquals(listOf(listOf(2L)), requests.trashCalls)
        assertEquals(FreeUpState.LEFT to FreeUpWhy.ALREADY_IN_TRASH, store.get(dest.target, 1)!!.let { it.state to it.why })
        assertEquals(0, r.landedEarlier)
        assertTrue(lib.opens.any { it.first == 1L && it.second }) // read in Trash only to tell a changed one: the checked bytes, not ours
    }

    @Test
    fun aPhotoThatChangedAndWasAllowedAfterAnotherTrashOfTheAppIsSaidAtTheGateNotLeftAlone() {
        checked(1L..3L)
        val sent = clock.t - 5 * 60_000
        // Its dialog stayed up past the wait; edited in another app, the Vault's request out, then Allow.
        for (id in 1L..2L) store.put(store.get(dest.target, id)!!.copy(batch = "m0/0", sentAt = sent, firstSentAt = sent))
        lib.edit(1, sameSecond = false)
        lib.trash(1)
        lib.trash(2) // the same request's other photo, allowed as checked
        val r = move(otherTrashAt = { clock.t - 3 * 60_000 })
        assertEquals(listOf(listOf(3L)), requests.trashCalls)
        assertEquals(FreeUpState.LEFT to FreeUpWhy.CHANGED_THEN_TRASHED, store.get(dest.target, 1)!!.let { it.state to it.why })
        assertEquals(lib.entries.getValue(1).row.expiresSec, store.get(dest.target, 1)!!.expiresSec)
        assertEquals(FreeUpState.LEFT to FreeUpWhy.ALREADY_IN_TRASH, store.get(dest.target, 2)!!.let { it.state to it.why })
        assertEquals(1 to 1, r.changedThenTrashed to r.alreadyInTrash) // not in "Left alone: already in Trash"
        assertEquals(0, r.landedEarlier + r.putBack + r.changed)
        // Never put back: the trash may be the Vault's.
        assertTrue(requests.restoreCalls.isEmpty())
        assertEquals(true, lib.trashed(1))
    }

    @Test
    fun aLateAllowOfAPhotoThatChangedIsNotTakenAsOursAtTheGateThoughNoOtherTrashOfTheAppWentOutSince() {
        checked(1L..2L)
        val sent = clock.t - FreeUpLimits.LATE_ALLOW_MS - 60_000
        store.put(store.get(dest.target, 1)!!.copy(batch = "m0/0", sentAt = sent, firstSentAt = sent)) // its dialog stayed up past the wait
        lib.edit(1, sameSecond = false)
        lib.trash(1) // Allow, eleven minutes after, of the edited photo
        val r = move(otherTrashAt = { sent - 60_000 })
        assertEquals(listOf(listOf(2L)), requests.trashCalls)
        assertEquals(FreeUpState.LEFT to FreeUpWhy.CHANGED_THEN_TRASHED, store.get(dest.target, 1)!!.let { it.state to it.why })
        assertEquals(0 to 1, r.landedEarlier to r.changedThenTrashed)
        assertTrue(requests.restoreCalls.isEmpty())
    }

    @Test
    fun aSpotCheckedItemSettledBackToCheckedAfterTheConfirmWasBuiltIsNotSent() {
        checked(1L..3L)
        // The confirm is built while item 3, a spot-checked video, still waits on an earlier request's answer.
        store.put(store.get(dest.target, 3)!!.copy(state = FreeUpState.MOVING, readLevel = ReadLevel.SPOT, batch = "m0/0", sentAt = clock.t - 600_000))
        val confirm = FreeUpCounts.summary(store.all(), dest, clock.t, inFull = false)
        assertEquals(setOf(1L, 2L) to 0, confirm.verifiedIds to confirm.verifiedSpot) // so it says each one was read back in full
        // The move's start settles it: no answer came, so it is checked again, as spot-checked.
        FreeUpRecovery(store, lib, running, clock.t - 600_000, clock::now).recover(dest)
        assertEquals(FreeUpState.VERIFIED to ReadLevel.SPOT, store.get(dest.target, 3)!!.let { it.state to it.readLevel })
        val r = move(counted = confirm.verifiedIds)
        assertEquals(listOf(listOf(1L, 2L)), requests.trashCalls)
        assertEquals(1, r.notCounted)
        assertEquals(0, r.notOffered)
        assertEquals(FreeUpState.VERIFIED, stateOf(3))
    }

    @Test
    fun aGroupWithAMemberTheConfirmDidNotCountStaysWhole() {
        checked(1L..3L, group = { if (it == 3L) "" else "pair" })
        val r = move(counted = setOf(1L, 3L))
        assertEquals(listOf(listOf(3L)), requests.trashCalls)
        assertEquals(2, r.notCounted)
    }

    @Test
    fun aPutBackThatMeetsAnEmptyTrashIsFreed() {
        checked(1L..2L)
        val r = move()
        requests.onRestore = { ids -> ids.forEach(lib::delete) } // the Trash screen emptied them at that moment
        assertEquals(0, runBlocking { mover().putBack(requests, r.batch) }.back)
        assertEquals(listOf(FreeUpState.FREED, FreeUpState.FREED), listOf(stateOf(1), stateOf(2)))
        assertTrue(store.get(dest.target, 1)!!.freedAt > 0)
    }

    @Test
    fun withTheOfferedMapALateAllowIsLeftToRecoveryNotMovedAgain() {
        askedBefore(1L..2L, asked = 1)
        lib.trash(1) // the earlier dialog was answered after all; the library read no longer has it, so the rules do not offer it
        val offered = mapOf(2L to 1)
        val r = runBlocking { FreeUpMover(store, lib, copies, running, clock::now, pause = { clock.t += it; yield() }, offered = offered, inFull = false, otherTrashAt = noneSince).move(requests, { false }) {} }
        assertEquals(listOf(listOf(2L)), requests.trashCalls)
        assertEquals(1, r.notOffered)
        assertEquals(0, r.landedEarlier)
        assertEquals(FreeUpState.VERIFIED, stateOf(1))
        // The move's own start (FreeUpService.move settles first) or the next start's recovery checks it in Trash.
        FreeUpRecovery(store, lib, FreeUpRunning(), clock.t, clock::now, otherTrashAt = noneSince).recover(dest)
        assertEquals(FreeUpState.IN_TRASH, stateOf(1))
    }

    @Test
    fun aBigMoveIsPutBackTwoHundredARequestAndADeclineLeavesTheRestForTheNextTry() {
        checked(1L..450L)
        val r = move()
        assertEquals(450, r.moved)
        requests.restoreAnswers = ArrayDeque(listOf(FakeRequests.Answer.ALLOW, FakeRequests.Answer.DENY))
        val first = runBlocking { withTimeout(20_000) { mover().putBack(requests, r.batch) } }
        assertEquals(PutBackResult(back = 200, total = 450, stillInTrash = 250), first)
        assertEquals(listOf(200, 200), requests.restoreCalls.map { it.size }) // the decline stopped it: no third request
        val second = runBlocking { withTimeout(20_000) { mover().putBack(requests, r.batch) } }
        assertEquals(PutBackResult(back = 250, total = 250, stillInTrash = 0), second)
        assertTrue(requests.restoreCalls.all { it.size <= FreeUpLimits.BATCH_SIZE })
        assertTrue((1L..450L).all { lib.trashed(it) == false && stateOf(it) == FreeUpState.PUT_BACK })
    }

    @Test
    fun aPutBackRequestNeverSplitsAPairAndABusyEngineSaysSo() {
        checked(1L..4L, group = { if (it >= 3) "pair" else "" })
        val r = move()
        assertEquals(4, r.moved)
        val small = FreeUpMover(store, lib, copies, running, clock::now, pause = { clock.t += it; yield() }, batchSize = 3, inFull = false)
        requests.restoreAnswers = ArrayDeque(listOf(FakeRequests.Answer.ALLOW, FakeRequests.Answer.DENY))
        assertEquals(PutBackResult(2, 4, 2), runBlocking { small.putBack(requests, r.batch) })
        assertEquals(listOf(listOf(1L, 2L), listOf(3L, 4L)), requests.restoreCalls)
        assertEquals(listOf(true, true), listOf(lib.trashed(3), lib.trashed(4))) // the pair stays together in Trash
        running.tryEnter()
        assertEquals(PutBackResult(0, 0, 0, busy = true), runBlocking { small.putBack(requests, r.batch) })
        running.exit()
    }

    @Test
    fun aPutBackLeavesAPhotoTrashedAgainWhereItIsAndSaysWhatIsGone() {
        checked(1L..4L)
        val r = move()
        assertEquals(4, r.moved)
        lib.trashAgain(2, laterMs = 24 * 3600_000L) // taken out by hand, then moved to the Vault (which trashes it)
        lib.delete(3) // deleted from Trash meanwhile
        lib.restore(4) // already put back by hand
        val back = runBlocking { mover().putBack(requests, r.batch) }
        assertEquals(listOf(listOf(1L)), requests.restoreCalls) // the Vault's photo is never pulled back into the library
        assertEquals(PutBackResult(back = 2, total = 4, stillInTrash = 0, gone = 2), back)
        assertEquals(true, lib.trashed(2))
        assertEquals(FreeUpState.LEFT, stateOf(2))
        assertEquals(FreeUpWhy.PHOTO_CHANGED, store.get(dest.target, 2)!!.why)
        assertEquals(FreeUpState.FREED, stateOf(3))
        assertEquals(FreeUpState.PUT_BACK, stateOf(4))
        // MediaStore that does not answer puts back nothing.
        checked(5L..5L)
        val r2 = move()
        lib.rowsFail = true
        assertEquals(PutBackResult(0, 1, 1), runBlocking { mover().putBack(requests, r2.batch) })
        lib.rowsFail = false
        assertEquals(true, lib.trashed(5))
    }

    @Test
    fun aLateAllowOfAChangedPhotoAtTheGateIsCountedOnceAsPutBack() {
        askedBefore(1L..2L, asked = 1)
        lib.edit(1)
        lib.trash(1) // the earlier request's Allow came late, after the photo changed
        val r = move(otherTrashAt = noneSince)
        assertEquals(1, r.putBack)
        assertEquals(0, r.changed)
    }

    @Test
    fun theRequestTimeIsTakenWhenTheRequestIsReallyOut() {
        checked(1L..1L)
        requests.defaultAnswer = FakeRequests.Answer.NOTHING
        val stampedAt = clock.t
        requests.onAsk = { clock.t += 15 * 60_000L } // the bulk-action lock held it behind another action's dialogs
        move(otherTrashAt = noneSince)
        val r = store.get(dest.target, 1)!!
        assertTrue(r.sentAt >= stampedAt + 15 * 60_000L)
        // An Allow that lands now is that request's, not something else's, though it is long after the first stamp.
        lib.trash(1)
        FreeUpRecovery(store, lib, FreeUpRunning(), clock.t, clock::now, otherTrashAt = noneSince).recover(dest)
        assertEquals(FreeUpState.IN_TRASH, stateOf(1))
    }

    @Test
    fun aPhotoTrashedEarlyInASlowRequestIsStillItsAfterAKill() {
        checked(1L..1L)
        requests.defaultAnswer = FakeRequests.Answer.NOTHING
        val first = clock.t
        requests.onAsk = { clock.t += 40_000L } // media management: 200 renames on a slow card
        move(otherTrashAt = noneSince)
        assertTrue(store.get(dest.target, 1)!!.sentAt >= first + 40_000L)
        // The first rename landed at once, 40 s before the request returned; the process is then killed.
        val later = clock.t
        clock.t = first + 1_000L
        lib.trash(1)
        clock.t = later
        FreeUpRecovery(store, lib, FreeUpRunning(), clock.t, clock::now, otherTrashAt = noneSince).recover(dest)
        assertEquals(FreeUpState.IN_TRASH, stateOf(1)) // its own, checked: not LEFT as something else's
    }

    @Test
    fun aChangedPhotoWhoseTrashRowHasNoSizeStaysWhereItIsAndMakesTheConfirmAsk() {
        checked(1L..2L)
        requests.trashAnswers = ArrayDeque(listOf(FakeRequests.Answer.NOTHING))
        move(otherTrashAt = noneSince)
        listOf(1L, 2L).forEach {
            lib.edit(it)
            lib.trash(it)
        }
        FreeUpRecovery(store, lib, FreeUpRunning(), clock.t, otherTrashAt = noneSince).recover(dest)
        assertTrue(store.get(dest.target, 1)!!.isChangedLeft && store.get(dest.target, 2)!!.isChangedLeft)
        lib.sizeless += 1L // whether it is still in the trash Free up space saw cannot be told
        assertEquals(listOf(2L), mover(otherTrashAt = noneSince).changedInTrash().map { it.mediaId })
        assertTrue(runBlocking { mover(otherTrashAt = noneSince).putBackChangedAtStart(requests) })
        assertEquals(listOf(listOf(2L)), requests.restoreCalls) // never pulled out of Trash on a doubt
        assertEquals(true, lib.trashed(1))
        // At delete time it makes the note unknown, so the confirm asks whatever the setting says.
        val asked = store.all().filter { it.mediaId == 1L }
        assertTrue(FreeUpCounts.trashNote(asked, listOf(1L), dest, rows = lib.rows(asked.map { it.ref }))!!.unknown)
    }

    @Test
    fun theStartUpPutBackRanOnceItsRequestWentOutOrNoneIsLeft() {
        fun changedInTrash(id: Long) {
            checked(id..id)
            requests.trashAnswers = ArrayDeque(listOf(FakeRequests.Answer.NOTHING))
            move(otherTrashAt = noneSince)
            lib.edit(id)
            lib.trash(id)
            FreeUpRecovery(store, lib, FreeUpRunning(), clock.t, otherTrashAt = noneSince).recover(dest)
            assertTrue(store.get(dest.target, id)!!.isChangedLeft)
        }
        changedInTrash(1)
        var sent = 0
        fun putBack() = runBlocking { mover(otherTrashAt = noneSince).putBackChangedAtStart(requests) { sent++ } }
        running.tryEnter()
        assertFalse(putBack()) // a check held the engine: not run
        running.exit()
        lib.rowsFail = true
        assertFalse(putBack()) // MediaStore could not be read: nothing was looked at, so it did not run
        lib.rowsFail = false
        requests.restoreAnswers = ArrayDeque(listOf(FakeRequests.Answer.UNASKED))
        assertFalse(putBack()) // Android could not show it
        assertEquals(0, sent)
        requests.restoreAnswers = ArrayDeque(listOf(FakeRequests.Answer.NOTHING))
        assertTrue(putBack()) // out, no answer yet: it was asked, so not again in this process
        assertEquals(1, sent)
        requests.restoreAnswers = ArrayDeque(listOf(FakeRequests.Answer.DENY))
        assertTrue(putBack()) // declined
        assertEquals(true, lib.trashed(1))
        assertTrue(putBack()) // allowed
        assertEquals(false, lib.trashed(1))
        assertEquals(3, sent)
        assertTrue(putBack()) // nothing left
        assertEquals(3, sent)
    }

    @Test
    fun anAnswerToAnotherDialogWhileTheMoveWentOutIsNotItsAnswer() {
        checked(1L..1L)
        requests.otherAnswerWhileSent = true // another action's dialog, answered while this request waited behind it
        requests.defaultAnswer = FakeRequests.Answer.NOTHING
        assertEquals(MoveEnd.NO_ANSWER, move().end) // not "declined": its own dialog is still up
        assertEquals(FreeUpState.MOVING, stateOf(1))
    }

    @Test
    fun anAnswerToAnotherDialogWhileThePutBackWentOutIsNotItsAnswer() {
        checked(1L..1L)
        val r = move()
        requests.otherAnswerWhileSent = true
        requests.restoreAnswers = ArrayDeque(listOf(FakeRequests.Answer.NOTHING))
        val from = clock.t
        assertEquals(PutBackResult(0, 1, 1), runBlocking { withTimeout(20_000) { mover().putBack(requests, r.batch) } })
        assertTrue(clock.t - from >= TrashWait.TIMEOUT_MS) // it waited for its own answer
    }

    @Test
    fun putThemBackGoesOnWhenThePhoneHasNoRoomToWriteTheList() {
        checked(1L..3L)
        val r = move()
        lib.trashAgain(3) // taken out and trashed again: settled before the request, and that write fails
        val journal = File(store.dir, FreeUpStore.JOURNAL)
        journal.delete()
        assertTrue(journal.mkdirs()) // every write of the list now fails, as on a full disk
        val back = runBlocking { withTimeout(20_000) { mover().putBack(requests, r.batch) } }
        assertEquals(listOf(listOf(1L, 2L)), requests.restoreCalls)
        assertEquals(listOf(false, false), listOf(lib.trashed(1), lib.trashed(2)))
        assertEquals(PutBackResult(2, 3, 0, gone = 1), back)
    }

    @Test
    fun aLateAllowOfAChangedPhotoThatIsNotPutBackIsCountedAsChanged() {
        askedBefore(1L..2L, asked = 1)
        lib.edit(1)
        lib.trash(1) // the earlier request's Allow came late, after the photo changed
        requests.restoreAnswers = ArrayDeque(listOf(FakeRequests.Answer.DENY))
        val r = move(otherTrashAt = noneSince)
        assertEquals(0, r.putBack)
        assertEquals(1, r.changed) // still in Trash with no checked copy: the screen says so
        assertTrue(store.get(dest.target, 1)!!.isChangedLeft)
    }

    @Test
    fun aChangedPhotoWhoseRestoreIsDeclinedAfterTheMoveIsCountedAsChanged() {
        checked(1L..2L)
        requests.onAsk = { lib.editSilently(1) } // written while the dialog was up: its bytes in Trash are not the checked ones
        requests.restoreAnswers = ArrayDeque(listOf(FakeRequests.Answer.DENY))
        val r = move()
        assertEquals(1, r.moved)
        assertEquals(0, r.putBack)
        assertEquals(1, r.changed)
        assertTrue(store.get(dest.target, 1)!!.isChangedLeft)
    }
}

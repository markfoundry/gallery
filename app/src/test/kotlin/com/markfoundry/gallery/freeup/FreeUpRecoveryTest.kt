package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.Fingerprint
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Every kill point of design 3.3, settled by recovery from the fake library: nothing is believed that MediaStore and the bytes do
 * not say, and recovery sends no request.
 */
class FreeUpRecoveryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val clock = FakeClock()
    private val lib = FakeLibrary(clock)
    private val dest = FakeCopies.DEST
    private val store by lazy { storeIn(tmp.root) }
    private val running = FreeUpRunning()

    private fun recovery(startMs: Long = clock.t) = FreeUpRecovery(store, lib, running, startMs, clock::now)

    /** The record a check makes of [id], in [state]: the bytes as they are in the fake library now. */
    private fun recordOf(id: Long, state: FreeUpState): FreeUpRecord {
        val e = lib.entries.getValue(id)
        val print = Fingerprint.of(e.bytes.inputStream())
        return FreeUpRecord(
            dest.target, dest.stamp, id, "DCIM/Camera/${e.item.name}", e.item.name, "DCIM/Camera/", "image/jpeg", false, false,
            e.row.sizeBytes, e.row.modifiedSec * 1000, e.row.generation, print.sha256, "2025/11/${e.item.name}", false, e.item.takenMs, "",
            state, verifiedAt = clock.t - 1000, batch = if (state == FreeUpState.MOVING) "m1/0" else "",
            sentAt = if (state == FreeUpState.CHECKING || state == FreeUpState.VERIFIED) 0 else clock.t - 500,
        )
    }

    private fun stateOf(id: Long) = store.get(dest.target, id)?.state

    @Test
    fun midCheckTheItemIsACandidateAgain() {
        lib.add(1)
        store.put(recordOf(1, FreeUpState.CHECKING))
        assertEquals(1, recovery().recover(dest).backToCandidate)
        assertNull(stateOf(1))
    }

    @Test
    fun afterVerifiedItWaitsUntilItsTimeRunsOutOrTheDestinationChanges() {
        lib.add(1)
        lib.add(2)
        lib.add(3)
        store.put(listOf(recordOf(1, FreeUpState.VERIFIED), recordOf(2, FreeUpState.VERIFIED).copy(verifiedAt = clock.t - FreeUpLimits.VALID_MS - 1), recordOf(3, FreeUpState.VERIFIED)))
        recovery().recover(dest)
        assertEquals(FreeUpState.VERIFIED, stateOf(1))
        assertNull(stateOf(2))
        recovery().recover(dest.copy(stamp = "vol:other"))
        assertNull(stateOf(1))
        assertNull(stateOf(3))
    }

    @Test
    fun movingWrittenButNotSentWaitsTheTwoMinutesThenIsVerifiedAgain() {
        lib.add(1)
        store.put(recordOf(1, FreeUpState.MOVING))
        val r = recovery(startMs = clock.t)
        assertEquals(1, r.recover(dest).stillMoving)
        assertEquals(FreeUpState.MOVING, stateOf(1))
        clock.t += com.markfoundry.gallery.convert.TrashWait.TIMEOUT_MS
        assertEquals(1, r.recover(dest).backToVerified)
        assertEquals(FreeUpState.VERIFIED, stateOf(1))
        // The request may still be answered: its batch and time stay, so a late Allow is checked in Trash.
        assertEquals("m1/0", store.get(dest.target, 1)!!.batch)
        assertTrue(store.get(dest.target, 1)!!.askedOnce)
    }

    @Test
    fun aDialogAnsweredAfterTheKillLandsInTrashAndIsCheckedThere() {
        lib.add(1)
        store.put(recordOf(1, FreeUpState.MOVING))
        lib.trash(1) // Allow, after the process died
        val out = recovery().recover(dest)
        assertEquals(1, out.inTrash)
        val r = store.get(dest.target, 1)!!
        assertEquals(FreeUpState.IN_TRASH, r.state)
        assertTrue(r.expiresSec > 0)
        assertEquals(listOf(1L to true), lib.opens) // its bytes were read again, in Trash
    }

    @Test
    fun aFileEditedWhileTheDialogWasUpIsNotOurs() {
        lib.add(1)
        store.put(recordOf(1, FreeUpState.MOVING))
        lib.edit(1)
        lib.trash(1)
        assertEquals(1, recovery().recover(dest).changedWhileMoved)
        assertEquals(FreeUpState.LEFT, stateOf(1))
        assertEquals(FreeUpWhy.CHANGED_WHILE_MOVED, store.get(dest.target, 1)!!.why)
    }

    @Test
    fun withoutReadingTrashTheRowValuesDecide() {
        lib.trashReadable = false
        lib.add(1)
        lib.add(2)
        store.put(listOf(recordOf(1, FreeUpState.MOVING), recordOf(2, FreeUpState.MOVING)))
        lib.trash(1)
        lib.edit(2, sameSecond = false)
        lib.trash(2)
        recovery().recover(dest)
        assertEquals(FreeUpState.IN_TRASH, stateOf(1))
        assertEquals(FreeUpState.LEFT, stateOf(2))
    }

    @Test
    fun movingWhoseRowWentWasDeletedBySomethingElse() {
        lib.add(1)
        store.put(recordOf(1, FreeUpState.MOVING))
        lib.delete(1)
        recovery().recover(dest)
        assertEquals(FreeUpState.LEFT, stateOf(1))
        assertEquals(FreeUpWhy.GONE, store.get(dest.target, 1)!!.why)
    }

    @Test
    fun inTrashIsFreedWhenEmptiedAndPutBackWhenRestored() {
        lib.add(1)
        lib.add(2)
        lib.add(3)
        listOf(1L, 2L, 3L).forEach(lib::trash)
        store.put(listOf(recordOf(1, FreeUpState.IN_TRASH), recordOf(2, FreeUpState.IN_TRASH), recordOf(3, FreeUpState.IN_TRASH)))
        lib.delete(1) // the Trash screen emptied it, or Android after 30 days
        lib.restore(2) // the user took it back
        val out = recovery().recover(dest)
        assertEquals(1, out.freed)
        assertEquals(1, out.takenBack)
        assertEquals(FreeUpState.FREED, stateOf(1))
        assertTrue(store.get(dest.target, 1)!!.freedAt > 0)
        assertEquals(FreeUpState.PUT_BACK, stateOf(2))
        assertEquals(FreeUpState.IN_TRASH, stateOf(3))
        assertTrue(lib.opens.isEmpty())
    }

    @Test
    fun emptyingIsSettledFromWhatMediaStoreHas() {
        lib.add(1)
        lib.add(2)
        lib.add(3)
        lib.trash(2)
        store.put(listOf(recordOf(1, FreeUpState.EMPTYING), recordOf(2, FreeUpState.EMPTYING), recordOf(3, FreeUpState.EMPTYING)))
        lib.delete(1)
        recovery().recover(dest)
        assertEquals(FreeUpState.FREED, stateOf(1))
        assertEquals(FreeUpState.IN_TRASH, stateOf(2))
        assertEquals(FreeUpState.PUT_BACK, stateOf(3))
    }

    @Test
    fun aMediaStoreThatDoesNotAnswerChangesNothing() {
        lib.add(1)
        lib.add(2)
        lib.trash(2)
        store.put(listOf(recordOf(1, FreeUpState.MOVING), recordOf(2, FreeUpState.IN_TRASH)))
        lib.rowsFail = true
        clock.t += 10 * 60_000
        val out = recovery(startMs = clock.t - 10 * 60_000).recover(dest)
        assertEquals(2, out.unread)
        assertEquals(FreeUpState.MOVING, stateOf(1))
        assertEquals(FreeUpState.IN_TRASH, stateOf(2))
    }

    @Test
    fun recoveryWaitsForARunningJob() {
        lib.add(1)
        store.put(recordOf(1, FreeUpState.CHECKING))
        running.tryEnter()
        assertTrue(recovery().recover(dest).busy)
        assertEquals(FreeUpState.CHECKING, stateOf(1))
    }

    /**
     * A move's journal cut at every line boundary and at a byte inside each line, with the library in each state it can be in at
     * that moment: recovery never counts an item as in Trash that MediaStore does not have there, and never leaves a check behind.
     */
    @Test
    fun aJournalCutAnywhereInAMoveIsSettledRight() {
        lib.add(1)
        val journal = File(store.dir, FreeUpStore.JOURNAL)
        store.put(recordOf(1, FreeUpState.CHECKING))
        store.put(recordOf(1, FreeUpState.VERIFIED))
        store.put(recordOf(1, FreeUpState.MOVING))
        val full = journal.readBytes()
        val ends = full.indices.filter { full[it] == '\n'.code.toByte() }.map { it + 1 }
        val cuts = (listOf(0) + ends + ends.map { it - 7 }).filter { it in 0..full.size }.distinct().sorted()
        for (cut in cuts) {
            for (where in listOf("library", "trash", "gone")) {
                lib.entries.clear()
                lib.opens.clear()
                lib.add(1)
                when (where) {
                    "trash" -> lib.trash(1)
                    "gone" -> lib.delete(1)
                }
                journal.writeBytes(full.copyOf(cut))
                val s = storeIn(tmp.root)
                val lines = ends.count { it <= cut }
                FreeUpRecovery(s, lib, FreeUpRunning(), clock.t - 10 * 60_000, clock::now).recover(dest)
                val state = s.get(dest.target, 1)?.state
                val expected = when {
                    lines <= 1 -> null // a check that never ended: a candidate again
                    lines == 2 -> FreeUpState.VERIFIED // the move was never written, so never asked
                    where == "trash" -> FreeUpState.IN_TRASH
                    where == "gone" -> FreeUpState.LEFT
                    else -> FreeUpState.VERIFIED
                }
                assertEquals("cut at $cut ($lines lines), item in $where", expected, state)
                if (where != "trash") assertTrue(state != FreeUpState.IN_TRASH)
            }
        }
    }

    /** A move whose answer was not seen was put back to checked; the request was still up and Allow came later. */
    private fun revertedAfterAsking(id: Long) = recordOf(id, FreeUpState.VERIFIED).copy(batch = "m1/0", sentAt = clock.t - 500)

    @Test
    fun aLateAllowAfterTheRevertIsCheckedInTrashAndCountsAsMoved() {
        lib.add(1)
        store.put(revertedAfterAsking(1))
        lib.trash(1)
        val out = recovery().recover(dest)
        assertEquals(1, out.inTrash)
        assertEquals(FreeUpState.IN_TRASH, stateOf(1))
        assertEquals(listOf(1L to true), lib.opens) // its bytes were read again, in Trash
    }

    @Test
    fun aLateAllowOfAPhotoChangedWhileItWasAskedIsLeftAndTakenOutOfTrash() {
        lib.add(1)
        store.put(revertedAfterAsking(1))
        lib.edit(1)
        lib.trash(1)
        assertEquals(1, recovery().recover(dest).changedWhileMoved)
        assertEquals(FreeUpWhy.CHANGED_WHILE_MOVED, store.get(dest.target, 1)!!.why)
        // Restoring needs no drive: it works with the destination forgotten.
        val requests = FakeRequests(lib)
        val back = runBlocking { FreeUpMover(store, lib, NoDrive, running, clock::now, pause = { clock.t += it }).putBackChanged(requests) }
        assertEquals(1, back)
        assertEquals(listOf(listOf(1L)), requests.restoreCalls)
        assertEquals(false, lib.trashed(1))
        assertEquals(FreeUpState.PUT_BACK, stateOf(1))
    }

    @Test
    fun aRevertedItemStillInTheLibraryStaysCheckedAndOneNeverAskedIsNotLookedAt() {
        lib.add(1)
        lib.add(2)
        store.put(listOf(revertedAfterAsking(1), recordOf(2, FreeUpState.VERIFIED)))
        lib.trash(2) // trashed by something else; never asked by Free up space
        recovery().recover(dest)
        assertEquals(FreeUpState.VERIFIED, stateOf(1))
        assertEquals(FreeUpState.VERIFIED, stateOf(2))
        assertTrue(lib.opens.isEmpty())
    }

    @Test
    fun theTwoMinutesRunOnTheElapsedClockFromTheLaterOfTheStartAndTheRequest() {
        lib.add(1)
        store.put(recordOf(1, FreeUpState.MOVING))
        var elapsed = 50_000L
        val sent = SentTimes()
        val r = FreeUpRecovery(store, lib, running, elapsed, clock::now, elapsed = { elapsed }, sent = sent)
        // The wall clock jumps ahead an hour (set by hand, or a time zone fix): nothing has waited yet.
        clock.t += 3_600_000
        assertEquals(1, r.recover(dest).stillMoving)
        // This process sent the request a minute after it started: the wait counts from then.
        sent.mark(listOf(store.get(dest.target, 1)!!.storeKey), elapsed + 60_000)
        elapsed += com.markfoundry.gallery.convert.TrashWait.TIMEOUT_MS
        assertEquals(1, r.recover(dest).stillMoving)
        elapsed += 60_000
        assertEquals(1, r.recover(dest).backToVerified)
    }

    @Test
    fun aRowThatIsNotVisibleIsNotTakenAsGone() {
        lib.absenceTells = false // photo access is partial now, or the card it was on is out
        lib.add(1)
        lib.add(2)
        lib.add(3)
        lib.add(4)
        store.put(listOf(recordOf(1, FreeUpState.MOVING), recordOf(2, FreeUpState.IN_TRASH), recordOf(3, FreeUpState.EMPTYING), revertedAfterAsking(4)))
        (1L..4L).forEach(lib::delete)
        clock.t += 10 * 60_000
        val out = recovery(startMs = clock.t - 10 * 60_000).recover(dest)
        assertEquals(3, out.notVisible)
        assertEquals(FreeUpState.MOVING, stateOf(1))
        assertEquals(FreeUpState.IN_TRASH, stateOf(2))
        assertEquals(FreeUpState.EMPTYING, stateOf(3))
        assertEquals(FreeUpState.VERIFIED, stateOf(4))
        assertEquals(0, out.freed)
        // With full access and the volume mounted, the same rows are gone.
        lib.absenceTells = true
        val seen = recovery(startMs = clock.t - 10 * 60_000).recover(dest)
        assertEquals(2, seen.freed)
        assertEquals(FreeUpState.LEFT, stateOf(1))
    }
}

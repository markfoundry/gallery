package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.Fingerprint
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** No other Trash request of the app since any request of these tests: a late Allow can be told from another feature's trash. */
    private val noneSince: () -> Long = { 0L }

    /** [otherTrashAt]: when the app last sent another feature's Trash request; by default, as in the app's own default, just now. */
    private fun recovery(startMs: Long = clock.t, otherTrashAt: () -> Long = { Long.MAX_VALUE }) =
        FreeUpRecovery(store, lib, running, startMs, clock::now, otherTrashAt = otherTrashAt)

    /** The record a check makes of [id], in [state]: the bytes as they are in the fake library now. */
    private fun recordOf(id: Long, state: FreeUpState): FreeUpRecord {
        val e = lib.entries.getValue(id)
        val print = Fingerprint.of(e.bytes.inputStream())
        return FreeUpRecord(
            dest.target, dest.stamp, id, "DCIM/Camera/${e.item.name}", e.item.name, "DCIM/Camera/", "image/jpeg", false, false,
            e.row.sizeBytes, e.row.modifiedSec * 1000, e.row.generation, print.sha256, "2025/11/${e.item.name}", false, e.item.takenMs, "",
            state, verifiedAt = clock.t - 1000, batch = if (state == FreeUpState.MOVING) "m1/0" else "",
            sentAt = if (state == FreeUpState.CHECKING || state == FreeUpState.VERIFIED) 0 else clock.t - 500,
            readLevel = ReadLevel.WHOLE,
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
    fun aMovingPhotoThatChangedOutsideTheTrashIsNoLongerCheckedAndALateAllowIsStillCaught() {
        lib.add(1)
        store.put(recordOf(1, FreeUpState.MOVING))
        lib.edit(1) // edited while the dialog was up (or put back after it changed, the write of that lost)
        clock.t += com.markfoundry.gallery.convert.TrashWait.TIMEOUT_MS
        val r = recovery(startMs = clock.t - com.markfoundry.gallery.convert.TrashWait.TIMEOUT_MS, otherTrashAt = noneSince)
        assertEquals(1, r.recover(dest).changedSinceCheck)
        val after = store.get(dest.target, 1)!!
        assertEquals(FreeUpState.NO_MATCH, after.state) // not "checked": its old hash proves nothing now
        assertEquals(FreeUpWhy.PHOTO_CHANGED, after.why)
        assertTrue(after.askedOnce)
        // The dialog is answered after all: the changed photo in Trash is caught and put back, never left there.
        lib.trash(1)
        assertEquals(1, recovery(otherTrashAt = noneSince).recover(dest).changedWhileMoved)
        assertTrue(store.get(dest.target, 1)!!.isChangedLeft)
    }

    @Test
    fun aDialogAnsweredAfterTheKillLandsInTrashAndIsCheckedThere() {
        lib.add(1)
        store.put(recordOf(1, FreeUpState.MOVING))
        lib.trash(1) // Allow, after the process died
        val out = recovery(otherTrashAt = noneSince).recover(dest)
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
        assertEquals(1, recovery(otherTrashAt = noneSince).recover(dest).changedWhileMoved)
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
        recovery(otherTrashAt = noneSince).recover(dest)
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
                FreeUpRecovery(s, lib, FreeUpRunning(), clock.t - 10 * 60_000, clock::now, otherTrashAt = noneSince).recover(dest)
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
        val out = recovery(otherTrashAt = noneSince).recover(dest)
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
        assertEquals(1, recovery(otherTrashAt = noneSince).recover(dest).changedWhileMoved)
        assertEquals(FreeUpWhy.CHANGED_WHILE_MOVED, store.get(dest.target, 1)!!.why)
        // Restoring needs no drive: it works with the destination forgotten.
        val requests = FakeRequests(lib)
        val back = runBlocking { FreeUpMover(store, lib, NoDrive, running, clock::now, pause = { clock.t += it }, inFull = false, otherTrashAt = noneSince).putBackChanged(requests) }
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

    /** [id] moved to Trash by Free up space a moment ago: the record as the check after the move leaves it. */
    private fun movedToTrash(id: Long): FreeUpRecord {
        lib.add(id)
        lib.trash(id)
        val r = recordOf(id, FreeUpState.IN_TRASH).copy(expiresSec = lib.entries.getValue(id).row.expiresSec)
        store.put(r)
        return r
    }

    @Test
    fun aPhotoPutBackAndTrashedAgainIsNeverOursAgainNorFreed() {
        movedToTrash(1)
        movedToTrash(2)
        movedToTrash(3)
        lib.trashAgain(1) // put back, then moved to Trash again (by the user, this app or another)
        lib.restore(2)
        lib.edit(2, sameSecond = false) // put back, edited and trashed again
        lib.trash(2)
        val out = recovery().recover(dest)
        assertEquals(2, out.left)
        for (id in listOf(1L, 2L)) {
            assertEquals(FreeUpState.LEFT, stateOf(id))
            assertEquals(FreeUpWhy.PHOTO_CHANGED, store.get(dest.target, id)!!.why)
        }
        assertEquals(FreeUpState.IN_TRASH, stateOf(3))
        // Emptied: only what was still ours is freed.
        (1L..3L).forEach(lib::delete)
        recovery().recover(dest)
        assertEquals(listOf(FreeUpState.LEFT, FreeUpState.LEFT, FreeUpState.FREED), (1L..3L).map { stateOf(it) })
    }

    @Test
    fun aTrashLongAfterTheRequestIsSomethingElsesNotALateAllow() {
        lib.add(1)
        lib.add(2)
        store.put(listOf(
            recordOf(1, FreeUpState.VERIFIED).copy(batch = "m1/0", sentAt = clock.t - 3_600_000), // declined an hour ago
            recordOf(2, FreeUpState.MOVING).copy(sentAt = clock.t - 3_600_000), // the process died with it up, an hour ago
        ))
        lib.trash(1) // moved to the Vault now, which trashes it
        lib.trash(2)
        val out = recovery(startMs = clock.t - 10 * 60_000).recover(dest)
        assertEquals(0, out.inTrash)
        for (id in listOf(1L, 2L)) {
            assertEquals(FreeUpState.LEFT, stateOf(id))
            assertEquals(FreeUpWhy.ALREADY_IN_TRASH, store.get(dest.target, id)!!.why)
        }
        assertTrue(lib.opens.isEmpty()) // not even read
    }

    @Test
    fun aDialogAnsweredLongAfterItsRequestLandsTheCheckedBytesInTrashAsOursWithALookAfterToCome() {
        val requests = FakeRequests(lib)
        val bucket = FakeBucketSession.DEST
        lib.add(1)
        lib.add(2)
        val sent = clock.t - FreeUpLimits.LATE_ALLOW_MS - 60_000
        // One request's dialog stayed up past the wait; Allow is tapped now, eleven minutes after it, and no other Trash request of
        // the app went out since (the last one was before it).
        store.put(listOf(
            recordOf(1, FreeUpState.MOVING).copy(target = bucket.target, stamp = bucket.stamp, sentAt = sent, firstSentAt = sent),
            // The same request's other item, checked again once the wait was over (its answer was never seen).
            recordOf(2, FreeUpState.VERIFIED).copy(target = bucket.target, stamp = bucket.stamp, batch = "m1/0", sentAt = sent, firstSentAt = sent),
        ))
        lib.trash(1)
        lib.trash(2)
        val out = recovery(startMs = clock.t - FreeUpLimits.LATE_ALLOW_MS - 120_000, otherTrashAt = { sent - 60_000 }).recover(bucket)
        assertEquals(2, out.inTrash)
        val all = store.all()
        assertEquals(listOf(FreeUpState.IN_TRASH, FreeUpState.IN_TRASH), all.sortedBy { it.mediaId }.map { it.state })
        // Its copy has had no look since it got there: the next session looks, and the screens say so until then.
        assertEquals(listOf(1L, 2L), AfterMoveLook.pending(all).map { it.mediaId }.sorted())
        assertEquals(2, FreeUpCounts.summary(all, bucket, clock.t, inFull = false).inTrash)
        // Trash emptied for one: it is in Freed up, said as not looked at since.
        lib.delete(2)
        recovery().recover(bucket)
        assertEquals(listOf(2L), FreeUpCounts.freed(store.all()).map { it.mediaId })
        assertFalse(store.get(bucket.target, 2)!!.lookedAfter)
        // Put them back takes the other out of Trash, by their move.
        val back = runBlocking { FreeUpMover(store, lib, NoCopies(bucket), running, clock::now, pause = { clock.t += it }, inFull = false).putBack(requests, "m1") }
        assertEquals(1, back.back)
        assertEquals(false, lib.trashed(1))
    }

    @Test
    fun aDenyThenTheVaultTrashingTheSameBytesWithinADayIsNeverClaimedNorRead() {
        lib.add(1)
        lib.add(2)
        val vault = clock.t - 30 * 60_000
        store.put(listOf(
            // Declined an hour ago; the Vault's request went out half an hour ago and trashed the very bytes that were checked.
            recordOf(1, FreeUpState.VERIFIED).copy(batch = "m1/0", sentAt = clock.t - 3_600_000),
            // Asked twenty minutes ago, after the Vault's request, its dialog stayed up and is allowed now: the only one that can be ours.
            recordOf(2, FreeUpState.VERIFIED).copy(batch = "m2/0", sentAt = clock.t - 20 * 60_000),
        ))
        lib.trash(1)
        lib.trash(2)
        val out = recovery(otherTrashAt = { vault }).recover(dest)
        assertEquals(FreeUpState.LEFT to FreeUpWhy.ALREADY_IN_TRASH, store.get(dest.target, 1)!!.let { it.state to it.why })
        assertEquals(FreeUpState.IN_TRASH, stateOf(2))
        assertEquals(1, out.inTrash)
        assertEquals(listOf(2L), lib.opens.map { it.first }.distinct()) // the Vault's was not even read
    }

    @Test
    fun aVaultTrashSoonAfterADenyIsNotTakenAsTheRequestsAllowNorRead() {
        lib.add(1)
        store.put(recordOf(1, FreeUpState.VERIFIED).copy(batch = "m1/0", sentAt = clock.t - 3 * 60_000)) // declined three minutes ago
        lib.trash(1) // the Vault's request a minute later trashed the very bytes that were checked, inside the late Allow's window
        val out = recovery(otherTrashAt = { clock.t - 2 * 60_000 }).recover(dest)
        assertEquals(0, out.inTrash)
        assertEquals(FreeUpState.LEFT to FreeUpWhy.ALREADY_IN_TRASH, store.get(dest.target, 1)!!.let { it.state to it.why })
        assertTrue(lib.opens.isEmpty())
    }

    @Test
    fun aRowOnlyChangeAfterTheRequestDropsTheHashSoNoLaterTrashIsEverClaimed() {
        lib.add(1)
        store.put(recordOf(1, FreeUpState.MOVING).copy(sentAt = clock.t - 3 * 60_000, firstSentAt = clock.t - 3 * 60_000))
        lib.touch(1) // made a favourite while the dialog was up (declined): the bytes are as checked, the row is not
        recovery(startMs = clock.t - 10 * 60_000).recover(dest)
        val changed = store.get(dest.target, 1)!!
        assertEquals(FreeUpState.NO_MATCH to FreeUpWhy.PHOTO_CHANGED, changed.state to changed.why)
        assertEquals("", changed.sha256) // its check proves nothing now
        // Moved to Trash half an hour later by something else, with no other Trash request of the app since: still not ours.
        clock.t += 30 * 60_000
        lib.trash(1)
        val out = recovery(otherTrashAt = { 0L }).recover(dest)
        assertEquals(0, out.inTrash)
        assertEquals(FreeUpState.LEFT to FreeUpWhy.ALREADY_IN_TRASH, store.get(dest.target, 1)!!.let { it.state to it.why })
        assertTrue(lib.opens.isEmpty())
    }

    @Test
    fun aTrashMoreThanADayAfterTheRequestIsNeverClaimedThoughItsBytesAreTheCheckedOnes() {
        lib.add(1)
        store.put(recordOf(1, FreeUpState.VERIFIED).copy(batch = "m1/0", sentAt = clock.t - FreeUpLimits.LATE_CLAIM_MS - 60_000))
        lib.trash(1)
        val out = recovery(otherTrashAt = { 0L }).recover(dest)
        assertEquals(0, out.inTrash)
        assertEquals(FreeUpState.LEFT to FreeUpWhy.ALREADY_IN_TRASH, store.get(dest.target, 1)!!.let { it.state to it.why })
        assertTrue(lib.opens.isEmpty())
    }

    @Test
    fun aLateAllowWhoseBytesCannotBeReadNowIsLeftAsItIs() {
        lib.add(1)
        val asked = recordOf(1, FreeUpState.VERIFIED).copy(batch = "m1/0", sentAt = clock.t - 3_600_000)
        store.put(asked)
        lib.trash(1)
        lib.canReadOriginals = false // photo location access turned off: nothing is known of the bytes now
        val out = recovery(otherTrashAt = { 0L }).recover(dest)
        assertEquals(1, out.unread)
        assertEquals(asked, store.get(dest.target, 1))
        lib.canReadOriginals = true
        assertEquals(1, recovery(otherTrashAt = { 0L }).recover(dest).inTrash)
    }

    @Test
    fun aChangedPhotoTakenOutByHandIsPutBackAndOneTrashedAgainIsNeverRestored() {
        val requests = FakeRequests(lib)
        for (id in 1L..2L) {
            lib.add(id)
            lib.trash(id)
            store.put(recordOf(id, FreeUpState.LEFT).copy(why = FreeUpWhy.CHANGED_WHILE_MOVED, expiresSec = lib.entries.getValue(id).row.expiresSec))
        }
        lib.restore(1) // the user took it back by hand
        lib.trashAgain(2) // taken back, then moved to the Vault (which trashes it)
        val out = recovery().recover(dest)
        assertEquals(FreeUpState.PUT_BACK, stateOf(1))
        assertEquals(1, out.takenBack)
        assertEquals(FreeUpWhy.ALREADY_IN_TRASH, store.get(dest.target, 2)!!.why)
        val mover = FreeUpMover(store, lib, NoDrive, running, clock::now, pause = { clock.t += it }, inFull = false)
        assertTrue(mover.changedInTrash().isEmpty())
        assertEquals(0, runBlocking { mover.putBackChanged(requests) })
        assertTrue(requests.restoreCalls.isEmpty())
        assertEquals(true, lib.trashed(2))
    }

    @Test
    fun onlyRecordsThatCanStillChangeAreLookedUp() {
        (1L..6L).forEach { lib.add(it) }
        store.put(listOf(
            recordOf(1, FreeUpState.PUT_BACK).copy(sentAt = 5),
            recordOf(2, FreeUpState.FREED).copy(sentAt = 5),
            recordOf(3, FreeUpState.LEFT).copy(why = FreeUpWhy.ALREADY_IN_TRASH, sentAt = 5),
            recordOf(4, FreeUpState.IN_TRASH),
            recordOf(5, FreeUpState.VERIFIED).copy(sentAt = 5),
            recordOf(6, FreeUpState.LEFT).copy(why = FreeUpWhy.CHANGED_WHILE_MOVED, sentAt = 5),
        ))
        recovery().recover(dest)
        assertEquals(listOf(listOf(4L, 5L, 6L)), lib.rowsAsked)
        // A changed one deleted from Trash can no longer change: it is not looked up again.
        lib.add(7)
        lib.trash(7)
        store.put(recordOf(7, FreeUpState.LEFT).copy(why = FreeUpWhy.CHANGED_WHILE_MOVED, expiresSec = lib.entries.getValue(7).row.expiresSec))
        lib.delete(7)
        recovery().recover(dest)
        assertTrue(7L in lib.rowsAsked.last())
        assertEquals(FreeUpWhy.GONE, store.get(dest.target, 7)!!.why)
        assertEquals(FreeUpState.LEFT, stateOf(7))
        recovery().recover(dest)
        assertFalse(7L in lib.rowsAsked.last())
    }

    @Test
    fun theStartOffersOnceAProcessAndOnlyWhatItCouldShow() {
        var busy = true
        var changed = 0
        val offers = mutableListOf<Int>()
        var shows = false
        val start = StartUp(settle = { RecoveryOutcome(busy = busy) }, changedInTrash = { changed })
        changed = 2
        assertEquals(0, start.run { offers += it; true }) // another job holds the engine: nothing looked at, nothing used up
        busy = false
        changed = 0
        assertEquals(0, start.run { offers += it; true }) // nothing to offer: nothing used up
        changed = 2
        assertEquals(0, start.run { offers += it; shows }) // no snackbar to show it in: not used up either
        shows = true
        assertEquals(2, start.run { offers += it; shows })
        assertEquals(0, start.run { offers += it; shows }) // once a process
        assertEquals(listOf(2, 2), offers)
    }

    @Test
    fun theStartOffersAgainWhenItsPutBackDidNotRunOrTheScreenClosedFirst() = runBlocking {
        val start = StartUp(settle = { RecoveryOutcome() }, changedInTrash = { 2 })
        val offers = mutableListOf<Int>()
        fun shown(n: Int): Boolean { offers += n; return true }
        assertEquals(2, start.run(::shown))
        start.putBackAfter(0) { false } // the engine was held, or Android could not ask
        assertEquals(2, start.run(::shown)) // so the next start offers again
        // The screen closed during the line: the put back never ran.
        var ran = false
        val waiting = launch { start.putBackAfter(60_000) { ran = true; true } }
        yield()
        waiting.cancel()
        waiting.join()
        assertFalse(ran)
        assertEquals(2, start.run(::shown))
        // It ran: used up for this process.
        start.putBackAfter(0) { true }
        assertEquals(0, start.run(::shown))
        assertEquals(listOf(2, 2, 2), offers)
    }

    @Test
    fun aPutBackLaunchedFromAScreenAlreadyClosedGivesTheOfferBackAndOneSentKeepsIt() = runBlocking {
        val start = StartUp(settle = { RecoveryOutcome() }, changedInTrash = { 2 })
        val shown: (Int) -> Boolean = { true }
        assertEquals(2, start.run(shown))
        // The shell closed after the line and before the launch, with no moment between (Back, a recreated screen).
        var ran = false
        val gone = CoroutineScope(Job()).apply { cancel() }
        start.launchPutBack(gone, 60_000) { ran = true; true }.join()
        assertFalse(ran)
        assertEquals(2, start.run(shown)) // the offer came back: the next start offers again
        // With no delay at all too: a delay of 0 returns at once even when cancelled.
        start.launchPutBack(gone, 0) { ran = true; true }.join()
        assertFalse(ran)
        assertEquals(2, start.run(shown))
        // Its Restore request went out, then the screen closed (a Deny, then Back): used up, no second dialog at the next start.
        val out = CompletableDeferred<Unit>()
        val scope = CoroutineScope(Job())
        val waiting = start.launchPutBack(scope, 0) { sent ->
            sent()
            out.complete(Unit)
            awaitCancellation()
        }
        out.await()
        scope.cancel()
        waiting.join()
        assertEquals(0, start.run(shown))
    }
}

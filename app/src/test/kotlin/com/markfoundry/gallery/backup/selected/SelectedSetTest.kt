package com.markfoundry.gallery.backup.selected

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The set a "Back up" of a selection waits in ([SelectedSet]) and the file that keeps it past the process ([FileSelectedStore]). */
class SelectedSetTest {
    @get:Rule val tmp = TemporaryFolder()

    private val drive = "saf:drive"
    private val other = "saf:other"

    private fun item(id: Long) = SelectedItem(id, "DCIM/Camera/IMG_$id.jpg", 100 + id, 1_700_000_000_000L + id)

    private fun request(id: String, n: Int, target: String = drive, already: Int = 0, mobileData: Boolean = false) = SelectedRequest(id, target, n, already, mobileData, 1_800_000_000_000L)

    private fun file(): File = File(tmp.root, "selected.log")

    private fun stored(file: File = file()) = FileSelectedStore(file)

    @Test
    fun anItemLeavesTheSetWhenItIsDoneAndTheRequestCountsIt() {
        val store = stored()
        store.add(request("r1", 3, already = 2), listOf(item(1), item(2), item(3)))
        store.done(drive, listOf(2L))
        val p = store.set.value.progress("r1")!!
        assertEquals(listOf(1L, 3L), store.set.value.rows.map { it.item.mediaId })
        assertEquals(1, p.done)
        assertEquals(2, p.pending)
        assertEquals(2, p.request.already)
        assertFalse(p.finished)
        assertEquals(SelectedOutcome.Done, p.outcomeOf(2))
        assertEquals(SelectedOutcome.Pending, p.outcomeOf(1))
    }

    @Test
    fun aFailedItemStaysWithItsReasonUntilRetryMakesItPendingAgain() {
        val store = stored()
        store.add(request("r1", 2), listOf(item(1), item(2)))
        store.done(drive, listOf(1L))
        store.failed(drive, 2, SelectedFailure.NOT_COPIED)
        val p = store.set.value.progress("r1")!!
        assertTrue("every item has an ending", p.finished)
        assertEquals(mapOf(2L to SelectedFailure.NOT_COPIED), p.failed)
        assertEquals(SelectedOutcome.Failed(SelectedFailure.NOT_COPIED), p.outcomeOf(2))
        store.retry(drive)
        val again = store.set.value.progress("r1")!!
        assertFalse(again.finished)
        assertEquals(1, again.pending)
        assertTrue(again.failed.isEmpty())
    }

    @Test
    fun theSetIsReadBackAfterTheProcessDied() {
        val f = file()
        stored(f).apply {
            add(request("r1", 3, mobileData = true), listOf(item(1), item(2), item(3)))
            done(drive, listOf(1L))
            failed(drive, 3, SelectedFailure.TOO_BIG)
        }
        val back = stored(f).set.value
        assertEquals(listOf(request("r1", 3, mobileData = true)), back.requests)
        assertEquals(listOf(SelectedRow("r1", item(2)), SelectedRow("r1", item(3), SelectedFailure.TOO_BIG)), back.rows)
    }

    @Test
    fun aLineCutShortByAKillIsPassedOverAndTheRestIsKept() {
        val f = file()
        stored(f).add(request("r1", 2), listOf(item(1), item(2)))
        f.appendText("{\"e\":\"done\",\"target\":\"saf:dr")
        val back = stored(f)
        assertEquals(2, back.set.value.rows.size)
        // The next event is written on a line of its own, not after the torn one.
        back.done(drive, listOf(1L))
        assertEquals(listOf(2L), stored(f).set.value.rows.map { it.item.mediaId })
    }

    @Test
    fun theSameItemInTwoRequestsIsDoneForBoth() {
        val store = stored()
        store.add(request("r1", 2), listOf(item(1), item(2)))
        store.add(request("r2", 2), listOf(item(2), item(3)))
        assertEquals(listOf(1L, 2L, 3L), store.set.value.pendingIds(drive, mobileDataOnly = false))
        store.done(drive, listOf(2L))
        assertEquals(1, store.set.value.progress("r1")!!.done)
        assertEquals(1, store.set.value.progress("r2")!!.done)
    }

    @Test
    fun onMobileDataOnlyTheRequestsThatWereAllowedItAreTaken() {
        val store = stored()
        store.add(request("r1", 1), listOf(item(1)))
        store.add(request("r2", 2, mobileData = true), listOf(item(2), item(3)))
        assertEquals(listOf(2L, 3L), store.set.value.pendingIds(drive, mobileDataOnly = true))
        assertEquals(listOf(1L, 2L, 3L), store.set.value.pendingIds(drive, mobileDataOnly = false))
    }

    @Test
    fun aSetTheUserStoppedWaitsForHimAndAnyOtherThatWaitsWithoutWorkGoesOnWhenTheAppOpens() {
        val f = file()
        val store = stored(f)
        store.add(request("r1", 2), listOf(item(1), item(2)))
        // A kill came after the request was written and before its work was queued: the app starts it again when it opens.
        assertTrue(store.set.value.resumesOnOpen(drive, workActive = false))
        assertFalse("not while its work is queued or running", store.set.value.resumesOnOpen(drive, workActive = true))
        assertFalse("nor for another destination", store.set.value.resumesOnOpen(other, workActive = false))
        store.stop(drive)
        assertFalse("Stop is kept: nothing starts by itself", store.set.value.resumesOnOpen(drive, workActive = false))
        assertFalse("after a restart of the process too", stored(f).set.value.resumesOnOpen(drive, workActive = false))
        store.release(drive)
        assertTrue(store.set.value.resumesOnOpen(drive, workActive = false))
        assertTrue(stored(f).set.value.resumesOnOpen(drive, workActive = false))
    }

    @Test
    fun aNewSelectionOrRetryLetsAStoppedSetGoOnAndAStopWithNothingWaitingIsNotKept() {
        val store = stored()
        store.stop(drive)
        assertTrue("nothing waits: nothing to hold", store.set.value.held.isEmpty())
        store.add(request("r1", 1), listOf(item(1)))
        store.stop(drive)
        store.add(request("r2", 1), listOf(item(2)))
        assertTrue(store.set.value.resumesOnOpen(drive, workActive = false))
        store.stop(drive)
        store.failed(drive, 1, SelectedFailure.NOT_COPIED)
        store.retry(drive)
        assertTrue(store.set.value.held.isEmpty())
        store.stop(drive)
        store.done(drive, listOf(1L, 2L))
        assertFalse("nothing waits any more", store.set.value.resumesOnOpen(drive, workActive = false))
    }

    @Test
    fun aStoppedSetIsStillStoppedAfterTheFileWasWrittenSmallAgain() {
        val f = file()
        val store = FileSelectedStore(f, compactEvery = 3)
        store.add(request("r1", 6), (1L..6L).map(::item))
        store.stop(drive)
        for (i in 1L..4L) store.done(drive, listOf(i))
        assertEquals(setOf(drive), stored(f).set.value.held)
        assertEquals(store.set.value, stored(f).set.value)
    }

    @Test
    fun aFileSentToABucketIsNotDoneUntilTheIndexListsItAndThatIsKeptPastTheProcess() {
        val f = file()
        val store = FileSelectedStore(f, compactEvery = 4)
        store.add(request("r1", 3), listOf(item(1), item(2), item(3)))
        store.uploaded(drive, listOf(1L, 2L))
        val p = store.set.value.progress("r1")!!
        assertEquals(setOf(1L, 2L), p.notListed)
        assertEquals(0, p.done)
        assertEquals(1, p.pending)
        assertTrue(p.flushFailed)
        assertEquals(SelectedOutcome.NotListed, p.outcomeOf(1))
        assertEquals("a run still takes them, to ask the index again", listOf(1L, 2L, 3L), store.set.value.pendingIds(drive, mobileDataOnly = false))
        store.done(drive, listOf(3L))
        store.stop(drive)
        store.release(drive)
        assertEquals("after the file was written small again too", store.set.value, stored(f).set.value)
        assertTrue(stored(f).set.value.progress("r1")!!.flushFailed)
        assertTrue("what is not listed is started again when the app opens", store.set.value.resumesOnOpen(drive, workActive = false))
        store.listed(drive)
        val done = store.set.value.progress("r1")!!
        assertFalse(done.flushFailed)
        assertEquals(3, done.done)
        assertEquals(SelectedOutcome.Done, done.outcomeOf(1))
        assertTrue(stored(f).set.value.rows.isEmpty())
    }

    @Test
    fun forgetRemovesWhatIsNotBackedUpAndKeepsNothingOfTheRequest() {
        val f = file()
        val store = stored(f)
        store.add(request("r1", 2), listOf(item(1), item(2)))
        store.failed(drive, 1, SelectedFailure.GONE)
        store.forget(drive)
        assertTrue(store.set.value.rows.isEmpty())
        assertNull(store.set.value.progress("r1"))
        assertTrue(stored(f).set.value.requests.isEmpty())
    }

    @Test
    fun aSetForAnotherDestinationIsDroppedAndThisOnesStays() {
        val store = stored()
        store.add(request("r1", 1, target = other), listOf(item(1)))
        store.add(request("r2", 1), listOf(item(2)))
        store.keepOnly(drive)
        assertEquals(listOf("r2"), store.set.value.requests.map { it.id })
        assertEquals(listOf(2L), store.set.value.rows.map { it.item.mediaId })
    }

    @Test
    fun aFinishedRequestIsStillKnownAndOnlyTheNewestFewAreKept() {
        val store = stored()
        for (i in 1..SelectedSet.KEEP_FINISHED + 3) {
            store.add(request("r$i", 1).copy(atMs = i.toLong()), listOf(item(i.toLong())))
            store.done(drive, listOf(i.toLong()))
        }
        val set = store.set.value
        assertEquals(SelectedSet.KEEP_FINISHED, set.requests.size)
        assertNull(set.progress("r1"))
        assertTrue(set.progress("r${SelectedSet.KEEP_FINISHED + 3}")!!.finished)
    }

    @Test
    fun theFileIsWrittenSmallAgainOnceItHasGrownAndReadsTheSame() {
        val f = file()
        val store = FileSelectedStore(f, compactEvery = 5)
        store.add(request("r1", 40), (1L..40L).map(::item))
        for (i in 1L..30L) store.done(drive, listOf(i))
        assertTrue("thirty one-line events were folded away", f.readLines().size <= 6)
        assertEquals(store.set.value, stored(f).set.value)
        assertEquals(10, stored(f).set.value.progress("r1")!!.pending)
        assertFalse("no half-written copy is left behind", File(f.path + ".new").exists())
    }

    @Test
    fun aFileThatCannotBeWrittenRefusesTheRequestAndKeepsNothingOfIt() {
        val dir = File(tmp.root, "gone")
        val store = FileSelectedStore(File(dir, "selected.log"))
        dir.writeText("a file where the folder should be")
        assertFalse(store.add(request("r1", 1), listOf(item(1))))
        assertTrue(store.set.value.requests.isEmpty())
    }
}

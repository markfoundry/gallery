package com.markfoundry.gallery.backup.selected

import com.markfoundry.sealedbucket.domain.BackupRecord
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
        assertEquals(SelectedOutcome.Done(null), p.outcomeOf(2))
        assertEquals(SelectedOutcome.Pending, p.outcomeOf(1))
    }

    private fun copyOf(id: Long) = item(id).let { BackupRecord(it.key, it.sizeBytes, it.modifiedMs, "2026/12/IMG_$id.jpg", 1_800_000_000_500L + id) }

    @Test
    fun anIdThatWasNeverPutIntoTheRequestIsNotInItWhateverTheRequestsState() {
        val f = file()
        val store = FileSelectedStore(f, compactEvery = 4)
        store.add(request("r1", 3, already = 2), listOf(item(1), item(2), item(3)))
        store.add(request("r2", 1), listOf(item(7)))
        fun check(set: SelectedSet, state: String) {
            val p = set.progress("r1")!!
            assertEquals(state, setOf(1L, 2L, 3L), p.request.members)
            for (stranger in listOf(999L, 0L, -21L, 4L)) assertEquals("$state, id $stranger", SelectedOutcome.NotInRequest, p.outcomeOf(stranger))
            assertEquals("$state: a file of another request", SelectedOutcome.NotInRequest, p.outcomeOf(7))
            assertEquals(SelectedOutcome.NotInRequest, set.progress("r2")!!.outcomeOf(1))
        }
        check(store.set.value, "while all wait")
        check(stored(f).set.value, "read back")
        store.done(drive, listOf(1L))
        store.failed(drive, 2, SelectedFailure.GONE)
        check(store.set.value, "part done")
        store.done(drive, listOf(3L, 7L))
        store.retry(drive)
        store.done(drive, listOf(2L))
        assertTrue("the file was written small again meanwhile", f.readLines().size <= 5)
        check(store.set.value, "finished")
        check(stored(f).set.value, "finished, read back from the small file")
        assertTrue(stored(f).set.value.progress("r1")!!.finished)
        for (id in 1L..3L) assertTrue(stored(f).set.value.progress("r1")!!.outcomeOf(id) is SelectedOutcome.Done)
    }

    @Test
    fun doneCarriesTheLedgerRowOfTheCopyAndItIsKeptPastTheProcessAndTheSmallFile() {
        val f = file()
        val store = FileSelectedStore(f, compactEvery = 6)
        store.add(request("r1", 3), listOf(item(1), item(2), item(3)))
        store.copied(drive, 1, copyOf(1))
        store.done(drive, listOf(1L))
        assertEquals(SelectedOutcome.Done(copyOf(1)), store.set.value.progress("r1")!!.outcomeOf(1))
        assertEquals(SelectedOutcome.Done(copyOf(1)), stored(f).set.value.progress("r1")!!.outcomeOf(1))
        // A file that is copied and not done yet (a bucket's, not listed) is not done because its row is known.
        store.copied(drive, 2, copyOf(2))
        store.uploaded(drive, listOf(2L))
        store.asked(drive)
        assertEquals(SelectedOutcome.NotListed, store.set.value.progress("r1")!!.outcomeOf(2))
        assertEquals(SelectedOutcome.Pending, store.set.value.progress("r1")!!.outcomeOf(3))
        store.listed(drive)
        // A later copy of a file that is done in this request (edited and sent again by another) does not replace the row it was done on.
        store.copied(drive, 2, copyOf(2).copy(sizeBytes = 9_999, atMs = 1_800_000_009_000L))
        val newer = copyOf(2)
        store.done(drive, listOf(3L))
        assertTrue("the file was written small again", f.readLines().size <= 6)
        val back = stored(f).set.value
        assertEquals(store.set.value, back)
        assertEquals(SelectedOutcome.Done(copyOf(1)), back.progress("r1")!!.outcomeOf(1))
        assertEquals(SelectedOutcome.Done(newer), back.progress("r1")!!.outcomeOf(2))
        assertEquals("done without a row kept: the ledger is asked", SelectedOutcome.Done(null), back.progress("r1")!!.outcomeOf(3))
        assertEquals("a row for a file that is not of the request is not kept", emptyMap<Long, BackupRecord>(), store.apply { copied(drive, 999, copyOf(9)) }.set.value.progress("r1")!!.request.copies.filterKeys { it == 999L })
        assertEquals("nor one for another destination", copyOf(1), store.apply { copied(other, 1, copyOf(5)) }.set.value.progress("r1")!!.request.copies[1])
    }

    @Test
    fun aFinishedRequestKeepsTheCopyItWasDoneOnWhenALaterRequestSendsTheFileAgain() {
        val f = file()
        val store = stored(f)
        store.add(request("a", 1), listOf(item(1)))
        store.copied(drive, 1, copyOf(1))
        store.uploaded(drive, listOf(1L))
        store.listed(drive)
        assertEquals(SelectedOutcome.Done(copyOf(1)), store.set.value.progress("a")!!.outcomeOf(1))
        // The file is edited and chosen again: the new version is sent, and the index does not list it yet.
        val edited = item(1).copy(sizeBytes = 9_999, modifiedMs = 1_800_000_000_000L)
        val v2 = BackupRecord(edited.key, edited.sizeBytes, edited.modifiedMs, "o/second", 1_800_000_100_000L)
        store.add(request("b", 1), listOf(edited))
        store.copied(drive, 1, v2)
        store.uploaded(drive, listOf(1L))
        store.asked(drive)
        fun check(set: SelectedSet, state: String) {
            assertEquals("$state: the first request still names the copy it was done on", SelectedOutcome.Done(copyOf(1)), set.progress("a")!!.outcomeOf(1))
        }
        check(store.set.value, "sent, not listed")
        assertEquals(SelectedOutcome.NotListed, store.set.value.progress("b")!!.outcomeOf(1))
        check(stored(f).set.value, "read back")
        store.failed(drive, 1, SelectedFailure.NOT_COPIED)
        check(store.set.value, "the second failed")
        assertEquals(SelectedOutcome.Failed(SelectedFailure.NOT_COPIED), store.set.value.progress("b")!!.outcomeOf(1))
        store.retry(drive)
        store.copied(drive, 1, v2)
        store.uploaded(drive, listOf(1L))
        store.listed(drive)
        check(store.set.value, "the second is done")
        assertEquals(SelectedOutcome.Done(v2), store.set.value.progress("b")!!.outcomeOf(1))
    }

    @Test
    fun aSentFileWaitsUntilTheIndexWasAskedAndThatIsKeptPastTheProcessAndTheSmallFile() {
        val f = file()
        val store = FileSelectedStore(f, compactEvery = 3)
        store.add(request("r1", 2), listOf(item(1), item(2)))
        store.uploaded(drive, listOf(1L, 2L))
        fun waits(set: SelectedSet, state: String) {
            val p = set.progress("r1")!!
            assertFalse(state, p.finished)
            assertFalse(state, p.flushFailed)
            assertEquals(state, SelectedOutcome.Pending, p.outcomeOf(1))
        }
        waits(store.set.value, "sent, the run has not asked the index")
        waits(stored(f).set.value, "read back")
        store.stop(drive)
        store.release(drive)
        assertTrue("the file was written small again", f.readLines().size <= 3)
        waits(stored(f).set.value, "read back from the small file")
        store.asked(drive)
        fun notListed(set: SelectedSet, state: String) {
            val p = set.progress("r1")!!
            assertTrue(state, p.finished && p.flushFailed)
            assertEquals(state, SelectedOutcome.NotListed, p.outcomeOf(2))
        }
        notListed(store.set.value, "asked, not listed")
        notListed(stored(f).set.value, "read back")
        store.stop(drive)
        store.release(drive)
        store.stop(drive)
        notListed(stored(f).set.value, "read back from the small file")
        assertEquals(store.set.value, stored(f).set.value)
        // A file sent again by the next run waits again until that run has asked.
        store.uploaded(drive, listOf(1L))
        waits(store.set.value, "sent again")
        store.listed(drive)
        assertTrue(store.set.value.progress("r1")!!.outcomeOf(1) is SelectedOutcome.Done)
        assertTrue(store.set.value.unasked.isEmpty())
    }

    @Test
    fun aFileMarkedAsSentThatMustBeSentAgainWaitsAgainWithoutItsCopy() {
        val f = file()
        val store = stored(f)
        store.add(request("r1", 3), listOf(item(1), item(2), item(3)))
        for (id in 1L..2L) {
            store.copied(drive, id, copyOf(id))
            store.uploaded(drive, listOf(id))
            store.asked(drive)
        }
        store.resend(drive, listOf(1L, 3L, 999L))
        fun check(set: SelectedSet) {
            val p = set.progress("r1")!!
            assertEquals(SelectedOutcome.Pending, p.outcomeOf(1))
            assertEquals(SelectedOutcome.NotListed, p.outcomeOf(2))
            assertEquals("it was never sent: nothing changes for it", SelectedOutcome.Pending, p.outcomeOf(3))
            assertEquals(setOf(2L), p.request.copies.keys)
        }
        check(store.set.value)
        check(stored(f).set.value)
        store.listed(drive)
        assertEquals("only what is still marked as sent is done", SelectedOutcome.Pending, store.set.value.progress("r1")!!.outcomeOf(1))
        assertEquals(SelectedOutcome.Done(copyOf(2)), store.set.value.progress("r1")!!.outcomeOf(2))
        store.resend(other, listOf(3L))
        assertEquals(store.set.value, stored(f).set.value)
    }

    @Test
    fun stopIsOneAppendedLineHoweverLongTheFileIsAndTheNextChangeWritesItSmall() {
        val f = file()
        val store = FileSelectedStore(f, compactEvery = 4)
        store.add(request("r1", 6), (1L..6L).map(::item))
        store.done(drive, listOf(1L))
        store.done(drive, listOf(2L))
        assertEquals(3, f.readLines().size)
        store.stop(drive)
        assertEquals("Stop did not write the whole file again", 4, f.readLines().size)
        assertTrue(drive in stored(f).set.value.held)
        store.done(drive, listOf(3L))
        assertTrue(f.readLines().size <= 3)
        assertTrue("and it is still stopped", drive in stored(f).set.value.held)
    }

    @Test
    fun whenNoDestinationIsChosenNothingIsKept() {
        val f = file()
        val store = stored(f)
        store.add(request("r1", 1), listOf(item(1)))
        store.add(request("r2", 1, target = other), listOf(item(2)))
        store.keepOnly("")
        assertTrue(store.set.value.requests.isEmpty() && store.set.value.rows.isEmpty())
        assertFalse(f.readText().contains("IMG_") || f.readText().contains(drive) || f.readText().contains(other))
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
        assertEquals(listOf(request("r1", 3, mobileData = true).copy(members = setOf(1L, 2L, 3L))), back.requests)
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
        store.asked(drive)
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
        assertEquals(SelectedOutcome.Done(null), done.outcomeOf(1))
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
    fun whatIsForgottenIsTakenOutOfTheFileAtOnceNotAtTheNextRewrite() {
        val f = file()
        val store = stored(f)
        store.add(request("r1", 2), listOf(item(1), item(2)))
        store.copied(drive, 1, copyOf(1))
        store.done(drive, listOf(1L))
        assertTrue(f.readText().contains("IMG_1.jpg") && f.readText().contains(drive))
        store.forget(drive)
        assertFalse("no name of a forgotten file is left in the file", f.readText().contains("IMG_"))
        assertFalse("nor its destination", f.readText().contains(drive))
        // A set made for another destination goes the same way when it is dropped.
        store.add(request("r2", 1, target = other), listOf(item(3)))
        store.add(request("r3", 1), listOf(item(4)))
        store.keepOnly(drive)
        assertFalse(f.readText().contains("IMG_3") || f.readText().contains(other))
        assertTrue(f.readText().contains("IMG_4"))
        assertEquals(store.set.value, stored(f).set.value)
        assertEquals(listOf(4L), stored(f).set.value.rows.map { it.item.mediaId })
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

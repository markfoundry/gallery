package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.freeup.CheckEnd
import com.markfoundry.gallery.freeup.FreeUpCheckState
import com.markfoundry.gallery.freeup.FreeUpDestination
import com.markfoundry.gallery.freeup.FreeUpRefusal
import com.markfoundry.gallery.freeup.MoveEnd
import com.markfoundry.gallery.freeup.MoveResult
import com.markfoundry.gallery.freeup.PutBackResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the screens do for a bucket, with an engine that only records: its words, the refusals Try again clears, and the gone put back. */
class BucketControllerTest {
    private val bucket = FreeUpDestination(target = "cloud:s3.example.invalid/photos/", stamp = "repo:" + "ab".repeat(32), treeUri = "", name = "Holiday bucket", volumeId = "")
    private val engine = FakeFreeUpEngine().apply {
        offerAnswer = anOffer().copy(destination = bucket)
        summaryAnswer = aSummary().copy(destination = bucket)
    }
    private val c = controller(engine)

    @Test
    fun aBucketDestinationGivesTheBucketsPagesAndADriveDoesNot() {
        c.open()
        waitFor("the first read") { c.ui.value.loaded }
        assertTrue(c.ui.value.bucket)
        val drive = controller(FakeFreeUpEngine())
        drive.open()
        waitFor("the drive's read") { drive.ui.value.loaded }
        assertFalse(drive.ui.value.bucket)
        // A bucket that cannot be used has no destination: its refusal says it is a bucket's.
        val refused = FakeFreeUpEngine().apply {
            offerAnswer = null
            refusalAnswer = FreeUpRefusal.BUCKET_NO_CONSENT
            summaryAnswer = aSummary().copy(destination = null)
        }
        val r = controller(refused)
        r.open()
        waitFor("the refusal") { r.ui.value.refusal == FreeUpRefusal.BUCKET_NO_CONSENT }
        assertTrue(r.ui.value.bucket)
    }

    private val quickChoice = com.markfoundry.gallery.freeup.FreeUpOptions(method = com.markfoundry.gallery.freeup.CheckMethod.QUICK)

    /** A Quick check started from the screen, running. */
    private fun quickCheckRunning() {
        c.open()
        waitFor("the first read") { c.ui.value.loaded }
        c.setCheckMethod(com.markfoundry.gallery.freeup.CheckMethod.QUICK)
        c.check()
        waitFor("the Quick check's start") { engine.startedWith == quickChoice }
        engine.check.value = FreeUpCheckState(running = true)
        waitFor("the check seen running") { c.ui.value.check.active }
    }

    @Test
    fun afterAQuickCheckStoppedItselfTheScreenShowsFullAndTheNextCheckIsAFullOne() {
        quickCheckRunning()
        // Its read-back of a copy failed: the worker kept Full, and the check ends where it ends (here the network went).
        engine.savedOptionsAnswer = quickChoice.copy(method = com.markfoundry.gallery.freeup.CheckMethod.FULL)
        engine.quickStoppedAnswer = true
        engine.check.value = FreeUpCheckState(lastEnd = CheckEnd.DESTINATION_GONE, quickDropped = true)
        waitFor("Full on the screen") { c.ui.value.options.method == com.markfoundry.gallery.freeup.CheckMethod.FULL && !c.ui.value.busy }
        // Continue (or Check) starts the full read-back, never the Quick check again.
        c.perform(FreeUpAction.GO_ON)
        waitFor("the next start") { engine.count("startCheck") == 2 }
        assertEquals(com.markfoundry.gallery.freeup.CheckMethod.FULL, engine.startedWith!!.method)
    }

    @Test
    fun aStopWhoseKeptChoicesCannotBeReadStillShowsFullWhenItsCheckEnds() {
        quickCheckRunning()
        // The stop could not keep its choices (a full phone): nothing kept says it stopped, only the check's own end does.
        engine.savedOptionsAnswer = null
        engine.quickStoppedAnswer = false
        engine.check.value = FreeUpCheckState(lastEnd = CheckEnd.DONE, quickDropped = true)
        waitFor("Full on the screen") { c.ui.value.options.method == com.markfoundry.gallery.freeup.CheckMethod.FULL && !c.ui.value.busy }
        c.check()
        waitFor("the next start") { engine.count("startCheck") == 2 }
        assertEquals(com.markfoundry.gallery.freeup.CheckMethod.FULL, engine.startedWith!!.method)
    }

    @Test
    fun aStopThatLeftNoOutputIsStillSeenAtTheNextCheckAndOnlyPickingQuickAgainStartsOne() {
        quickCheckRunning()
        // The work was cancelled after its Quick check stopped itself: no output says so, only the kept choices do.
        engine.savedOptionsAnswer = quickChoice.copy(method = com.markfoundry.gallery.freeup.CheckMethod.FULL)
        engine.quickStoppedAnswer = true
        engine.check.value = FreeUpCheckState()
        waitFor("the end seen") { !c.ui.value.check.active }
        c.check()
        waitFor("the next start") { engine.count("startCheck") == 2 }
        assertEquals(com.markfoundry.gallery.freeup.CheckMethod.FULL, engine.startedWith!!.method)
        assertEquals(com.markfoundry.gallery.freeup.CheckMethod.FULL, c.ui.value.options.method)
        // The user picks Quick again: that, and only that, starts a Quick check after a stop.
        engine.quickStoppedAnswer = true
        engine.check.value = FreeUpCheckState(running = true)
        waitFor("running") { c.ui.value.check.active }
        engine.check.value = FreeUpCheckState()
        waitFor("ended") { !c.ui.value.check.active && !c.ui.value.busy && !c.ui.value.starting }
        c.setCheckMethod(com.markfoundry.gallery.freeup.CheckMethod.QUICK)
        c.check()
        waitFor("the third start") { engine.count("startCheck") == 3 }
        assertEquals(com.markfoundry.gallery.freeup.CheckMethod.QUICK, engine.startedWith!!.method)
    }

    @Test
    fun offlineStaysUntilTryAgainFindsItGone() {
        c.open()
        waitFor("the first read") { c.ui.value.loaded }
        engine.refusalAnswer = FreeUpRefusal.BUCKET_OFFLINE
        c.check()
        waitFor("the refusal") { c.ui.value.refusal == FreeUpRefusal.BUCKET_OFFLINE }
        assertEquals(0, engine.count("startCheck"))
        // A read of the numbers cannot see Wi-Fi come back: the page stays as it is.
        c.refresh()
        Thread.sleep(50)
        assertEquals(FreeUpRefusal.BUCKET_OFFLINE, c.ui.value.refusal)
        engine.refusalAnswer = null
        c.perform(FreeUpAction.TRY_AGAIN)
        waitFor("Try again") { c.ui.value.refusal == null && !c.ui.value.busy }
        assertEquals(FreeUpStep.CHOOSE, c.step)
    }

    @Test
    fun aListFoundDamagedByTheCheckIsSaidAndStays() {
        c.open()
        waitFor("the first read") { c.ui.value.loaded }
        engine.check.value = checking()
        engine.check.value = FreeUpCheckState(lastEnd = CheckEnd.REFUSED, refusal = FreeUpRefusal.BUCKET_LIST_DAMAGED)
        waitFor("the refusal") { c.ui.value.refusal == FreeUpRefusal.BUCKET_LIST_DAMAGED }
        // The refresh after the check does not take it away.
        Thread.sleep(100)
        assertEquals(FreeUpRefusal.BUCKET_LIST_DAMAGED, c.ui.value.refusal)
        assertEquals(FreeUpStep.BLOCKED, c.step)
        assertEquals("Free up space is paused: part of your backup's list cannot be read.", FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Note>().first().text)
    }

    @Test
    fun putThemBackForTheGoneTakesExactlyTheirBatchesAndSaysHowMany() {
        engine.summaryAnswer = aSummary(inTrash = 5, inTrashBytes = 5).copy(destination = bucket, copyGone = 2, goneBatches = listOf("m1/gone", "m2/gone"))
        c.open()
        waitFor("the first read") { c.ui.value.loaded }
        engine.putBackAnswer = 1
        engine.onPutBack = { engine.summaryAnswer = aSummary(inTrash = 3, inTrashBytes = 3).copy(destination = bucket) }
        assertTrue(c.perform(FreeUpAction.PUT_BACK_GONE))
        waitFor("the put back") { c.ui.value.notice != null && !c.ui.value.busy }
        assertEquals(listOf("putBack:m1/gone", "putBack:m2/gone"), engine.calls.filter { it.startsWith("putBack") })
        assertEquals("2 are back on this phone.", c.ui.value.notice)
        assertEquals(0, c.ui.value.summary.copyGone)
        // Nothing gone any more: a tap does nothing.
        c.putBackGone()
        Thread.sleep(50)
        assertEquals(2, engine.calls.count { it.startsWith("putBack") })
        assertNull(c.ui.value.result)
    }

    @Test
    fun aMoveRefusedAtItsStartOverAnEarlierResultSaysItInTheBucketsWords() {
        engine.summaryAnswer = aSummary(verified = 9_790, verifiedBytes = 1).copy(destination = bucket)
        c.open()
        waitFor("the first read") { c.ui.value.loaded }
        engine.moveAnswer = { _, _, _ ->
            engine.summaryAnswer = aSummary(verified = 9_590, verifiedBytes = 1, inTrash = 200, inTrashBytes = 1).copy(destination = bucket)
            MoveResult(MoveEnd.STOPPED, moved = 200, movedBytes = 1, notMoved = 9_590, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null && c.ui.value.resultInTrash >= 0 }
        c.perform(FreeUpAction.GO_ON)
        waitFor("the confirm") { c.ui.value.confirming }
        // The bucket did not answer before anything was asked: no "Plug in" for a bucket.
        engine.moveAnswer = { _, _, _ -> MoveResult(MoveEnd.DESTINATION_GONE) }
        c.confirmMove()
        waitFor("the move returned") { c.ui.value.move == null && !c.ui.value.busy }
        assertEquals("m1", c.ui.value.result?.batch)
        assertEquals("Your cloud could not be reached over Wi-Fi just now, so nothing was moved.", c.ui.value.notice)
    }

    @Test
    fun theMoveIsGivenExactlyTheIdsTheConfirmCounted() {
        engine.summaryAnswer = aSummary(verified = 2, verifiedBytes = 1).copy(destination = bucket, verifiedIds = setOf(7L, 8L))
        c.open()
        waitFor("the first read") { c.ui.value.loaded }
        engine.moveAnswer = { _, _, _ -> MoveResult(MoveEnd.DONE, moved = 2, movedBytes = 1, batch = "m1") }
        c.askMove()
        c.confirmMove()
        waitFor("the move returned") { c.ui.value.move == null && !c.ui.value.busy }
        assertEquals(listOf(setOf(7L, 8L)), engine.movedIds)
    }

    @Test
    fun lookAgainLooksAtThePhotosNotLookedAtAfterTheirMoveAndSaysWhatCameOfIt() {
        engine.summaryAnswer = aSummary(inTrash = 2, inTrashBytes = 2).copy(destination = bucket, notLookedAfter = 2)
        c.open()
        waitFor("the first read") { c.ui.value.loaded }
        // Off Wi-Fi still: no look could be made, and it says so.
        assertTrue(c.perform(FreeUpAction.LOOK_AGAIN))
        waitFor("the look") { c.ui.value.notice != null && !c.ui.value.busy }
        assertEquals("Your cloud could not be looked at now. Look again later, on Wi-Fi.", c.ui.value.notice)
        // On Wi-Fi: both are there, and the journal no longer counts them.
        engine.lookAnswer = com.markfoundry.gallery.freeup.LookAgain(com.markfoundry.gallery.freeup.AfterLookCount(there = 2))
        engine.onLook = { engine.summaryAnswer = aSummary(inTrash = 2, inTrashBytes = 2).copy(destination = bucket) }
        c.perform(FreeUpAction.LOOK_AGAIN)
        waitFor("the second look") { c.ui.value.notice == "Their copies are in your cloud." && !c.ui.value.busy }
        assertEquals(0, c.ui.value.summary.notLookedAfter)
        assertEquals(2, engine.calls.count { it == "lookAfterMoves" })
        // Nothing left to look at: a tap does nothing.
        c.lookAgain()
        Thread.sleep(50)
        assertEquals(2, engine.calls.count { it == "lookAfterMoves" })
    }

    @Test
    fun lookAgainRefusedForGoodSaysWhyAndPutThemBackTakesTheNotLookedOutOfTrash() {
        engine.summaryAnswer = aSummary(inTrash = 2, inTrashBytes = 2).copy(destination = bucket, notLookedAfter = 2)
        c.open()
        waitFor("the first read") { c.ui.value.loaded }
        // Another device's deletion damaged the list: every look is refused, and the page says so and how out.
        engine.lookAnswer = com.markfoundry.gallery.freeup.LookAgain(refusal = FreeUpRefusal.BUCKET_LIST_DAMAGED)
        c.perform(FreeUpAction.LOOK_AGAIN)
        waitFor("the look") { c.ui.value.notice != null && !c.ui.value.busy }
        assertEquals(BucketText.lookedAgain(engine.lookAnswer), c.ui.value.notice)
        assertTrue(c.ui.value.notice!!.startsWith(BucketText.LIST_DAMAGED))
        engine.unlookedBack = PutBackResult(2, 2, 0)
        engine.onPutBackUnlooked = { engine.summaryAnswer = aSummary().copy(destination = bucket) }
        assertTrue(c.perform(FreeUpAction.PUT_BACK_UNLOOKED))
        waitFor("the put back") { c.ui.value.notice == "2 are back on this phone." && !c.ui.value.busy }
        assertEquals(1, engine.calls.count { it == "putBackNotLooked" })
        assertEquals(0, c.ui.value.summary.notLookedAfter)
        // Nothing left: a tap asks nothing.
        c.putBackUnlooked()
        Thread.sleep(50)
        assertEquals(1, engine.calls.count { it == "putBackNotLooked" })
    }

    @Test
    fun putThemBackForTheGoneWorksWithNoDestinationOrADriveNow() {
        val drive = FreeUpDestination(target = "saf:tree", stamp = "vol:1", treeUri = "tree", name = "Stick", volumeId = "1")
        for ((dest, refusal) in listOf(null to FreeUpRefusal.NO_DESTINATION, drive to null)) {
            val e = FakeFreeUpEngine().apply {
                offerAnswer = if (dest == null) null else anOffer().copy(destination = dest)
                refusalAnswer = refusal
                summaryAnswer = aSummary(inTrash = 2, inTrashBytes = 2).copy(destination = dest, copyGone = 2, goneBatches = listOf("m1/gone", "m2/gone"))
                putBackAnswer = 1
            }
            val r = controller(e)
            r.open()
            waitFor("the first read") { r.ui.value.loaded }
            assertTrue("$dest", r.perform(FreeUpAction.PUT_BACK_GONE))
            waitFor("the put back") { r.ui.value.notice != null && !r.ui.value.busy }
            assertEquals("$dest", listOf("putBack:m1/gone", "putBack:m2/gone"), e.calls.filter { it.startsWith("putBack") })
        }
    }

    @Test
    fun theGonePutBackSaysWhatIsStillInTrash() {
        assertEquals("1 put back. 1 is still in Trash: tap again, or Restore it in Trash.", BucketText.goneBack(1, 1, false, US))
        assertEquals("Free up space is busy. Try again in a moment.", BucketText.goneBack(0, 0, true, US))
        assertEquals("1 is back on this phone.", BucketText.goneBack(1, 0, false, US))
    }

    @Test
    fun aPutBackSaysADeletedOnesCopyIsInTheBucketAndTheCardSaysWhereToPutTheGoneBack() {
        val r = PutBackResult(back = 3, total = 4, stillInTrash = 0, gone = 1)
        assertEquals(
            "Put back 3 of 4 items.\n1 could not be put back: it was deleted from Trash, or put there again later. If it was deleted, its only copy is in your cloud, as last verified.",
            FreeUpText.putBackDone(r, US, drive = bucket.name, bucket = true),
        )
        assertTrue(FreeUpText.putBackDone(r, US, drive = "Stick").endsWith("its only copy is on Stick, as last checked."))
        assertEquals("2 photos in Trash have no copy in your cloud as they were checked. Open to put them back.", BucketText.cardStatus(null, 0, 5, 0, US, copyGone = 2))
        assertEquals("1 photo in Trash has no copy in your cloud as it was checked. Open to put it back.", BucketText.cardStatus(null, 0, 5, 9, US, copyGone = 1))
        assertEquals("Checking with your cloud: 1 of 2", BucketText.cardStatus(1 to 2, 0, 5, 0, US, copyGone = 2))
    }
}

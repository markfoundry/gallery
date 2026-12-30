package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.data.ManageStatus
import com.markfoundry.gallery.freeup.CheckEnd
import com.markfoundry.gallery.freeup.FreeUpCheckState
import com.markfoundry.gallery.freeup.FreeUpKinds
import com.markfoundry.gallery.freeup.FreeUpOptions
import com.markfoundry.gallery.freeup.FreeUpRefusal
import com.markfoundry.gallery.freeup.MoveEnd
import com.markfoundry.gallery.freeup.MoveProgress
import com.markfoundry.gallery.freeup.MoveResult
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the screens do, with an engine that only records: nothing moves unless the confirm was shown, a second tap at every step does
 * nothing more, and every number is read from the engine again after every step (the journal is the truth).
 */
class FreeUpControllerTest {
    private val engine = FakeFreeUpEngine()
    private val requests = FakeRequests()
    private val c = controller(engine, requests)

    private val ready = aSummary(verified = 9_790, verifiedBytes = 41_000_000_000L)

    private fun openReady() {
        engine.summaryAnswer = ready
        c.open()
    }

    /** A move that ends with [result] and leaves the library and the journal as a real one would: what moved is in Trash. */
    private fun movesTo(result: MoveResult, gate: CompletableDeferred<Unit>? = null, progress: MoveProgress? = null) {
        engine.moveAnswer = { _, _, report ->
            progress?.let(report)
            gate?.await()
            engine.summaryAnswer = aSummary(
                verified = result.notMoved, verifiedBytes = if (result.notMoved > 0) 1 else 0,
                inTrash = result.moved, inTrashBytes = result.movedBytes, trashEndsSec = result.trashEndsSec,
            )
            result
        }
    }

    // ---- Opening ----

    @Test
    fun openingSettlesWhatAKillLeftThenReadsTheEngine() {
        c.open()
        assertEquals(listOf("recover", "offer", "summary"), engine.calls.take(3))
        assertTrue(c.ui.value.loaded)
        assertEquals(DRIVE, c.ui.value.driveName)
        assertEquals(FreeUpStep.CHOOSE, c.step)
    }

    @Test
    fun noOpenEverGivesTheEngineRequestsSoTheScreenNeverRaisesARestoreDialogOnItsOwn() {
        // Android's Restore dialog for a photo that changed while it was moved is the shell's start-up step, which says why first.
        c.open()
        c.open()
        assertEquals(2, engine.recovered)
        assertTrue(engine.recoveredWith.all { it == null })
        assertEquals(0, requests.restored.size)
    }

    @Test
    fun choosingNeverWakesTheDrive() {
        c.open()
        c.setAge(90)
        c.setKinds(FreeUpKinds.PHOTOS)
        c.setIncludeFavourites(true)
        assertEquals(0, engine.count("refusal"))
        assertEquals(0, engine.count("startCheck"))
    }

    @Test
    fun theDriveIsAskedOnlyWhenTheNumbersCannotBeHad() {
        engine.offerAnswer = null
        engine.refusalAnswer = FreeUpRefusal.LOCATION_ACCESS_OFF
        c.open()
        assertEquals(1, engine.count("refusal"))
        assertEquals(FreeUpStep.BLOCKED, c.step)
        assertEquals(FreeUpRefusal.LOCATION_ACCESS_OFF, c.ui.value.refusal)
    }

    @Test
    fun aListThatCannotBeReadIsNotARefusalButOffersTryAgain() {
        engine.offerAnswer = null
        engine.refusalAnswer = null
        c.open()
        assertTrue(c.ui.value.couldNotRead)
        assertEquals(FreeUpStep.BLOCKED, c.step)
        assertEquals(listOf(FreeUpAction.TRY_AGAIN), FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Note>().single().actions.map { it.action })
    }

    @Test
    fun everyOpenSettlesAgainFromWhatIsThereWithNoRequest() {
        c.open()
        c.open()
        c.open()
        // Coming back from Trash or a rotation: what was emptied or put back meanwhile is settled again, from MediaStore, with no request.
        assertEquals(3, engine.recovered)
        assertEquals(listOf(false, false, false), engine.recoveredWith.map { it != null })
        assertTrue(engine.count("offer") >= 3)
    }

    @Test
    fun openingAgainWhileAMoveRunsReadsButNeverSettlesItFromUnderneath() {
        openReady()
        val gate = CompletableDeferred<Unit>()
        movesTo(MoveResult(MoveEnd.DONE, moved = 3, movedBytes = 1, batch = "m"), gate)
        c.askMove()
        c.confirmMove()
        assertTrue("the move runs", c.ui.value.move != null)
        val settled = engine.recovered
        val reads = engine.count("offer")
        val summaries = engine.count("summary")
        c.open()
        assertTrue("the journal is read again", engine.count("summary") > summaries)
        assertEquals("the library is not read under a running move", reads, engine.count("offer"))
        assertEquals("a recovery under a running move would settle its own journal", settled, engine.recovered)
        gate.complete(Unit)
        waitFor("the move ends") { c.ui.value.result != null }
    }

    @Test
    fun closingStopsWatchingTheCheckButKeepsWhatWasRead() {
        c.open()
        c.close()
        engine.check.value = checking()
        assertFalse(c.ui.value.check.active)
        assertTrue(c.ui.value.loaded)
    }

    @Test
    fun theMediaManagementAnswerAndTheDriveNameAreReadAtEveryLoad() {
        val c2 = controller(engine, manage = ManageStatus.ALLOWED)
        c2.open()
        assertEquals(ManageStatus.ALLOWED, c2.ui.value.manage)
    }

    // ---- The choices ----

    @Test
    fun everyChoiceReadsTheNumbersAgainWithTheNewOptions() {
        c.open()
        c.setAge(90)
        c.setKinds(FreeUpKinds.VIDEOS)
        c.setFolders(setOf("DCIM/Camera/"))
        c.setIncludeFavourites(true)
        c.setIncludePrivate(true)
        val last = engine.offeredFor.last()
        assertEquals(90, last.ageDays)
        assertEquals(FreeUpKinds.VIDEOS, last.kinds)
        assertEquals(setOf("DCIM/Camera/"), last.folders)
        assertTrue(last.includeFavourites)
        assertTrue(last.includePrivate)
    }

    @Test
    fun theAgeIsNeverUnderAWeek() {
        c.open()
        c.setAge(1)
        assertEquals(7, c.ui.value.options.ageDays)
        assertEquals(7, engine.offeredFor.last().effectiveAgeDays)
    }

    @Test
    fun aChoiceThatChangesNothingReadsNothing() {
        c.open()
        val before = engine.count("offer")
        c.setAge(30)
        c.setIncludeFavourites(false)
        assertEquals(before, engine.count("offer"))
    }

    @Test
    fun theFolderListIsKeptAsTheScreenGivesIt() {
        val list = listOf(FolderChoice("DCIM/Camera/", "Camera", 10))
        c.setFolderList(list)
        assertEquals(list, c.ui.value.folders)
    }

    // ---- The check ----

    @Test
    fun checkAsksTheDriveOnceThenStartsTheWorkerWithTheChoices() {
        c.open()
        c.setAge(90)
        c.setKinds(FreeUpKinds.PHOTOS)
        c.setFolders(setOf("DCIM/Camera/"))
        c.setIncludeFavourites(true)
        c.setIncludePrivate(true)
        c.check()
        assertEquals(1, engine.count("refusal"))
        assertEquals(1, engine.count("startCheck"))
        // The move runs the rules again with these exact choices (the engine saves them at the start of the check): the object the
        // Choose page shows is the one the check starts with, not the defaults.
        assertEquals(FreeUpOptions(ageDays = 90, kinds = FreeUpKinds.PHOTOS, folders = setOf("DCIM/Camera/"), includeFavourites = true, includePrivate = true), engine.startedWith)
        assertEquals(c.ui.value.options, engine.startedWith)
        assertEquals(FreeUpStep.CHECKING, c.step)
    }

    @Test
    fun aSecondTapOnCheckStartsNothingMore() {
        c.open()
        c.check()
        c.check()
        c.perform(FreeUpAction.CHECK)
        assertEquals(1, engine.count("startCheck"))
        assertEquals(1, engine.count("refusal"))
    }

    @Test
    fun aDriveThatIsNotThereStopsTheCheckBeforeItStarts() {
        c.open()
        engine.refusalAnswer = FreeUpRefusal.NOT_CONNECTED
        c.check()
        assertEquals(0, engine.count("startCheck"))
        assertEquals(FreeUpStep.BLOCKED, c.step)
        assertEquals(FreeUpRefusal.NOT_CONNECTED, c.ui.value.refusal)
    }

    @Test
    fun theRefusalOfTheDriveStaysUntilTryAgainFindsItThere() {
        c.open()
        engine.refusalAnswer = FreeUpRefusal.NOT_CONNECTED
        c.check()
        c.refresh()
        waitFor { engine.count("summary") >= 2 }
        assertEquals("a refresh does not wake the drive and does not forget it", FreeUpRefusal.NOT_CONNECTED, c.ui.value.refusal)
        engine.refusalAnswer = null
        c.perform(FreeUpAction.TRY_AGAIN)
        assertNull(c.ui.value.refusal)
        assertEquals(FreeUpStep.CHOOSE, c.step)
        assertEquals(0, engine.count("startCheck"))
    }

    @Test
    fun tryAgainWhileItIsStillNotThereStaysOnTheRefusal() {
        c.open()
        engine.refusalAnswer = FreeUpRefusal.NOT_CONNECTED
        c.check()
        c.perform(FreeUpAction.TRY_AGAIN)
        assertEquals(FreeUpStep.BLOCKED, c.step)
    }

    @Test
    fun nothingToCheckStartsNothing() {
        engine.offerAnswer = anOffer(count = 0, bytes = 0)
        c.open()
        c.check()
        assertEquals(0, engine.count("startCheck"))
        assertEquals(0, engine.count("refusal"))
    }

    @Test
    fun theCheckButtonIsBackIfTheWorkerNeverShowedItself() {
        c.open()
        c.check()
        assertTrue(c.ui.value.starting)
        waitFor("the start to time out") { !c.ui.value.starting }
        assertEquals(FreeUpStep.CHOOSE, c.step)
    }

    @Test
    fun theCheckShowsItsProgressAndWhenItEndsTheNumbersAreReadAgain() {
        c.open()
        c.check()
        engine.check.value = checking()
        assertEquals(FreeUpStep.CHECKING, c.step)
        assertFalse(c.ui.value.starting)
        val before = engine.count("summary")
        engine.summaryAnswer = ready
        engine.check.value = FreeUpCheckState(lastEnd = CheckEnd.DONE)
        waitFor("the numbers to be read again") { c.ui.value.summary.verified == 9_790 }
        assertTrue(engine.count("summary") > before)
        assertEquals(FreeUpStep.READY, c.step)
    }

    @Test
    fun aFinishedCheckSeenForTheFirstTimeChangesNothing() {
        c.open()
        val before = engine.count("summary")
        engine.check.value = FreeUpCheckState(lastEnd = CheckEnd.REFUSED, refusal = FreeUpRefusal.NOT_CONNECTED)
        Thread.sleep(50)
        assertNull("a refusal from an old run is not the refusal now", c.ui.value.refusal)
        assertEquals(before, engine.count("summary"))
        assertEquals(FreeUpStep.CHOOSE, c.step)
    }

    @Test
    fun aCheckSeenRunningThatIsRefusedAtTheEndSaysSo() {
        c.open()
        engine.check.value = checking()
        engine.check.value = FreeUpCheckState(lastEnd = CheckEnd.REFUSED, refusal = FreeUpRefusal.NOT_CONNECTED)
        waitFor("the refusal") { c.ui.value.refusal == FreeUpRefusal.NOT_CONNECTED }
        assertEquals(FreeUpStep.BLOCKED, c.step)
    }

    @Test
    fun stopTellsTheEngineAndLeavesChecking() {
        c.open()
        c.check()
        c.perform(FreeUpAction.STOP_CHECK)
        assertEquals(1, engine.count("stopCheck"))
        assertFalse(c.ui.value.starting)
    }

    // ---- Moving ----

    @Test
    fun askingToMoveShowsTheConfirmAndMovesNothing() {
        openReady()
        c.perform(FreeUpAction.MOVE)
        assertTrue(c.ui.value.confirming)
        assertEquals(0, engine.count("move"))
        assertEquals(emptyList<Any>(), requests.trashed)
    }

    @Test
    fun cancellingTheConfirmMovesNothing() {
        openReady()
        c.askMove()
        c.perform(FreeUpAction.CANCEL_MOVE)
        assertFalse(c.ui.value.confirming)
        c.confirmMove()
        assertEquals(0, engine.count("move"))
    }

    @Test
    fun theConfirmButtonDoesNothingUnlessTheConfirmWasShown() {
        openReady()
        c.perform(FreeUpAction.CONFIRM_MOVE)
        c.confirmMove()
        assertEquals(0, engine.count("move"))
        assertEquals(FreeUpStep.READY, c.step)
    }

    @Test
    fun nothingCheckedMeansThereIsNothingToAsk() {
        c.open()
        c.askMove()
        assertFalse(c.ui.value.confirming)
    }

    @Test
    fun confirmingMovesOnceThroughTheEngineWithTheScreensRequests() {
        openReady()
        var given: com.markfoundry.gallery.freeup.TrashRequests? = null
        movesTo(MoveResult(MoveEnd.DONE, moved = 9_790, movedBytes = 41_000_000_000L, trashEndsSec = 1_800_000_000L, batch = "m1"))
        val inner = engine.moveAnswer
        engine.moveAnswer = { r, stop, progress ->
            given = r
            inner(r, stop, progress)
        }
        c.askMove()
        c.confirmMove()
        assertEquals(1, engine.count("move"))
        given!!.trash(listOf(anItem()))
        assertEquals("the engine's requests are the screen's", 1, requests.trashed.size)
        assertEquals(FreeUpStep.RESULT, c.step)
        assertEquals(9_790, c.ui.value.result!!.moved)
        assertFalse(c.ui.value.confirming)
        assertNull(c.ui.value.move)
    }

    @Test
    fun theNumbersAreReadAgainAfterAMoveNotTakenFromIt() {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            engine.summaryAnswer = aSummary(inTrash = 9_000, inTrashBytes = 1)
            MoveResult(MoveEnd.DONE, moved = 9_000, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        assertEquals(9_000, c.ui.value.summary.inTrash)
        assertEquals(0, c.ui.value.summary.verified)
    }

    @Test
    fun aSecondTapWhileItMovesChangesNothing() {
        openReady()
        val gate = CompletableDeferred<Unit>()
        val moves = AtomicInteger()
        movesTo(MoveResult(MoveEnd.DONE, moved = 9_790, batch = "m1"), gate, MoveProgress(200, 9_790))
        val inner = engine.moveAnswer
        engine.moveAnswer = { r, stop, progress ->
            moves.incrementAndGet()
            inner(r, stop, progress)
        }
        c.askMove()
        c.confirmMove()
        assertEquals(FreeUpStep.MOVING, c.step)
        assertEquals(MoveRun(200, 9_790), c.ui.value.move)
        c.perform(FreeUpAction.MOVE)
        c.perform(FreeUpAction.CONFIRM_MOVE)
        c.askMove()
        c.confirmMove()
        c.check()
        assertEquals(1, moves.get())
        assertFalse(c.ui.value.confirming)
        gate.complete(Unit)
        assertEquals(FreeUpStep.RESULT, c.step)
        assertEquals(1, engine.count("move"))
    }

    @Test
    fun stopAsksTheEngineToEndAfterItsBatch() {
        openReady()
        val gate = CompletableDeferred<Unit>()
        var stopSeen = false
        movesTo(MoveResult(MoveEnd.STOPPED, moved = 200, movedBytes = 1, notMoved = 9_590, batch = "m1"), gate)
        val inner = engine.moveAnswer
        engine.moveAnswer = { r, stop, progress ->
            val result = inner(r, stop, progress)
            stopSeen = stop()
            result
        }
        c.askMove()
        c.confirmMove()
        c.perform(FreeUpAction.STOP_MOVE)
        assertTrue(c.ui.value.move!!.stopping)
        c.requestStop()
        gate.complete(Unit)
        assertTrue(stopSeen)
        assertEquals(MoveEnd.STOPPED, c.ui.value.result!!.end)
    }

    @Test
    fun aStopAskedWhenNothingMovesDoesNotStopTheMoveThatComesNext() {
        openReady()
        c.requestStop()
        c.back()
        assertNull("nothing moves, so nothing shows a move", c.ui.value.move)
        var stoppedAtTheStart: Boolean? = null
        engine.moveAnswer = { _, stop, _ ->
            stoppedAtTheStart = stop()
            MoveResult(MoveEnd.DONE, moved = 1, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        assertEquals("the move began with no stop asked", false, stoppedAtTheStart)
    }

    @Test
    fun aMoveThatFailsWithAnExceptionEndsAsNoAnswerAndTheJournalDecides() {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            engine.summaryAnswer = aSummary(moving = 1)
            throw IllegalStateException("launcher is gone")
        }
        c.askMove()
        c.confirmMove()
        assertEquals(MoveEnd.NO_ANSWER, c.ui.value.result!!.end)
        assertNull(c.ui.value.move)
    }

    @Test
    fun theMoveGoesOnWhenTheScreenIsLeft() {
        openReady()
        val gate = CompletableDeferred<Unit>()
        movesTo(MoveResult(MoveEnd.DONE, moved = 5, movedBytes = 5, batch = "m1"), gate)
        c.askMove()
        c.confirmMove()
        c.close()
        assertEquals(FreeUpStep.MOVING, c.step)
        gate.complete(Unit)
        assertEquals(5, c.ui.value.result!!.moved)
    }

    @Test
    fun aRefusedMoveIsAResultNotACrash() {
        openReady()
        engine.moveAnswer = { _, _, _ -> MoveResult(MoveEnd.DESTINATION_GONE, notMoved = 9_790) }
        c.askMove()
        c.confirmMove()
        assertEquals(FreeUpStep.RESULT, c.step)
        assertEquals(MoveEnd.DESTINATION_GONE, c.ui.value.result!!.end)
    }

    // ---- Put them back, back up again, done ----

    private fun withMoveResult() {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            engine.summaryAnswer = aSummary(inTrash = 9_790, inTrashBytes = 41_000_000_000L, trashEndsSec = 1_800_000_000L)
            MoveResult(MoveEnd.DONE, moved = 9_790, movedBytes = 41_000_000_000L, trashEndsSec = 1_800_000_000L, batch = "m1700")
        }
        c.askMove()
        c.confirmMove()
    }

    @Test
    fun putThemBackGoesThroughTheEngineWithTheMovesBatch() {
        withMoveResult()
        engine.putBackAnswer = 9_790
        engine.summaryAnswer = aSummary()
        c.perform(FreeUpAction.PUT_BACK)
        assertEquals(1, engine.count("putBack:m1700"))
        assertNull(c.ui.value.result)
        assertEquals("Put back 9,790 items.", c.ui.value.putBack?.text)
        assertEquals(FreeUpStep.CHOOSE, c.step)
        // It is said on the page, once.
        assertTrue(FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Note>().any { it.text == "Put back 9,790 items." })
        c.dismiss()
        assertNull(c.ui.value.putBack?.text)
    }

    @Test
    fun putThemBackAfterLookAgainDropsTheLookLineAndLookAgainWaitsForARunningCheck() {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            engine.summaryAnswer = aSummary(inTrash = 2, inTrashBytes = 2, trashEndsSec = 1_800_000_000L).copy(notLookedAfter = 2)
            MoveResult(MoveEnd.DONE, moved = 2, movedBytes = 2, trashEndsSec = 1_800_000_000L, batch = "m1700", notLookedAfter = 2)
        }
        c.askMove()
        c.confirmMove()
        engine.lookAnswer = com.markfoundry.gallery.freeup.LookAgain(com.markfoundry.gallery.freeup.AfterLookCount(there = 2))
        engine.onLook = { engine.summaryAnswer = aSummary(inTrash = 2, inTrashBytes = 2, trashEndsSec = 1_800_000_000L) }
        // A check running: its session holds the bucket, so Look again asks nothing (and blames no network).
        engine.check.value = checking()
        c.perform(FreeUpAction.LOOK_AGAIN)
        assertEquals(0, engine.count("lookAfterMoves"))
        assertNull(c.ui.value.notice)
        engine.check.value = FreeUpCheckState(lastEnd = CheckEnd.DONE)
        c.perform(FreeUpAction.LOOK_AGAIN)
        assertEquals(1, engine.count("lookAfterMoves"))
        assertEquals("Their copies are in your bucket.", c.ui.value.notice)
        engine.putBackAnswer = 2
        engine.summaryAnswer = aSummary()
        c.perform(FreeUpAction.PUT_BACK)
        assertEquals("Put back 2 items.", c.ui.value.putBack?.text)
        assertNull(c.ui.value.notice)
    }

    @Test
    fun putThemBackTwiceAsksTheEngineOnce() {
        withMoveResult()
        engine.putBackAnswer = 5
        val gate = CompletableDeferred<Unit>()
        engine.putBackGate = gate
        c.putBack()
        c.putBack()
        c.perform(FreeUpAction.PUT_BACK)
        assertTrue(c.ui.value.busy)
        gate.complete(Unit)
        assertEquals(1, engine.calls.count { it.startsWith("putBack") })
        assertFalse(c.ui.value.busy)
    }

    @Test
    fun putThemBackWithoutAMoveAsksNothing() {
        c.open()
        c.putBack()
        assertEquals(0, engine.calls.count { it.startsWith("putBack") })
    }

    @Test
    fun backUpAgainStartsThroughTheEngineAndSaysSo() {
        engine.summaryAnswer = aSummary(verified = 5, verifiedBytes = 5, noMatch = mapOf(com.markfoundry.gallery.freeup.FreeUpWhy.COPY_MISSING to 3), backUpAgain = 3)
        c.open()
        engine.backUpAgainAnswer = 3
        val gate = CompletableDeferred<Unit>()
        engine.backUpAgainGate = gate
        c.perform(FreeUpAction.BACK_UP_AGAIN)
        c.perform(FreeUpAction.BACK_UP_AGAIN)
        assertTrue(c.ui.value.busy)
        gate.complete(Unit)
        assertEquals(1, engine.count("backUpAgain"))
        assertEquals("Backing up again: 3 copies will be made beside the old ones.", c.ui.value.notice)
    }

    @Test
    fun doneClearsTheResultAndTheReadingGoesBackToWhatTheEngineSays() {
        withMoveResult()
        c.perform(FreeUpAction.DONE)
        assertNull(c.ui.value.result)
        assertEquals(FreeUpStep.CHOOSE, c.step)
        assertEquals(9_790, c.ui.value.summary.inTrash)
    }

    @Test
    fun changeWhatIsCheckedAndBackAgain() {
        openReady()
        c.perform(FreeUpAction.CHOOSE_AGAIN)
        assertEquals(FreeUpStep.CHOOSE, c.step)
        c.perform(FreeUpAction.SEE_CHECKED)
        assertEquals(FreeUpStep.READY, c.step)
    }

    // ---- What a kill or a long wait leaves ----

    @Test
    fun aResultWhoseItemsLeftTrashIsDroppedAtTheNextRead() {
        withMoveResult()
        assertEquals(FreeUpStep.RESULT, c.step)
        // The user emptied Trash in the Trash screen and came back: the engine's recovery says they are freed.
        engine.summaryAnswer = aSummary(freed = 9_790, freedBytes = 41_000_000_000L)
        c.refresh()
        waitFor { c.ui.value.result == null }
        assertEquals(FreeUpStep.CHOOSE, c.step)
        assertEquals(9_790, c.ui.value.summary.freed)
    }

    @Test
    fun aDeclinedResultStaysUntilDone() {
        openReady()
        engine.moveAnswer = { _, _, _ -> MoveResult(MoveEnd.DECLINED, notMoved = 200) }
        c.askMove()
        c.confirmMove()
        c.refresh()
        Thread.sleep(30)
        assertEquals(FreeUpStep.RESULT, c.step)
        c.perform(FreeUpAction.DONE)
        assertEquals(FreeUpStep.READY, c.step)
    }

    @Test
    fun goOnAndTryAgainMeanMovingAgainOnAResultAndCheckingOrAskingOtherwise() {
        openReady()
        movesTo(MoveResult(MoveEnd.STOPPED, moved = 200, movedBytes = 1, notMoved = 9_590, batch = "m1"))
        c.askMove()
        c.confirmMove()
        assertEquals(FreeUpStep.RESULT, c.step)
        c.perform(FreeUpAction.GO_ON)
        assertTrue("on a result, Go on shows the confirm again", FreeUpPages.of(c.ui.value, US, UTC).confirm != null)
        assertEquals("while the confirm is up the page is the Ready page", FreeUpStep.READY, c.step)
        c.cancelMove()
        // Cancel gives the result back with its Put them back: the 200 it moved are not left behind a note.
        assertEquals(FreeUpStep.RESULT, c.step)
        assertEquals("m1", c.ui.value.result?.batch)
        assertTrue(FreeUpAction.PUT_BACK in FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Buttons>().flatMap { b -> listOfNotNull(b.primary) + b.secondary }.map { it.action })
        assertNull(FreeUpPages.of(c.ui.value, US, UTC).confirm)
        assertEquals(0, engine.count("refusal"))
        // Done lets it go; Ready is what shows, and Try again there asks the drive, not the move.
        c.perform(FreeUpAction.DONE)
        assertEquals(FreeUpStep.READY, c.step)
        c.perform(FreeUpAction.TRY_AGAIN)
        waitFor("the drive asked") { engine.count("refusal") == 1 }
        assertNull(FreeUpPages.of(c.ui.value, US, UTC).confirm)
    }

    @Test
    fun cancelOnTheConfirmOfAGoOnBringsBackTheResultItsPutBackNoteAndItsFigures() {
        openReady()
        movesTo(MoveResult(MoveEnd.STOPPED, moved = 200, movedBytes = 1, notMoved = 9_590, batch = "m1"))
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null && c.ui.value.resultInTrash >= 0 }
        engine.putBackAnswer = 120
        engine.putBackStill = 80
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the note") { c.ui.value.putBack != null && !c.ui.value.busy }
        val before = c.ui.value
        c.perform(FreeUpAction.GO_ON)
        waitFor("the confirm") { c.ui.value.confirming }
        assertNull("put aside for the confirm", c.ui.value.result)
        assertNull(c.ui.value.putBack)
        c.cancelMove()
        assertEquals(before.result, c.ui.value.result)
        assertEquals(before.putBack, c.ui.value.putBack)
        assertEquals(before.resultInTrash, c.ui.value.resultInTrash)
        assertNull(c.ui.value.held)
        assertFalse(c.ui.value.confirming)
        // And again: the same ask and cancel give the same page.
        c.perform(FreeUpAction.GO_ON)
        waitFor("the confirm again") { c.ui.value.confirming }
        c.cancelMove()
        assertEquals(before.result, c.ui.value.result)
    }

    /** A stopped move that put 200 in Trash, its result on the page, and Go on tapped: the confirm is up and the result is put aside. */
    private fun confirmOverAStoppedResult() {
        openReady()
        movesTo(MoveResult(MoveEnd.STOPPED, moved = 200, movedBytes = 1, notMoved = 9_590, batch = "m1"))
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null && c.ui.value.resultInTrash >= 0 }
        c.perform(FreeUpAction.GO_ON)
        waitFor("the confirm") { c.ui.value.confirming }
        assertEquals("m1", c.ui.value.held?.result?.batch)
        assertNull(c.ui.value.result)
    }

    private fun putBackIsOffered() = FreeUpAction.PUT_BACK in FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Buttons>().flatMap { b -> listOfNotNull(b.primary) + b.secondary }.map { it.action }

    @Test
    fun aCheckThatStartsWhileTheConfirmIsUpGivesTheResultBackWhenItEnds() {
        confirmOverAStoppedResult()
        // A check starts and hides the confirm: the result comes back with it (it is not let go by anything but Move and Done), and shows when the check ends.
        engine.check.value = checking()
        assertFalse(c.ui.value.confirming)
        assertNull(c.ui.value.held)
        assertEquals("m1", c.ui.value.result?.batch)
        assertEquals(FreeUpStep.CHECKING, c.step)
        engine.check.value = FreeUpCheckState(lastEnd = CheckEnd.DONE)
        waitFor("the result again") { c.step == FreeUpStep.RESULT }
        assertTrue(putBackIsOffered())
        // A cancel with no confirm up changes nothing.
        c.cancelMove()
        assertEquals("m1", c.ui.value.result?.batch)
    }

    @Test
    fun aConfirmThatARefusalClosesGivesTheResultBackWithItsPutThemBack() {
        confirmOverAStoppedResult()
        // The owner left the app with the confirm open and a backup started: on return the engine has no offer, the drive is refused.
        engine.refusalAnswer = FreeUpRefusal.BACKUP_RUNNING
        engine.offerAnswer = null
        c.refresh()
        waitFor("the refusal") { c.ui.value.refusal == FreeUpRefusal.BACKUP_RUNNING }
        assertFalse(c.ui.value.confirming)
        assertNull(c.ui.value.held)
        assertEquals("m1", c.ui.value.result?.batch)
        assertEquals(FreeUpStep.RESULT, c.step)
        assertTrue(putBackIsOffered())
        // The backup ends: the result is still there, with its Put them back, and Ready is not what shows.
        engine.refusalAnswer = null
        engine.offerAnswer = anOffer()
        c.refresh()
        waitFor("the refusal gone") { c.ui.value.refusal == null }
        assertEquals(FreeUpStep.RESULT, c.step)
        assertTrue(putBackIsOffered())
    }

    @Test
    fun aConfirmThatARefusalClosesGivesTheResultBackJudgedByTheJournalOfThatRead() {
        openReady()
        movesTo(MoveResult(MoveEnd.STOPPED, moved = 200, movedBytes = 1, notMoved = 9_590, batch = "m1"))
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null && c.ui.value.resultInTrash >= 0 }
        engine.summaryAnswer = aSummary(verified = 9_590, verifiedBytes = 1, inTrash = 195, inTrashBytes = 1, moving = 5)
        engine.putBackAnswer = 100
        engine.putBackStill = 0
        c.refresh()
        waitFor("settling") { c.ui.value.summary.moving == 5 }
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the note") { c.ui.value.putBack != null && !c.ui.value.busy }
        assertTrue(c.ui.value.putBack!!.text.contains("still being settled"))
        c.perform(FreeUpAction.GO_ON)
        waitFor("the confirm") { c.ui.value.confirming }
        // One read finds the late Allow landed and a backup running: the confirm closes by the refusal, not by Cancel (nothing re-reads after it).
        engine.summaryAnswer = aSummary(verified = 9_590, verifiedBytes = 1, inTrash = 195, inTrashBytes = 1, moving = 0)
        engine.refusalAnswer = FreeUpRefusal.BACKUP_RUNNING
        engine.offerAnswer = null
        c.refresh()
        waitFor("the refusal") { c.ui.value.refusal == FreeUpRefusal.BACKUP_RUNNING }
        assertEquals("m1", c.ui.value.result?.batch)
        assertNull("its words are the past: the photos settled", c.ui.value.putBack)
    }

    @Test
    fun aConfirmClosedWhenNothingCheckedIsLeftGivesTheResultBack() {
        confirmOverAStoppedResult()
        // The copies ran out (or were dropped) while the confirm was up: no Ready page, so no confirm, and the result is what the page says.
        engine.summaryAnswer = aSummary(verified = 0, inTrash = 200, inTrashBytes = 1)
        c.refresh()
        waitFor("nothing checked") { c.ui.value.summary.verified == 0 }
        assertFalse(c.ui.value.confirming)
        assertEquals("m1", c.ui.value.result?.batch)
        assertEquals(FreeUpStep.RESULT, c.step)
    }

    @Test
    fun aLateAllowWhileTheConfirmIsUpLeavesNoStillBeingSettledNoteAtCancel() {
        openReady()
        movesTo(MoveResult(MoveEnd.STOPPED, moved = 200, movedBytes = 1, notMoved = 9_590, batch = "m1"))
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null && c.ui.value.resultInTrash >= 0 }
        // Some of its photos are still being settled when the owner taps Put them back: the note says so and is tied to that count.
        engine.summaryAnswer = aSummary(verified = 9_590, verifiedBytes = 1, inTrash = 195, inTrashBytes = 1, moving = 5)
        engine.putBackAnswer = 100
        engine.putBackStill = 0
        c.refresh()
        waitFor("settling") { c.ui.value.summary.moving == 5 }
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the note") { c.ui.value.putBack != null && !c.ui.value.busy }
        assertTrue(c.ui.value.putBack!!.text.contains("still being settled"))
        c.perform(FreeUpAction.GO_ON)
        waitFor("the confirm") { c.ui.value.confirming }
        // The late Allow lands while the confirm is up, and the journal is read.
        engine.summaryAnswer = aSummary(verified = 9_590, verifiedBytes = 1, inTrash = 195, inTrashBytes = 1, moving = 0)
        c.refresh()
        waitFor("settled") { c.ui.value.summary.moving == 0 }
        assertTrue("still held while the confirm is up", c.ui.value.confirming)
        c.cancelMove()
        assertEquals("m1", c.ui.value.result?.batch)
        assertNull("its words are the past now", c.ui.value.putBack)
    }

    @Test
    fun aResultThatTheTrashEmptiedWhileTheConfirmWasUpDoesNotComeBackAtCancel() {
        confirmOverAStoppedResult()
        // The result is read against the journal as it is when it comes back. Nothing left in Trash and nothing settling: a move that moved
        // some is over, as the next read would say.
        engine.summaryAnswer = aSummary(verified = 9_590, verifiedBytes = 1, freed = 200, freedBytes = 1)
        c.refresh()
        waitFor("emptied") { c.ui.value.summary.freed == 200 }
        c.cancelMove()
        assertNull(c.ui.value.result)
        assertNull(c.ui.value.putBack)
        assertEquals(FreeUpStep.READY, c.step)
    }

    @Test
    fun cancelReadsTheJournalAgainBeforeTheResultIsTrusted() {
        confirmOverAStoppedResult()
        // Nothing has read the journal since the Trash was emptied (no refresh while the confirm was up): the cancel does, and the result goes.
        engine.summaryAnswer = aSummary(verified = 9_590, verifiedBytes = 1, freed = 200, freedBytes = 1)
        val reads = engine.count("summary")
        c.cancelMove()
        assertTrue("the journal was read at the cancel", engine.count("summary") > reads)
        waitFor("the result let go") { c.ui.value.result == null }
        assertEquals(FreeUpStep.READY, c.step)
        // With no result put aside, a cancel reads nothing more.
        val after = engine.count("summary")
        c.perform(FreeUpAction.MOVE)
        waitFor("the confirm") { c.ui.value.confirming }
        c.cancelMove()
        assertEquals(after, engine.count("summary"))
    }

    /** The confirm over [confirmOverAStoppedResult]'s result, Move tapped, and the engine answers with [answer]: the move has returned. */
    private fun moveOverAStoppedResult(answer: MoveResult) {
        confirmOverAStoppedResult()
        engine.moveAnswer = { _, _, _ -> answer }
        c.confirmMove()
        waitFor("the move returned") { c.ui.value.move == null && !c.ui.value.busy }
    }

    @Test
    fun aMoveRefusedAtItsStartGivesTheEarlierResultBackWithItsPutThemBackAndSaysWhy() {
        // 200 are in Trash from m1. The drive is unplugged while the confirm is up (the offer does not look at it): Go on, then Move.
        val refused = MoveResult(MoveEnd.DESTINATION_GONE)
        moveOverAStoppedResult(refused)
        assertEquals("m1", c.ui.value.result?.batch)
        assertEquals(FreeUpStep.RESULT, c.step)
        assertTrue("its Put them back is still there", putBackIsOffered())
        assertEquals(FreeUpText.moveEnded(refused, DRIVE, 0), c.ui.value.notice)
        assertTrue(FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Note>().any { it.text == c.ui.value.notice })
        assertNull(c.ui.value.held)
        assertFalse(c.ui.value.confirming)
        assertNull(c.ui.value.move)
        // Put them back still works for m1's photos.
        engine.putBackAnswer = 200
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("put back") { engine.calls.contains("putBack:m1") }
    }

    @Test
    fun aMoveRefusedAtItsStartIsJudgedByTheJournalItReadsAfterwards() {
        // The earlier photos left Trash while the move was refused: nothing is left to put back, so the result is not brought back.
        confirmOverAStoppedResult()
        engine.moveAnswer = { _, _, _ ->
            engine.summaryAnswer = aSummary(verified = 9_590, verifiedBytes = 1, freed = 200, freedBytes = 1)
            MoveResult(MoveEnd.BUSY)
        }
        // The first read after the move is the move's own, the second is the page's: by the second the result is judged by the first.
        val seen = ArrayList<MoveResult?>()
        engine.onSummary = { seen += c.ui.value.result }
        c.confirmMove()
        waitFor("the move returned") { c.ui.value.move == null && !c.ui.value.busy }
        assertEquals(listOf(null, null), seen.takeLast(2))
        assertNull(c.ui.value.result)
        assertEquals(FreeUpStep.READY, c.step)
        assertTrue("the answer is still said", c.ui.value.notice!!.contains("Another move or check"))
    }

    @Test
    fun aMoveThatDidMoreThanBeRefusedReplacesTheEarlierResult() {
        // Each of these made a batch, or moved, or left photos waiting: its own result is the page, and m1 is no longer the result shown.
        val answers = listOf(
            MoveResult(MoveEnd.DECLINED, notMoved = 9_590, batch = "m2"),
            MoveResult(MoveEnd.STOPPED, moved = 3, movedBytes = 1, notMoved = 9_587),
            MoveResult(MoveEnd.NO_ANSWER, waiting = 3),
            MoveResult(MoveEnd.DONE, landedEarlier = 3),
        )
        for (answer in answers) {
            moveOverAStoppedResult(answer)
            assertEquals("$answer", answer, c.ui.value.result)
            assertNull("$answer", c.ui.value.notice)
            assertNull("$answer", c.ui.value.held)
            c.dismiss()
        }
    }

    @Test
    fun aMoveThatThrewShowsItsOwnPageAndNotTheEarlierResult() {
        confirmOverAStoppedResult()
        engine.moveAnswer = { _, _, _ -> throw IllegalStateException("the move failed") }
        c.confirmMove()
        waitFor("the move returned") { c.ui.value.move == null && c.ui.value.moveFailed }
        assertTrue(c.ui.value.moveFailed)
        assertEquals(MoveEnd.NO_ANSWER, c.ui.value.result?.end)
        assertNull(c.ui.value.notice)
    }

    @Test
    fun aMoveRefusedAtItsStartWithNoEarlierResultIsItsOwnResult() {
        openReady()
        val refused = MoveResult(MoveEnd.DESTINATION_GONE, notMoved = 9_790)
        engine.moveAnswer = { _, _, _ -> refused }
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null }
        assertEquals(refused, c.ui.value.result)
        assertNull(c.ui.value.notice)
    }

    @Test
    fun cancelClosesTheConfirmOnlyAfterTheJournalIsReadAndWithWhatItRead() {
        confirmOverAStoppedResult()
        // The Trash was emptied while the confirm was up and nothing read the journal since.
        engine.summaryAnswer = aSummary(verified = 9_590, verifiedBytes = 1, freed = 200, freedBytes = 1)
        val seen = ArrayList<FreeUpUi>()
        engine.onSummary = { seen += c.ui.value }
        c.cancelMove()
        assertTrue("the journal was read twice: for the close, and by the read after it", seen.size >= 2)
        // The first read is the close's own: the confirm is still up, so the page never shows the old result against the old figures.
        assertTrue(seen[0].confirming)
        assertEquals("m1", seen[0].held?.result?.batch)
        assertNull(seen[0].result)
        // The close used it: by the second read the result has been judged by what was read (it is let go, nothing is left in Trash).
        assertFalse(seen[1].confirming)
        assertNull(seen[1].result)
        assertEquals(200, seen[1].summary.freed)
        assertEquals(FreeUpStep.READY, c.step)
    }

    @Test
    fun noMoveStartsAndNoSecondCancelReadsWhileACancelReadsTheJournal() {
        confirmOverAStoppedResult()
        // The read is a real hop on the phone, and the confirm is up during it: a tap on Move to Trash then, or a second Cancel (the dialog
        // dismissed twice), must do nothing.
        var fired = false
        engine.onSummary = {
            if (!fired) {
                fired = true
                assertTrue("the confirm is still up during the read", c.ui.value.confirming)
                assertTrue("and the page is busy", c.ui.value.busy)
                c.confirmMove()
                c.cancelMove()
            }
        }
        val before = engine.count("summary")
        val moves = engine.count("move")
        c.cancelMove()
        assertEquals("no move was started", moves, engine.count("move"))
        assertEquals("one read for the close and one after it", 2, engine.count("summary") - before)
        assertFalse(c.ui.value.confirming)
        assertFalse("busy is let go with the close", c.ui.value.busy)
        assertEquals("m1", c.ui.value.result?.batch)
    }

    @Test
    fun cancelWhoseJournalReadFailsStillClosesTheConfirmAndGivesTheResultBack() {
        confirmOverAStoppedResult()
        engine.throwOn += "summary"
        c.cancelMove()
        engine.throwOn.clear()
        waitFor("closed") { !c.ui.value.confirming }
        assertEquals("m1", c.ui.value.result?.batch)
        assertNull(c.ui.value.held)
    }

    @Test
    fun aPutBackNoteThatEndedTheResultComesBackWhenTheConfirmIsCancelled() {
        openReady()
        movesTo(MoveResult(MoveEnd.DONE, moved = 200, movedBytes = 1, changed = 2, batch = "m1"))
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null && c.ui.value.resultInTrash >= 0 }
        engine.putBackAnswer = 200
        engine.putBackStill = 0
        engine.summaryAnswer = aSummary(verified = 9_590, verifiedBytes = 1)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the note") { c.ui.value.putBack != null && !c.ui.value.busy }
        assertNull("it ended the result", c.ui.value.result)
        val note = c.ui.value.putBack
        // Move, then Cancel on Ready: the note that carries the changed warning is not lost.
        c.perform(FreeUpAction.MOVE)
        waitFor("the confirm") { c.ui.value.confirming }
        assertNull(c.ui.value.putBack)
        assertNotNull(c.ui.value.held)
        assertNull(c.ui.value.held?.result)
        c.cancelMove()
        assertEquals(note, c.ui.value.putBack)
        assertNull(c.ui.value.result)
        assertNull(c.ui.value.held)
        assertEquals(FreeUpStep.READY, c.step)
        // And Done lets it go: it is not held for ever.
        c.perform(FreeUpAction.MOVE)
        waitFor("the confirm again") { c.ui.value.confirming }
        c.dismiss()
        assertNull(c.ui.value.held)
        assertNull(c.ui.value.putBack)
    }

    @Test
    fun aPutBackNoteThatSaysHowManyAreStillInTrashIsLeftBehindWhenTheTrashChangedMeanwhile() {
        openReady()
        movesTo(MoveResult(MoveEnd.STOPPED, moved = 200, movedBytes = 1, notMoved = 9_590, batch = "m1"))
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null && c.ui.value.resultInTrash >= 0 }
        engine.putBackAnswer = 120
        engine.putBackStill = 80
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the note") { c.ui.value.putBack != null && !c.ui.value.busy }
        assertEquals(80, c.ui.value.putBack!!.left)
        c.perform(FreeUpAction.GO_ON)
        waitFor("the confirm") { c.ui.value.confirming }
        // Some of the 80 were restored in the Trash screen meanwhile: "80 items are still in Trash." would be false.
        engine.summaryAnswer = aSummary(verified = 9_590, verifiedBytes = 1, inTrash = 30, inTrashBytes = 1)
        c.refresh()
        waitFor("fewer in Trash") { c.ui.value.summary.inTrash == 30 }
        c.cancelMove()
        assertEquals("the result stays: there is still something in Trash", "m1", c.ui.value.result?.batch)
        assertNull(c.ui.value.putBack)
        // What the Trash held when the result was first read stays its baseline, so the page can see that it is not the move's figure now.
        assertEquals(200, c.ui.value.resultInTrash)
    }

    @Test
    fun aSecondTapOnGoOnBeforeTheChoicesCameBackKeepsTheResultPutAside() {
        openReady()
        movesTo(MoveResult(MoveEnd.STOPPED, moved = 200, movedBytes = 1, notMoved = 9_590, batch = "m1"))
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null && c.ui.value.resultInTrash >= 0 }
        val gate = CompletableDeferred<Unit>()
        engine.savedOptionsGate = gate
        c.perform(FreeUpAction.GO_ON)
        c.perform(FreeUpAction.GO_ON)
        gate.complete(Unit)
        waitFor("the confirm") { c.ui.value.confirming }
        assertEquals("the second tap did not put the first one's nothing aside", "m1", c.ui.value.held?.result?.batch)
        c.cancelMove()
        assertEquals("m1", c.ui.value.result?.batch)
    }

    @Test
    fun theResultPutAsideForAConfirmIsLetGoOnlyByMoveAndDone() {
        confirmOverAStoppedResult()
        // Move: while it runs nothing of the old result is on the page, and when it ends its own result replaces what was put aside.
        val gate = CompletableDeferred<Unit>()
        movesTo(MoveResult(MoveEnd.DONE, moved = 10, movedBytes = 1, notMoved = 100, batch = "m2"), gate)
        c.confirmMove()
        assertEquals(FreeUpStep.MOVING, c.step)
        assertNull(c.ui.value.result)
        assertNull(c.ui.value.held)
        gate.complete(Unit)
        waitFor("the second result") { c.ui.value.result?.batch == "m2" }
        assertNull(c.ui.value.held)
        c.cancelMove()
        assertEquals("a cancel with no confirm brings nothing back", "m2", c.ui.value.result?.batch)
        // Done while the confirm is up: the confirm closes and nothing comes back.
        c.perform(FreeUpAction.GO_ON)
        waitFor("the confirm again") { c.ui.value.confirming }
        assertEquals("m2", c.ui.value.held?.result?.batch)
        c.dismiss()
        assertNull(c.ui.value.held)
        assertNull(c.ui.value.result)
        assertFalse(c.ui.value.confirming)
        c.cancelMove()
        assertNull("a cancel after Done brings nothing back", c.ui.value.result)
        // No result: none is put aside.
        engine.summaryAnswer = ready
        c.refresh()
        waitFor("ready again") { c.ui.value.summary.verified > 0 }
        c.askMove()
        waitFor("the confirm") { c.ui.value.confirming }
        assertNull("no result was there: none is put aside", c.ui.value.held)
        c.cancelMove()
        assertNull(c.ui.value.result)
    }

    @Test
    fun aPutBackThatEndsTheResultSaysAgainThatPhotosChangedAndTheWarningStaysUntilDone() {
        openReady()
        movesTo(MoveResult(MoveEnd.DONE, moved = 200, movedBytes = 1, changed = 2, batch = "m1"))
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null && c.ui.value.resultInTrash >= 0 }
        engine.putBackAnswer = 200
        engine.putBackStill = 0
        engine.summaryAnswer = aSummary(verified = 0)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the note") { c.ui.value.putBack != null && !c.ui.value.busy }
        assertNull("it ended the result", c.ui.value.result)
        val note = c.ui.value.putBack!!
        assertEquals("Put back 200 items.\n" + FreeUpText.changedAfterCheck(2, US), note.text)
        assertEquals(2, note.changed)
        val shown = FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Note>().single { it.text == note.text }
        assertEquals(NoteTone.WARNING, shown.tone)
        // A put back that leaves some keeps the result, whose own warning says it: not said twice.
        c.dismiss()
        openReady()
        movesTo(MoveResult(MoveEnd.DONE, moved = 200, movedBytes = 1, changed = 2, batch = "m3"))
        c.askMove()
        c.confirmMove()
        waitFor("the second result") { c.ui.value.result?.batch == "m3" && c.ui.value.resultInTrash >= 0 }
        engine.putBackAnswer = 120
        engine.putBackStill = 80
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the second note") { c.ui.value.putBack != null && !c.ui.value.busy }
        assertEquals("m3", c.ui.value.result?.batch)
        assertEquals(0, c.ui.value.putBack!!.changed)
        assertFalse(c.ui.value.putBack!!.text.contains("changed"))
    }

    @Test
    fun aPutBackThatEndsAResultWithNoChangedPhotosSaysNothingOfThem() {
        withMoveResult()
        engine.putBackAnswer = 9_790
        engine.summaryAnswer = aSummary()
        c.perform(FreeUpAction.PUT_BACK)
        assertEquals("Put back 9,790 items.", c.ui.value.putBack?.text)
        assertEquals(0, c.ui.value.putBack?.changed)
    }

    @Test
    fun theButtonsThatLeaveTheScreenAreLeftToTheScreen() {
        val leaving = setOf(
            FreeUpAction.OPEN_TRASH, FreeUpAction.SHOW_THEM, FreeUpAction.FREED_UP, FreeUpAction.BACK_UP_PHOTOS, FreeUpAction.BACK_UP_NOW,
            FreeUpAction.OPEN_VAULT, FreeUpAction.SETTINGS_PAGE, FreeUpAction.ALLOW_LOCATION, FreeUpAction.ALLOW_MEDIA_MANAGEMENT, FreeUpAction.DRIVES,
        )
        openReady()
        for (a in FreeUpAction.entries) {
            val handled = c.perform(a)
            assertEquals("$a", a !in leaving, handled)
            c.cancelMove()
            c.dismiss()
        }
    }

    @Test
    fun theNoMatchAndFreedListsComeFromTheEngine() = runBlocking {
        engine.noMatchList = listOf(record(1, com.markfoundry.gallery.freeup.FreeUpState.NO_MATCH))
        engine.freedList = listOf(record(2), record(3))
        assertEquals(1, c.noMatches()!!.size)
        assertEquals(2, c.freed()!!.size)
    }

    @Test
    fun aStopFromOneMoveDoesNotStopTheNext() {
        openReady()
        val starts = ArrayList<Boolean>()
        val gate = CompletableDeferred<Unit>()
        engine.moveAnswer = { _, stop, _ ->
            starts += stop()
            gate.await()
            MoveResult(MoveEnd.STOPPED, notMoved = 9_790, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        c.requestStop()
        gate.complete(Unit)
        assertEquals(MoveEnd.STOPPED, c.ui.value.result!!.end)
        engine.moveAnswer = { _, stop, _ ->
            starts += stop()
            MoveResult(MoveEnd.DONE, moved = 1, batch = "m2")
        }
        c.askMove()
        c.confirmMove()
        assertEquals("the second move starts with no stop asked", listOf(false, false), starts)
    }

    @Test
    fun theMoveStartsAtZeroOfTheNumberChecked() {
        openReady()
        engine.moveAnswer = { _, _, _ -> CompletableDeferred<Unit>().await().let { MoveResult(MoveEnd.DONE) } }
        c.askMove()
        c.confirmMove()
        assertEquals(MoveRun(0, 9_790), c.ui.value.move)
    }

    @Test
    fun doneClosesTheConfirmToo() {
        openReady()
        c.askMove()
        assertTrue(c.ui.value.confirming)
        c.perform(FreeUpAction.DONE)
        assertFalse(c.ui.value.confirming)
        c.confirmMove()
        assertEquals(0, engine.count("move"))
    }

    @Test
    fun theConfirmDoesNothingWhileAnotherStepIsBusy() {
        engine.summaryAnswer = aSummary(verified = 9_790, verifiedBytes = 41_000_000_000L, backUpAgain = 5)
        c.open()
        val gate = CompletableDeferred<Unit>()
        engine.backUpAgainGate = gate
        c.askMove()
        c.perform(FreeUpAction.BACK_UP_AGAIN)
        assertTrue(c.ui.value.busy)
        c.confirmMove()
        assertEquals(0, engine.count("move"))
        gate.complete(Unit)
    }

    // ---- Round 2 of the review: the confirm after a result ----

    private fun confirmOf(): FreeUpConfirm? = FreeUpPages.of(c.ui.value, US, UTC).confirm

    @Test
    fun theButtonsOfAnEndingBuildTheConfirmThroughTheReadyPageAndTheMoveThenNeedsItsTap() {
        val endings = listOf(
            MoveEnd.DECLINED to FreeUpAction.MOVE,
            MoveEnd.STOPPED to FreeUpAction.GO_ON,
            MoveEnd.COULD_NOT_ASK to FreeUpAction.TRY_AGAIN,
        )
        for ((end, button) in endings) {
            val engine = FakeFreeUpEngine()
            val c = controller(engine)
            engine.summaryAnswer = ready
            c.open()
            engine.moveAnswer = { _, _, _ -> MoveResult(end, notMoved = 9_790, batch = "m1") }
            c.askMove()
            c.confirmMove()
            val page = FreeUpPages.of(c.ui.value, US, UTC)
            assertEquals("$end", FreeUpStep.RESULT, page.step)
            val shown = page.blocks.filterIsInstance<FreeUpBlock.Note>().flatMap { it.actions }.map { it.action }
            assertTrue("$end shows $button", button in shown)
            c.perform(button)
            val after = FreeUpPages.of(c.ui.value, US, UTC)
            assertEquals("$end: the Ready page", FreeUpStep.READY, after.step)
            assertEquals("Move 9,790 items to Trash?", after.confirm!!.title)
            assertNull("the result is let go", c.ui.value.result)
            assertEquals("no photo moved on that tap", 1, engine.count("move"))
            c.perform(FreeUpAction.CONFIRM_MOVE)
            assertEquals("$end: the confirm's own button moves", 2, engine.count("move"))
        }
    }

    @Test
    fun askingWithNothingCheckedLeavesTheResultAndEverythingElseAsItWas() {
        openReady()
        movesTo(MoveResult(MoveEnd.DONE, moved = 9_790, movedBytes = 41_000_000_000L, trashEndsSec = 1_800_000_000L, batch = "m1"))
        c.askMove()
        c.confirmMove()
        assertEquals(0, c.ui.value.summary.verified)
        assertEquals(FreeUpStep.RESULT, c.step)
        val before = c.ui.value
        // The engine now holds other choices than the page's memory of them: an ask that went on would take them (the confirm says what they include).
        engine.savedOptionsAnswer = FreeUpOptions(ageDays = 90)
        c.askMove()
        assertEquals("nothing is checked, so there is nothing to ask about", before, c.ui.value)
    }

    @Test
    fun askingWhileAMoveRunsChangesNothing() {
        openReady()
        engine.backUpAgainAnswer = 3
        val gate = CompletableDeferred<Unit>()
        engine.moveAnswer = { _, _, _ -> gate.await().let { MoveResult(MoveEnd.DONE, moved = 1, batch = "m1") } }
        c.askMove()
        c.confirmMove()
        c.perform(FreeUpAction.BACK_UP_AGAIN)
        waitFor("the notice") { c.ui.value.notice != null && !c.ui.value.busy }
        val before = c.ui.value
        c.askMove()
        assertEquals("a move is running: the ask does nothing, not even to the notice", before, c.ui.value)
        gate.complete(Unit)
    }

    @Test
    fun aCancelledConfirmAfterAResultGivesTheResultBackWithNoConfirm() {
        openReady()
        movesTo(MoveResult(MoveEnd.DECLINED, notMoved = 9_790, batch = "m1"))
        c.askMove()
        c.confirmMove()
        c.perform(FreeUpAction.MOVE)
        assertTrue(confirmOf() != null)
        c.perform(FreeUpAction.CANCEL_MOVE)
        assertNull(confirmOf())
        // The result is what shows again (the Move button is under its note); Done is what leads to Ready.
        assertEquals(FreeUpStep.RESULT, c.step)
        c.perform(FreeUpAction.DONE)
        assertEquals(FreeUpStep.READY, c.step)
    }

    @Test
    fun aConfirmHiddenByACheckIsGoneAndDoesNotComeBackWhenTheCheckEnds() {
        openReady()
        c.askMove()
        assertTrue(confirmOf() != null)
        engine.check.value = checking()
        assertEquals(FreeUpStep.CHECKING, c.step)
        assertFalse("the confirm went with the page that showed it", c.ui.value.confirming)
        engine.check.value = FreeUpCheckState(lastEnd = CheckEnd.DONE)
        waitFor("Ready again") { c.step == FreeUpStep.READY }
        assertNull("it comes back only for a tap", confirmOf())
    }

    @Test
    fun aConfirmForCopiesThatRanOutIsNotAskedAgainWhenOthersAreChecked() {
        openReady()
        c.askMove()
        engine.summaryAnswer = aSummary()
        c.refresh()
        waitFor("nothing checked is left") { c.ui.value.summary.verified == 0 }
        assertFalse(c.ui.value.confirming)
        engine.summaryAnswer = ready
        c.refresh()
        waitFor("copies checked again") { c.ui.value.summary.verified > 0 }
        assertNull(confirmOf())
    }

    @Test
    fun askingFromAPageThatIsNotReadyAsksNothingAndKeepsTheResult() {
        openReady()
        movesTo(MoveResult(MoveEnd.DECLINED, notMoved = 9_790, batch = "m1"))
        c.askMove()
        c.confirmMove()
        engine.check.value = checking()
        c.askMove()
        assertFalse(c.ui.value.confirming)
        assertEquals("the check is what shows", FreeUpStep.CHECKING, c.step)
    }

    // ---- Settling again, and waiting for Android ----

    @Test
    fun photosWaitingForAndroidAreReadAgainUntilTheyHaveSettled() {
        engine.summaryAnswer = aSummary(moving = 3)
        val c = controller(engine, settleEveryMs = 15)
        c.open()
        waitFor("a few settles") { engine.recovered >= 3 }
        assertEquals(3, c.ui.value.summary.moving)
        assertTrue("no settle asks for a restore", engine.recoveredWith.all { it == null })
        engine.summaryAnswer = aSummary(inTrash = 3, inTrashBytes = 3)
        waitFor("the settled numbers") { c.ui.value.summary.moving == 0 && c.ui.value.summary.inTrash == 3 }
        val n = engine.recovered
        Thread.sleep(120)
        assertTrue("it stops once nothing waits", engine.recovered - n <= 1)
        c.close()
    }

    @Test
    fun theReadingAgainIsBoundedAndStopsWhenTheScreenIsLeft() {
        engine.summaryAnswer = aSummary(moving = 3)
        val bounded = controller(engine, settleEveryMs = 10, maxSettleReads = 3)
        bounded.open()
        waitFor("the last bounded read") { engine.recovered >= 4 }
        Thread.sleep(150)
        assertEquals("the first settle and three more, no more", 4, engine.recovered)
        bounded.close()

        val other = FakeFreeUpEngine().also { it.summaryAnswer = aSummary(moving = 2) }
        val left = controller(other, settleEveryMs = 20)
        left.open()
        waitFor("a read") { other.recovered >= 2 }
        left.close()
        val n = other.recovered
        Thread.sleep(150)
        assertTrue("nothing is read after leaving", other.recovered - n <= 1)
    }

    // ---- Go on after a restart ----

    @Test
    fun goOnOnReadyShowsTheChoicesAndStartsNoCheckFromForgottenOnes() {
        engine.summaryAnswer = ready
        engine.check.value = FreeUpCheckState(lastEnd = CheckEnd.DESTINATION_GONE)
        c.open()
        waitFor("the ending") { c.ui.value.check.lastEnd == CheckEnd.DESTINATION_GONE }
        val page = FreeUpPages.of(c.ui.value, US, UTC)
        assertEquals(FreeUpStep.READY, page.step)
        assertTrue(page.blocks.filterIsInstance<FreeUpBlock.Note>().flatMap { it.actions }.any { it.action == FreeUpAction.GO_ON })
        c.perform(FreeUpAction.GO_ON)
        assertNull("no check from the first choices, which are not the ones it was started with", engine.startedWith)
        assertEquals(FreeUpStep.CHOOSE, c.step)
        assertTrue("the choices are shown", FreeUpPages.of(c.ui.value, US, UTC).blocks.contains(FreeUpBlock.Choices))
        c.setAge(90)
        c.perform(FreeUpAction.GO_ON)
        waitFor("the check") { engine.startedWith != null }
        assertEquals("a check from Choose uses what is shown there", 90, engine.startedWith!!.ageDays)
    }

    // ---- A move that gives no answer ----

    private fun headline(): String = FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Headline>().single().big

    /** The Put them back button of the page, or null when the page has none. */
    private fun putBackButton(): PageAction? =
        FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Buttons>().flatMap { listOfNotNull(it.primary) + it.secondary }.firstOrNull { it.action == FreeUpAction.PUT_BACK }

    private fun pageActions(): List<FreeUpAction> = FreeUpPages.of(c.ui.value, US, UTC).blocks.flatMap { b ->
        when (b) {
            is FreeUpBlock.Buttons -> listOfNotNull(b.primary) + b.secondary
            is FreeUpBlock.Note -> b.actions
            else -> emptyList()
        }
    }.map { it.action }

    private fun pageText(): String = FreeUpPages.of(c.ui.value, US, UTC).blocks.joinToString(" | ") {
        when (it) {
            is FreeUpBlock.Headline -> "${it.big} ${it.sub.orEmpty()}"
            is FreeUpBlock.Note -> it.text
            is FreeUpBlock.Text -> it.text
            else -> ""
        }
    }

    @Test
    fun aMoveThatThrewWhileSomeWaitForAndroidSaysSoOnlyWhileTheJournalSaysSo() {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            engine.summaryAnswer = aSummary(inTrash = 120, inTrashBytes = 5_000, trashEndsSec = 1_800_000_000L, moving = 30)
            throw java.io.IOException("the system stopped it")
        }
        c.askMove()
        c.confirmMove()
        val r = c.ui.value.result!!
        assertEquals(MoveEnd.NO_ANSWER, r.end)
        // No count is worked out from a difference of two reads of the journal.
        assertEquals(0, r.moved)
        assertEquals(0, r.waiting)
        assertEquals("30 are waiting for Android now", FreeUpText.WAITING_FOR_ANDROID, headline())
        assertEquals(FreeUpText.MOVE_STOPPED_NOTE, c.ui.value.let { FreeUpPages.of(it, US, UTC).blocks.filterIsInstance<FreeUpBlock.Note>().single().text })
        // The user taps Allow: the records go IN_TRASH and nothing waits. The page must not go on saying it does.
        engine.summaryAnswer = aSummary(inTrash = 150, inTrashBytes = 6_000, moving = 0)
        c.refresh()
        waitFor("the read") { c.ui.value.summary.moving == 0 }
        assertEquals(FreeUpText.MOVE_STOPPED, headline())
        assertFalse(pageText(), pageText().contains("aiting"))
        assertNotNull("the result stays until Done", c.ui.value.result)
    }

    @Test
    fun aMoveThatThrewClaimsNoCountOfWhatIsInTrashAndStaysTrueWhenTheJournalChanges() {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            engine.summaryAnswer = aSummary(inTrash = 120, inTrashBytes = 5_000)
            throw java.io.IOException("x")
        }
        c.askMove()
        c.confirmMove()
        assertEquals(FreeUpText.MOVE_STOPPED, headline())
        assertFalse(pageText(), pageText().contains("120"))
        assertTrue(pageText(), pageText().contains(FreeUpText.MOVE_STOPPED_NOTE))
        // The user opens Trash and restores or empties: the journal now holds nothing in Trash, and the words are as true as before.
        engine.summaryAnswer = aSummary(inTrash = 0, moving = 0)
        c.refresh()
        waitFor("the read") { c.ui.value.summary.inTrash == 0 }
        assertEquals(FreeUpText.MOVE_STOPPED, headline())
        assertFalse(pageText(), pageText().contains("120"))
        assertEquals(FreeUpAction.OPEN_TRASH, FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Buttons>().single().primary!!.action)
    }

    @Test
    fun aMoveThatThrewSaysNothingOfNothingNewEvenWhenTheSettleTurnedInTrashIntoFreedOrTheReadFailed() {
        engine.summaryAnswer = aSummary(verified = 100, verifiedBytes = 1, inTrash = 40, inTrashBytes = 4_000)
        c.open()
        // The move settles first, and that can turn what was IN_TRASH into FREED: the journal then holds less than at the tap, though
        // this move's photos are in Trash. A difference would have said nothing new.
        engine.moveAnswer = { _, _, _ ->
            engine.summaryAnswer = aSummary(verified = 75, verifiedBytes = 1, inTrash = 0)
            throw java.io.IOException("x")
        }
        c.askMove()
        c.confirmMove()
        assertEquals(FreeUpText.MOVE_STOPPED, headline())
        assertFalse(pageText(), pageText().contains("Nothing new"))
        assertTrue(pageText(), pageText().contains("may be in Trash now"))
        // The same when the read after the throw fails.
        c.dismiss()
        engine.summaryAnswer = aSummary(verified = 100, verifiedBytes = 1, inTrash = 40, inTrashBytes = 4_000)
        c.refresh()
        waitFor("the read") { c.ui.value.summary.inTrash == 40 }
        engine.moveAnswer = { _, _, _ ->
            engine.throwOn += "summary"
            throw java.io.IOException("x")
        }
        c.askMove()
        c.confirmMove()
        assertEquals(FreeUpText.MOVE_STOPPED, headline())
        assertTrue(pageText(), pageText().contains("may be in Trash now"))
    }

    @Test
    fun aMoveThatThrewWithBothReadsAfterItFailingIsNotWaitingForAndroidFromTheJournalOfBeforeTheMove() {
        // Photos were waiting before this move, and the page holds that journal.
        engine.summaryAnswer = aSummary(verified = 100, verifiedBytes = 1, moving = 30)
        c.open()
        assertEquals(30, c.ui.value.summary.moving)
        engine.moveAnswer = { _, _, _ ->
            engine.throwOn += "summary"
            throw java.io.IOException("x")
        }
        c.askMove()
        c.confirmMove()
        assertTrue(c.ui.value.moveFailed)
        assertEquals("no read after the move has succeeded", -1, c.ui.value.resultInTrash)
        assertEquals(FreeUpText.MOVE_STOPPED, headline())
        assertTrue(pageText(), pageText().contains(FreeUpText.MOVE_STOPPED_NOTE))
        assertFalse(pageText(), pageText().contains("Waiting for Android"))
        // The next read that works shows photos waiting now, and the page says so.
        engine.throwOn.clear()
        engine.summaryAnswer = aSummary(verified = 100, verifiedBytes = 1, moving = 12)
        c.refresh()
        waitFor("the read") { c.ui.value.resultInTrash >= 0 && c.ui.value.summary.moving == 12 }
        assertEquals(FreeUpText.WAITING_FOR_ANDROID, headline())
        assertTrue(pageText(), pageText().contains(FreeUpText.MOVE_STOPPED_NOTE))
    }

    @Test
    fun aMoveWithNoAnswerAndNothingInTrashYetIsWaitingNotNothingMoved() {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            engine.summaryAnswer = aSummary(moving = 30)
            throw IllegalStateException("x")
        }
        c.askMove()
        c.confirmMove()
        assertEquals("Waiting for Android", headline())
        movesTo(MoveResult(MoveEnd.NO_ANSWER, waiting = 5))
        val ends = engine.moveAnswer
        engine.moveAnswer = { r, st, rep -> ends(r, st, rep).also { engine.summaryAnswer = engine.summaryAnswer.copy(moving = 5) } }
        openReady()
        c.perform(FreeUpAction.DONE)
        c.askMove()
        c.confirmMove()
        assertEquals("Waiting for Android", headline())
        assertFalse(FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Headline>().any { it.big.contains("Nothing") })
    }

    // ---- Leaving mid-move ----

    @Test
    fun backWhileMovingStopsAfterTheBatchAndIsHandledAndOtherwiseIsLeftAlone() {
        openReady()
        assertFalse("not moving: the screen leaves", c.back())
        val gate = CompletableDeferred<Unit>()
        var stopSeen = false
        engine.moveAnswer = { _, stop, _ ->
            gate.await()
            stopSeen = stop()
            engine.summaryAnswer = aSummary(verified = 9_590, verifiedBytes = 1, inTrash = 200, inTrashBytes = 1)
            MoveResult(MoveEnd.STOPPED, moved = 200, notMoved = 9_590, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        assertTrue("moving: Back is the stop", c.back())
        assertTrue(c.ui.value.move!!.stopping)
        gate.complete(Unit)
        assertTrue("the engine was told to stop", stopSeen)
        assertEquals(MoveEnd.STOPPED, c.ui.value.result!!.end)
    }

    // ---- Photo locations ----

    @Test
    fun locationAccessOffIsAskedForHereThenSentToTheSettingsPageWhenAndroidWillNotAsk() {
        engine.offerAnswer = null
        engine.refusalAnswer = FreeUpRefusal.LOCATION_ACCESS_OFF
        c.open()
        fun actions() = FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Note>().flatMap { it.actions }.map { it.action }
        assertEquals(listOf(FreeUpAction.ALLOW_LOCATION), actions())
        assertFalse("the screen shows the dialog", c.perform(FreeUpAction.ALLOW_LOCATION))
        c.locationAnswered(false)
        waitFor("asked again") { engine.count("refusal") >= 2 }
        assertEquals(listOf(FreeUpAction.SETTINGS_PAGE), actions())
        engine.refusalAnswer = null
        engine.offerAnswer = anOffer()
        c.locationAnswered(true)
        waitFor("not blocked") { c.step != FreeUpStep.BLOCKED }
        assertEquals(FreeUpStep.CHOOSE, c.step)
        assertFalse(c.ui.value.locationAsked)
    }

    @Test
    fun aMoveThatLostLocationAccessOffersToAllowItAndLetsItsResultGoWhenAllowed() {
        openReady()
        movesTo(MoveResult(MoveEnd.LOCATION_ACCESS_LOST, notMoved = 9_790, batch = "m1"))
        c.askMove()
        c.confirmMove()
        val shown = FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Note>().flatMap { it.actions }.map { it.action }
        assertEquals(listOf(FreeUpAction.ALLOW_LOCATION), shown)
        c.locationAnswered(true)
        waitFor("the result is let go") { c.ui.value.result == null }
        assertEquals(FreeUpStep.READY, c.step)
    }

    // ---- Put them back, said as it was ----

    private fun movedTwoHundred() {
        openReady()
        movesTo(MoveResult(MoveEnd.DONE, moved = 200, movedBytes = 1, batch = "m1"))
        c.askMove()
        c.confirmMove()
    }

    @Test
    fun aPutBackOfFewerThanWereMovedAndNoneLeftInTrashSaysHowManyAndNeverAll() {
        movedTwoHundred()
        engine.putBackAnswer = 120
        engine.putBackGone = 80
        engine.summaryAnswer = aSummary()
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the notice") { c.ui.value.putBack != null }
        assertEquals(
            "Put back 120 of 200 items.\n80 could not be put back: they were deleted from Trash, or put there again later. A deleted one has its only copy on Backup SSD, as last checked.",
            c.ui.value.putBack?.text,
        )
        // None is left in Trash to put back (the rest changed or are gone), so there is nothing to offer again.
        assertNull(c.ui.value.result)
    }

    @Test
    fun aPutBackThatLeavesSomeInTrashKeepsTheResultAndItsButtonSoTheRestCanBePutBackAgain() {
        movedTwoHundred()
        // Android takes 200 at a time: 120 came out of 200 here, 80 are still in Trash.
        engine.putBackAnswer = 120
        engine.putBackStill = 80
        engine.summaryAnswer = aSummary(inTrash = 80, inTrashBytes = 1)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the notice") { c.ui.value.putBack != null }
        assertEquals("Put back 120 of 200 items.\n80 are still in Trash. Tap Put them back again for them.", c.ui.value.putBack?.text)
        assertEquals("the result stays", "m1", c.ui.value.result?.batch)
        val page = FreeUpPages.of(c.ui.value, US, UTC)
        val headline = page.blocks.filterIsInstance<FreeUpBlock.Headline>().single()
        assertTrue("the figure is what is in Trash now, not the move's: ${headline.sub}", headline.sub!!.contains("is in Trash now"))
        assertTrue("the words are on the page", page.blocks.filterIsInstance<FreeUpBlock.Note>().any { it.text == c.ui.value.putBack?.text })
        assertTrue("and the way to the rest", page.blocks.filterIsInstance<FreeUpBlock.Buttons>().any { b -> b.secondary.any { it.action == FreeUpAction.PUT_BACK } })
        // A second tap asks the engine again, for the same batch.
        engine.putBackStill = 0
        engine.putBackAnswer = 80
        engine.summaryAnswer = aSummary()
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the second put back") { engine.count("putBack:m1") == 2 }
        waitFor("the result is let go") { c.ui.value.result == null }
    }

    @Test
    fun aPutBackOfItemsAlreadyGoneSaysSoAndOffersNoMorePutBack() {
        movedTwoHundred()
        engine.putBackAnswer = 150
        engine.putBackGone = 50
        engine.summaryAnswer = aSummary()
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the notice") { c.ui.value.putBack != null }
        assertEquals("Put back 150 of 200 items.\n50 could not be put back: they were deleted from Trash, or put there again later. A deleted one has its only copy on Backup SSD, as last checked.", c.ui.value.putBack?.text)
        assertNull("nothing is left in Trash to put back", c.ui.value.result)
        assertEquals(FreeUpStep.CHOOSE, c.step)
    }

    @Test
    fun aPutBackWithSomeGoneAndSomeStillInTrashKeepsTheButtonAndSaysBoth() {
        movedTwoHundred()
        engine.putBackAnswer = 100
        engine.putBackGone = 40
        engine.putBackStill = 60
        engine.summaryAnswer = aSummary(inTrash = 60, inTrashBytes = 1)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the notice") { c.ui.value.putBack != null }
        assertEquals("Put back 100 of 200 items.\n40 could not be put back: they were deleted from Trash, or put there again later. A deleted one has its only copy on Backup SSD, as last checked.\n60 are still in Trash. Tap Put them back again for them.", c.ui.value.putBack?.text)
        assertEquals("m1", c.ui.value.result?.batch)
        val page = FreeUpPages.of(c.ui.value, US, UTC)
        assertTrue(page.blocks.filterIsInstance<FreeUpBlock.Buttons>().any { b -> b.secondary.any { it.action == FreeUpAction.PUT_BACK } })
        // Only gone and put back, nothing still in Trash: the button goes with the result.
        engine.putBackAnswer = 60
        engine.putBackGone = 0
        engine.putBackStill = 0
        engine.summaryAnswer = aSummary()
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the result is let go") { c.ui.value.result == null }
    }

    @Test
    fun aPutBackThatPutBackNothingSaysTheyAreStillInTrashAndKeepsTheButton() {
        movedTwoHundred()
        engine.putBackAnswer = 0
        engine.putBackStill = 200
        engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 1)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the notice") { c.ui.value.putBack != null }
        assertEquals("Nothing was put back yet.\n200 items are still in Trash. Tap Put them back to try again.", c.ui.value.putBack?.text)
        assertEquals("m1", c.ui.value.result?.batch)
    }

    @Test
    fun theHeadlineUsesTheEnginesCountOfThisMovesItemsStillInTrashEvenWhenOlderOnesAreThereToo() {
        movedTwoHundred()
        // 150 of this move's 200 came back, 50 are left; older items make the journal count 260, which is not fewer than 200.
        engine.putBackAnswer = 150
        engine.putBackStill = 50
        engine.summaryAnswer = aSummary(inTrash = 260, inTrashBytes = 1_300_000_000L, trashEndsSec = 1_800_000_000L)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the notice") { c.ui.value.putBack != null }
        val sub = FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Headline>().single().sub!!
        // The journal's 1.3 GB includes older items and is more than the move's own: no figure; the count of this move's items is the headline.
        assertEquals("200 were moved to Trash.", sub)
        assertEquals("50 items are still in Trash.", headlineBig())
        // A busy engine on the next tap says nothing of the items: the count of the tap before stays.
        engine.putBackBusy = true
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the busy notice") { c.ui.value.putBack?.text == "Free up space is busy. Try again in a moment." }
        assertEquals(50, c.ui.value.putBack?.left)
        assertEquals("50 items are still in Trash.", headlineBig())
    }

    @Test
    fun aPutBackWhileTheEngineIsBusyAsksToTryAgainAndKeepsTheResult() {
        movedTwoHundred()
        engine.putBackBusy = true
        engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 1)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the notice") { c.ui.value.putBack != null }
        assertEquals("Free up space is busy. Try again in a moment.", c.ui.value.putBack?.text)
        assertEquals("m1", c.ui.value.result?.batch)
        assertFalse(c.ui.value.busy)
    }

    // ---- The choices of the last time ----

    @Test
    fun theLastChoicesFillTheOptionsAndAreWhatTheConfirmSaysAfterARestart() {
        engine.savedOptionsAnswer = FreeUpOptions(ageDays = 90, kinds = FreeUpKinds.PHOTOS, includeFavourites = true)
        engine.summaryAnswer = ready
        c.open()
        assertEquals(FreeUpOptions(ageDays = 90, kinds = FreeUpKinds.PHOTOS, includeFavourites = true), c.ui.value.options)
        assertEquals("the offer is asked with them", 90, engine.offeredFor.first().ageDays)
        c.askMove()
        val confirm = FreeUpPages.of(c.ui.value, US, UTC).confirm!!.text
        assertTrue("the confirm names favourites as the check did: $confirm", "This includes favourites." in confirm)
    }

    @Test
    fun aChoiceMadeBeforeTheFirstReadIsNotOverwrittenByTheLastOnes() {
        engine.savedOptionsAnswer = FreeUpOptions(ageDays = 90)
        val gate = CompletableDeferred<Unit>()
        engine.savedOptionsGate = gate
        c.open()
        c.setAge(365)
        gate.complete(Unit)
        waitFor("loaded") { c.ui.value.loaded }
        assertEquals(365, c.ui.value.options.ageDays)
    }

    @Test
    fun theLastChoicesReadLateNeverReplaceWhatACheckOfThisProcessWasStartedWith() {
        // A slow read of the saved choices: the user chooses and checks first. What the confirm says was included is what THIS check had.
        engine.savedOptionsAnswer = FreeUpOptions(ageDays = 90, includeFavourites = true)
        val gate = CompletableDeferred<Unit>()
        engine.savedOptionsGate = gate
        engine.summaryAnswer = ready
        c.open()
        c.setAge(365)
        c.check()
        waitFor("the check") { engine.startedWith != null }
        assertEquals(FreeUpOptions(ageDays = 365), engine.startedWith)
        gate.complete(Unit)
        waitFor("the saved choices are read") { engine.count("offer") >= 2 }
        waitFor("Ready") { c.step == FreeUpStep.READY }
        assertEquals(FreeUpOptions(ageDays = 365), c.ui.value.checkedWith)
        c.askMove()
        val text = FreeUpPages.of(c.ui.value, US, UTC).confirm!!.text
        assertFalse("the late saved choices said favourites were included: $text", text.contains("This includes favourites."))
    }

    @Test
    fun theLastChoicesAreReadOncePerProcessNotOnEveryOpen() {
        engine.savedOptionsAnswer = FreeUpOptions(ageDays = 90)
        c.open()
        c.setAge(30)
        c.open()
        assertEquals(30, c.ui.value.options.ageDays)
    }

    @Test
    fun noSavedChoicesLeavesTheDefaultsAndAskedNothingMore() {
        engine.savedOptionsAnswer = null
        c.open()
        assertEquals(FreeUpOptions(), c.ui.value.options)
        assertNull(c.ui.value.checkedWith)
    }

    // ---- Round 5: what a put back said is kept only while it is true ----

    @Test
    fun whatAPutBackSaidGoesWithItsResultWhenTrashIsEmptiedMeanwhile() {
        movedTwoHundred()
        engine.putBackAnswer = 120
        engine.putBackStill = 80
        engine.summaryAnswer = aSummary(inTrash = 80, inTrashBytes = 1)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the put back") { c.ui.value.putBack != null && !c.ui.value.busy }
        assertEquals("80 are still in Trash", 80, c.ui.value.putBack?.left)
        // Open Trash, Empty Trash, Back: the screen reads again and nothing of the move is in Trash.
        engine.summaryAnswer = aSummary()
        c.open()
        waitFor("the result is let go") { c.ui.value.result == null }
        assertNull("the words about the 80 go with the result", c.ui.value.putBack)
        val texts = FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Note>().map { it.text }
        assertFalse(texts.toString(), texts.any { it.contains("still in Trash") })
    }

    @Test
    fun whatAPutBackSaidGoesWhenTheJournalIsNotWhatItWasThenAndTheHeadlineStandsAlone() {
        movedTwoHundred()
        // Older items are in Trash too: 260. 150 of this move's came back, 50 are left.
        engine.putBackAnswer = 150
        engine.putBackStill = 50
        engine.summaryAnswer = aSummary(inTrash = 260, inTrashBytes = 1_300_000_000L, trashEndsSec = 1_800_000_000L)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the put back") { c.ui.value.putBack != null && !c.ui.value.busy }
        assertEquals("200 were moved to Trash.", headlineSub())
        assertEquals("50 items are still in Trash.", headlineBig())
        // The 50 are deleted in the Trash screen: the result stays (older items are there), but "50 are still in Trash" is old.
        engine.summaryAnswer = aSummary(inTrash = 210, inTrashBytes = 1_000_000_000L, trashEndsSec = 1_800_000_000L)
        c.open()
        waitFor("the words go") { c.ui.value.putBack == null && c.ui.value.summary.inTrash == 210 }
        assertEquals("the result is still there", "m1", c.ui.value.result?.batch)
        assertNull("no figure, no count: the headline stands alone", headlineSub())
        assertEquals("Moved 200 items to Trash.", headlineBig())
    }

    private fun headlineBig(): String = FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Headline>().single().big

    private fun headlineSub(): String? = FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Headline>().single().sub

    @Test
    fun aRestoreInTheTrashScreenAfterAMoveMakesTheHeadlineStopSayingHowMuchWillBeFree() {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            // 400 older items were in Trash already: the journal counts 900 after this move of 500.
            engine.summaryAnswer = aSummary(inTrash = 900, inTrashBytes = 4_500_000_000L, trashEndsSec = 1_800_000_000L)
            MoveResult(MoveEnd.DONE, moved = 500, movedBytes = 2_500_000_000L, trashEndsSec = 1_800_000_000L, batch = "m9")
        }
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null && c.ui.value.resultInTrash == 900 }
        assertEquals("2.5 GB will be free when Trash is emptied. Android deletes these items by itself from 15 Jan.", headlineSub())
        // The user restores 400 of them in the Trash screen and comes back: older batches keep the journal's count above the 500.
        engine.summaryAnswer = aSummary(inTrash = 500, inTrashBytes = 2_500_000_000L, trashEndsSec = 1_800_000_000L)
        c.open()
        waitFor("the new count") { c.ui.value.summary.inTrash == 500 }
        assertNull("only \"Moved 500 items to Trash.\" is left", headlineSub())
    }

    @Test
    fun aResultThatEndedWithNoAnswerKeepsPutThemBackWhenTheLateAllowLandsAndPutsItsPhotosInTrash() {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            // One batch of 200 that waited out the engine's wait: nothing was seen in Trash, 200 are still with Android.
            engine.summaryAnswer = aSummary(moving = 200)
            MoveResult(MoveEnd.NO_ANSWER, waiting = 200, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null }
        assertEquals("Waiting for Android", headline())
        // A late Allow: Android moved them to Trash after all, and nothing waits.
        engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 1_000)
        c.open()
        waitFor("the read") { c.ui.value.summary.inTrash == 200 }
        assertEquals("the result and its button stay: these 200 are the move's", "m1", c.ui.value.result?.batch)
        assertEquals(FreeUpText.MAY_BE_IN_TRASH, headline())
        assertTrue(putBackButton()!!.enabled)
        assertEquals(FreeUpAction.OPEN_TRASH, FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Buttons>().single().primary!!.action)
        assertFalse(pageText(), pageText().contains("has not answered"))
        // Put them back finds the 200 by the move's id, and with all back the result is over.
        engine.putBackAnswer = 200
        engine.summaryAnswer = aSummary()
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("not busy") { !c.ui.value.busy && c.ui.value.putBack != null }
        assertEquals("Put back 200 items.", c.ui.value.putBack?.text)
        assertNull(c.ui.value.result)
    }

    @Test
    fun aResultThatEndedWithNoAnswerIsOverWhenNothingWaitsAndNothingCameToTrash() {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            engine.summaryAnswer = aSummary(moving = 200)
            MoveResult(MoveEnd.NO_ANSWER, waiting = 200, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null }
        // The dialog was never allowed: nothing waits and nothing is in Trash, so there is nothing for the result to say or to put back.
        engine.summaryAnswer = aSummary(verified = 200, verifiedBytes = 1)
        c.open()
        waitFor("the result is let go") { c.ui.value.result == null }
    }

    private fun aMoveEndsWithAndTheJournalThenHoldsNothing(answer: MoveResult) {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            engine.summaryAnswer = aSummary(moving = 5)
            answer
        }
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null }
        engine.summaryAnswer = aSummary(verified = 200, verifiedBytes = 1)
        c.open()
        waitFor("the result is let go") { c.ui.value.result == null }
    }

    @Test
    fun aResultThatMovedNothingIsOverOnceTheJournalHoldsNothingWhateverItSaidAboutAnswersAndWaiting() {
        // No answer with no photos waiting, and a move that stopped with some waiting: nothing of either is left to say or to put back.
        aMoveEndsWithAndTheJournalThenHoldsNothing(MoveResult(MoveEnd.NO_ANSWER, batch = "m1"))
        aMoveEndsWithAndTheJournalThenHoldsNothing(MoveResult(MoveEnd.STOPPED, waiting = 5, batch = "m2"))
    }

    @Test
    fun aMoveThatLostLocationAccessWithPhotosStillWaitingKeepsItsResultWhenLocationIsAllowed() {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            engine.summaryAnswer = aSummary(moving = 5)
            MoveResult(MoveEnd.LOCATION_ACCESS_LOST, waiting = 5, notMoved = 9_590, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null }
        c.locationAnswered(true)
        waitFor("the read") { c.ui.value.summary.moving == 5 && !c.ui.value.busy }
        assertEquals("5 wait for Android, and Put them back is for them", "m1", c.ui.value.result?.batch)
    }

    @Test
    fun aLateAllowOfTheSecondBatchLeavesNoFigureOfTheFirstBatchsBytesAfterAPutBackOfOnlyTheFirst() {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            // Two batches of 200: the first was allowed, the second waited out.
            engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 2_000, moving = 200)
            MoveResult(MoveEnd.NO_ANSWER, moved = 200, movedBytes = 2_000, waiting = 200, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null }
        // Allow lands: 400 in Trash. Put them back returns the first request's 200; the second is declined, so 200 are still there,
        // which is the count the result first saw: no change in the count says that the second batch's photos are the ones left.
        engine.summaryAnswer = aSummary(inTrash = 400, inTrashBytes = 4_000, moving = 0)
        c.refresh()
        waitFor("the read") { c.ui.value.summary.moving == 0 }
        engine.putBackAnswer = 200
        engine.putBackStill = 200
        engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 2_000, moving = 0)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("not busy") { !c.ui.value.busy && c.ui.value.putBack != null }
        assertEquals("m1", c.ui.value.result?.batch)
        assertNull(pageText(), headlineSub())
    }

    @Test
    fun aMoveThatLostLocationAccessAfterMovingSomeKeepsItsResultAndPutThemBackWhenLocationIsAllowed() {
        openReady()
        movesTo(MoveResult(MoveEnd.LOCATION_ACCESS_LOST, moved = 200, movedBytes = 1, notMoved = 9_590, batch = "m1"))
        c.askMove()
        c.confirmMove()
        c.locationAnswered(true)
        waitFor("the read") { c.ui.value.summary.inTrash == 200 && !c.ui.value.busy }
        assertEquals("200 are in Trash, and Put them back is for them", "m1", c.ui.value.result?.batch)
        assertTrue(putBackButton()!!.enabled)
    }

    @Test
    fun aSlowReadOfOlderChoicesNeverOverwritesTheNumbersOfNewerOnes() {
        val slow = CompletableDeferred<Unit>()
        engine.offerGateFor = { o -> if (o.ageDays == 30) slow else null }
        engine.offerFor = { o -> anOffer(count = if (o.ageDays == 90) 7 else 9) }
        engine.summaryAnswer = ready
        c.open()
        // 30 days is being read slowly; the user picks 90.
        c.setAge(90)
        waitFor("the 90 days") { c.ui.value.offer?.count == 7 }
        slow.complete(Unit)
        waitFor("the slow read ends") { engine.offeredFor.count { it.ageDays == 30 } >= 1 && c.ui.value.loaded }
        Thread.sleep(50)
        assertEquals("the 30-day numbers did not land last", 7, c.ui.value.offer?.count)
        assertEquals(90, c.ui.value.options.ageDays)
    }

    @Test
    fun aReadThatIsReplacedByANewerOneIsNotAFailedRead() {
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        engine.offerGateFor = { o -> if (o.ageDays == 30) first else second }
        engine.offerFor = { anOffer(count = 5) }
        engine.summaryAnswer = ready
        c.refresh()
        // The first read waits; the user picks 90 days, which replaces it (it is cancelled, not failed).
        c.setAge(90)
        assertFalse("nothing was read yet and nothing failed", c.ui.value.loaded)
        assertFalse(c.ui.value.couldNotRead)
        second.complete(Unit)
        waitFor("the newer read") { c.ui.value.offer?.count == 5 }
        assertFalse(c.ui.value.couldNotRead)
        first.complete(Unit)
    }

    @Test
    fun theConfirmSaysWhatTheEnginesSavedChoicesIncludeEvenWhenAnotherWindowChangedThem() {
        openReady()
        c.check()
        waitFor("the check") { engine.startedWith != null }
        // Another window of the app checked again with favourites: the engine keeps those, and a move uses them.
        engine.savedOptionsAnswer = FreeUpOptions(includeFavourites = true)
        waitFor("Ready") { c.step == FreeUpStep.READY }
        c.askMove()
        assertTrue(FreeUpPages.of(c.ui.value, US, UTC).confirm!!.text.contains("This includes favourites."))
    }

    @Test
    fun aFirstReadOfTheLastChoicesThatWasCancelledLeavesTheNextOneToFillThemIn() {
        engine.savedOptionsAnswer = FreeUpOptions(ageDays = 90)
        val gate = CompletableDeferred<Unit>()
        engine.savedOptionsGate = gate
        c.refresh()
        // A newer read replaces the first before it answered (it is cancelled).
        c.refresh()
        gate.complete(Unit)
        waitFor("loaded") { c.ui.value.loaded }
        assertEquals("the choices of the last check are the page's", 90, c.ui.value.options.ageDays)
    }

    // ---- Round 5: whatever the engine throws, the screen is not left busy and the app does not end ----

    private fun theScreenIsNotBusyAndSaysSoOnce() {
        waitFor("not busy") { !c.ui.value.busy }
        assertEquals("That did not work. Try again.", c.ui.value.notice)
    }

    @Test
    fun aPutBackThatThrowsLeavesTheScreenFreeAndTheResultToTryAgain() {
        movedTwoHundred()
        engine.throwOn += "putBack"
        c.perform(FreeUpAction.PUT_BACK)
        theScreenIsNotBusyAndSaysSoOnce()
        assertEquals("the result and its button stay", "m1", c.ui.value.result?.batch)
        engine.throwOn.clear()
        engine.putBackAnswer = 200
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the second try") { engine.count("putBack:m1") == 2 }
    }

    @Test
    fun aReadThatThrowsAfterAPutBackStillShowsWhatTheOnePutBackSaid() {
        movedTwoHundred()
        engine.putBackAnswer = 100
        engine.putBackStill = 100
        engine.throwOn += "summary"
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("not busy") { !c.ui.value.busy }
        assertEquals("Put back 100 of 200 items.\n100 are still in Trash. Tap Put them back again for them.", c.ui.value.putBack?.text)
        // The put back worked: only the read after it failed, and the page does not say that nothing did.
        assertNull(c.ui.value.notice)
    }

    @Test
    fun aCheckWhoseDriveLookOrStartThrowsLeavesTheScreenFree() {
        openReady()
        engine.throwOn += "refusal"
        c.check()
        theScreenIsNotBusyAndSaysSoOnce()
        engine.throwOn.clear()
        engine.throwOn += "startCheck"
        c.check()
        waitFor("not busy again") { !c.ui.value.busy && engine.count("refusal") == 2 }
        assertFalse(c.ui.value.starting)
        assertEquals("That did not work. Try again.", c.ui.value.notice)
    }

    @Test
    fun tryAgainAndBackUpAgainThatThrowLeaveTheScreenFree() {
        engine.offerAnswer = null
        engine.refusalAnswer = FreeUpRefusal.NOT_CONNECTED
        c.open()
        assertEquals(FreeUpStep.BLOCKED, c.step)
        engine.throwOn += "refusal"
        c.perform(FreeUpAction.TRY_AGAIN)
        theScreenIsNotBusyAndSaysSoOnce()
        engine.throwOn.clear()
        engine.offerAnswer = anOffer()
        engine.refusalAnswer = null
        engine.summaryAnswer = aSummary(verified = 5, verifiedBytes = 5, backUpAgain = 3)
        c.perform(FreeUpAction.TRY_AGAIN)
        waitFor("read") { c.ui.value.summary.verified == 5 && !c.ui.value.busy }
        engine.throwOn += "backUpAgain"
        c.perform(FreeUpAction.BACK_UP_AGAIN)
        waitFor("not busy") { !c.ui.value.busy && engine.count("backUpAgain") == 1 }
        assertEquals("That did not work. Try again.", c.ui.value.notice)
    }

    @Test
    fun aFirstReadThatThrowsEndsOnThePageThatOffersTryAgainNotOnAScreenThatLoadsForEver() {
        engine.throwOn += "offer"
        c.open()
        assertTrue(c.ui.value.loaded)
        assertTrue(c.ui.value.couldNotRead)
        assertEquals(FreeUpStep.BLOCKED, c.step)
        // The engine is fine again and the person taps Try again.
        engine.throwOn.clear()
        c.perform(FreeUpAction.TRY_AGAIN)
        waitFor("read") { !c.ui.value.couldNotRead && c.ui.value.offer != null }
    }

    @Test
    fun aMoveThatEndsAndWhoseReadThrowsStillEndsItsRun() {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            engine.throwOn += "summary"
            MoveResult(MoveEnd.DONE, moved = 5, movedBytes = 5, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null }
        assertNull("the run is over", c.ui.value.move)
    }

    // ---- The requests of the screen as they are ----

    @Test
    fun aMoveUsesTheRequestsTheScreenHoldsAtEachCallNotThoseOfWhenItBegan() {
        val first = FakeRequests()
        val second = FakeRequests()
        var current = first
        val c = controller(engine, { current })
        engine.summaryAnswer = ready
        c.open()
        engine.moveAnswer = { r, _, _ ->
            r.trash(listOf(anItem(1)))
            // The activity is made again between two batches (a font or language change): the new screen's requests are the live ones.
            current = second
            r.trash(listOf(anItem(2)))
            MoveResult(MoveEnd.DONE, moved = 2, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        assertEquals(1, first.trashed.size)
        assertEquals("the second batch went to the new screen's requests", 1, second.trashed.size)
    }

    // ---- What the confirm says about favourites and private folders ----

    private fun confirmAfterCheckWith(configure: (FreeUpController) -> Unit): String {
        val e = FakeFreeUpEngine()
        val c = controller(e)
        c.open()
        configure(c)
        c.check()
        waitFor("the check") { e.startedWith != null }
        e.summaryAnswer = ready
        c.refresh()
        waitFor("Ready") { c.step == FreeUpStep.READY }
        c.askMove()
        return FreeUpPages.of(c.ui.value, US, UTC).confirm!!.text
    }

    @Test
    fun whenTheEngineCannotSayWhatTheCheckUsedTheConfirmSaysWhatThisWindowCheckedWith() {
        for (cannot in listOf<(FakeFreeUpEngine) -> Unit>({ it.throwOn += "savedOptions" }, { it.savedOptionsAnswer = null })) {
            val e = FakeFreeUpEngine()
            val c = controller(e)
            c.open()
            c.setIncludeFavourites(true)
            c.check()
            waitFor("the check") { e.startedWith != null }
            e.summaryAnswer = ready
            c.refresh()
            waitFor("Ready") { c.step == FreeUpStep.READY }
            cannot(e)
            c.askMove()
            assertTrue(FreeUpPages.of(c.ui.value, US, UTC).confirm!!.text.contains("This includes favourites."))
        }
    }

    @Test
    fun afterARestartTheLastChoicesRemainWhatTheConfirmSaysEvenWhenTheEngineCannotSayThemAgain() {
        engine.savedOptionsAnswer = FreeUpOptions(includeFavourites = true)
        engine.summaryAnswer = ready
        c.open()
        waitFor("Ready") { c.step == FreeUpStep.READY }
        engine.savedOptionsAnswer = null
        c.askMove()
        assertTrue(FreeUpPages.of(c.ui.value, US, UTC).confirm!!.text.contains("This includes favourites."))
    }

    @Test
    fun theConfirmSaysWhenFavoritesOrPrivateFoldersWereIncludedInTheCheck() {
        assertTrue(confirmAfterCheckWith { it.setIncludeFavourites(true) }.contains("This includes favourites."))
        assertTrue(confirmAfterCheckWith { it.setIncludePrivate(true) }.contains("This includes photos in private folders."))
        assertTrue(confirmAfterCheckWith { it.setIncludeFavourites(true); it.setIncludePrivate(true) }.contains("This includes favourites and photos in private folders."))
        assertFalse(confirmAfterCheckWith { }.contains("includes"))
    }

    @Test
    fun theChoicesChangedAfterTheCheckDoNotChangeWhatTheConfirmSays() {
        val e = FakeFreeUpEngine()
        val c = controller(e)
        c.open()
        c.setIncludeFavourites(true)
        c.check()
        waitFor("the check") { e.startedWith != null }
        e.summaryAnswer = ready
        c.refresh()
        waitFor("Ready") { c.step == FreeUpStep.READY }
        c.setIncludeFavourites(false)
        c.askMove()
        assertTrue(FreeUpPages.of(c.ui.value, US, UTC).confirm!!.text.contains("This includes favourites."))
    }

    @Test
    fun afterARestartTheConfirmSaysWhatTheCheckMayHaveIncludedInsteadOfGuessing() {
        openReady()
        c.askMove()
        val text = FreeUpPages.of(c.ui.value, US, UTC).confirm!!.text
        assertTrue(text, text.contains("Favourites and photos in private folders are moved too if you chose to check them."))
    }

    // ---- Round 6: a move that threw, a put back with photos still being settled, a journal that cannot be read ----

    @Test
    fun aMoveThatThrewKeepsItsResultUntilDoneEvenWhenNothingWaitsAndNothingMoved() {
        openReady()
        engine.moveAnswer = { _, _, _ -> throw java.io.IOException("the system stopped it") }
        c.askMove()
        c.confirmMove()
        assertTrue(c.ui.value.moveFailed)
        // The read after it (nothing is MOVING, nothing is new in Trash) used to let the result go at once, with every word of it.
        assertNotNull(c.ui.value.result)
        c.refresh()
        waitFor("the read") { engine.count("summary") >= 3 }
        assertNotNull("the result is still there after the next read", c.ui.value.result)
        val page = FreeUpPages.of(c.ui.value, US, UTC)
        assertEquals(FreeUpText.MOVE_STOPPED, page.blocks.filterIsInstance<FreeUpBlock.Headline>().single().big)
        assertEquals(listOf(FreeUpText.MOVE_STOPPED_NOTE), page.blocks.filterIsInstance<FreeUpBlock.Note>().map { it.text })
        c.dismiss()
        assertNull(c.ui.value.result)
        assertFalse(c.ui.value.moveFailed)
    }

    @Test
    fun aMoveThatEndsInAnErrorNotAnExceptionNeverLeavesThePageOnMovingWithBackBlocked() {
        val errors = ArrayList<Throwable>()
        val scope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> errors += e },
        )
        val c = FreeUpController(engine, { FakeRequests() }, scope, driveName = { DRIVE }, manage = { ManageStatus.NOT_ALLOWED }, clock = { 1_700_000_000_000L }, startWaitMs = 50)
        engine.summaryAnswer = ready
        c.open()
        engine.moveAnswer = { _, _, _ ->
            engine.summaryAnswer = aSummary(verified = 0, inTrash = 9_790, inTrashBytes = 1)
            throw AssertionError("an Error, not an Exception")
        }
        c.askMove()
        c.confirmMove()
        assertNull("the run is over", c.ui.value.move)
        assertFalse("Back is not blocked", c.back())
        assertEquals(1, errors.size)
        // The page is not left on the counts from before the move (9,790 to move, which are now in Trash): the journal is read again.
        assertEquals(0, c.ui.value.summary.verified)
        assertEquals(9_790, c.ui.value.summary.inTrash)
    }

    @Test
    fun theResultAndTheJournalItWasReadAgainstArriveInOneChange() {
        openReady()
        // What the page shows each time the journal is read (a flow collector would be handed only the last of two quick changes).
        val seen = java.util.Collections.synchronizedList(ArrayList<Triple<MoveResult?, Int, Int>>())
        engine.onSummary = { c.ui.value.let { seen += Triple(it.result, it.summary.inTrash, it.resultInTrash) } }
        engine.moveAnswer = { _, _, _ ->
            // The move changes the journal: what it moved is in Trash now.
            engine.summaryAnswer = aSummary(inTrash = 9_790, inTrashBytes = 41_000_000_000L)
            MoveResult(MoveEnd.DONE, moved = 9_790, movedBytes = 41_000_000_000L, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        waitFor("the result and the read after it") { c.ui.value.result != null && seen.any { it.first != null } }
        // The read that ends the move is made before the result is set, and the read after it sees the result already set beside that journal.
        val withResult = seen.filter { it.first != null }
        assertTrue("the journal is read again after the result", withResult.isNotEmpty())
        assertTrue("no state shows the result beside the journal from before the move", withResult.all { it.second == 9_790 })
        // And the figure's baseline is that same journal, not read later.
        assertTrue(withResult.all { it.third == 9_790 })
        assertTrue("the page showed the journal from before the move until the result came", seen.filter { it.first == null }.any { it.second == 0 })
    }

    @Test
    fun putThemBackWithPhotosOfTheMoveStillBeingSettledKeepsTheResultAndSaysSoWithoutACount() {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            // A full disk at the last batch: 400 are in Trash, the journal holds 200 as IN_TRASH and 200 still as MOVING.
            engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 2_000, moving = 200)
            MoveResult(MoveEnd.NO_ROOM, moved = 400, movedBytes = 4_000, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null }
        engine.putBackAnswer = 200
        engine.summaryAnswer = aSummary(inTrash = 0, moving = 200)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("not busy") { !c.ui.value.busy }
        assertNotNull("the result stays: 200 of the 400 were not the engine's to put back yet", c.ui.value.result)
        assertEquals("Put back 200 items. Some photos are still being settled. Put them back again once they are in Trash as they were moved.", c.ui.value.putBack?.text)
        assertTrue(FreeUpAction.PUT_BACK in FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Buttons>().single().secondary.map { it.action })
        // The second tap puts nothing back and the engine has settled nothing. The result stays, since what settles into Trash later
        // needs its button, and the button does nothing until the journal changes (each tap after that needs a change: it cannot loop).
        engine.putBackAnswer = 0
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the second put back") { engine.count("putBack:m1") == 2 && !c.ui.value.busy }
        assertNotNull("photos in Trash with no Put them back are what a move must never end in", c.ui.value.result)
        assertEquals("Nothing was put back. Some photos are still being settled. Open Free up space again in a few minutes.", c.ui.value.putBack?.text)
        assertEquals(pageText(), 1, Regex("still being settled").findAll(pageText()).count())
        assertFalse("nothing for a tap to do yet", putBackButton()!!.enabled)
        c.perform(FreeUpAction.PUT_BACK)
        assertEquals("a tap on it asks the engine for nothing", 2, engine.count("putBack:m1"))
        // The Allow lands: nothing is MOVING and the 200 are in Trash with the rest. The note was about the photos being settled.
        engine.summaryAnswer = aSummary(inTrash = 400, inTrashBytes = 4_000, moving = 0)
        c.refresh()
        waitFor("the journal without photos being settled") { c.ui.value.summary.moving == 0 }
        assertNull("the note went with the photos being settled", c.ui.value.putBack)
        assertFalse(pageText(), pageText().contains("still being settled"))
        assertEquals("m1", c.ui.value.result?.batch)
        assertTrue("and Put them back is there for what settled", putBackButton()!!.enabled)
    }

    @Test
    fun putThemBackWithPhotosStillBeingSettledAndNothingPutBackKeepsTheResultButNotTheButtonUntilTheJournalChanges() {
        // The journal holds photos as MOVING (the last batch, or an older move's), and none of this move's are left to put back now.
        movedTwoHundred()
        engine.putBackAnswer = 0
        engine.summaryAnswer = aSummary(inTrash = 0, moving = 7)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("not busy") { !c.ui.value.busy }
        assertNotNull("what settles into Trash later needs the button", c.ui.value.result)
        assertEquals("Nothing was put back. Some photos are still being settled. Open Free up space again in a few minutes.", c.ui.value.putBack?.text)
        assertEquals(pageText(), 1, Regex("still being settled").findAll(pageText()).count())
        assertFalse(putBackButton()!!.enabled)
        val reads = engine.count("summary")
        c.refresh()
        waitFor("the read") { engine.count("summary") > reads && !c.ui.value.busy }
        assertNotNull("the note and the result stay while the same photos are being settled", c.ui.value.putBack)
        assertFalse(putBackButton()!!.enabled)
        // Fewer are being settled: the journal changed, the note about seven is the past, and a tap has something to do again.
        engine.summaryAnswer = aSummary(inTrash = 50, inTrashBytes = 1, moving = 3)
        c.refresh()
        waitFor("the read") { c.ui.value.summary.moving == 3 }
        assertNull(c.ui.value.putBack)
        assertTrue(putBackButton()!!.enabled)
        // All settled and nothing in Trash: the result is over with the note, and neither says a word of it.
        engine.summaryAnswer = aSummary(inTrash = 0, moving = 0)
        c.refresh()
        waitFor("the read") { c.ui.value.summary.moving == 0 }
        assertNull(c.ui.value.result)
        assertNull(c.ui.value.putBack)
        assertFalse(pageText(), pageText().contains("still being settled"))
        assertFalse(pageText(), pageText().contains("Nothing was put back"))
    }

    @Test
    fun aPutBackNoteThatSaysPhotosAreStillBeingSettledGoesWhenTheyAreEvenIfTheCountInTrashIsTheSame() {
        movedTwoHundred()
        // 120 came back, 80 are still in Trash and 7 other photos are MOVING: the result stays with its button.
        engine.putBackAnswer = 120
        engine.putBackStill = 80
        engine.summaryAnswer = aSummary(inTrash = 80, inTrashBytes = 1, moving = 7)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("not busy") { !c.ui.value.busy }
        assertEquals("m1", c.ui.value.result?.batch)
        assertTrue(c.ui.value.putBack?.text.orEmpty(), c.ui.value.putBack?.text.orEmpty().endsWith("Some photos are still being settled."))
        // The Allow lands on the others: the journal's count in Trash is the same 80, but nothing is being settled now.
        engine.summaryAnswer = aSummary(inTrash = 80, inTrashBytes = 1, moving = 0)
        c.refresh()
        waitFor("the read") { c.ui.value.summary.moving == 0 }
        assertNull("a note that said photos were being settled is the past", c.ui.value.putBack)
        // The result stays: 80 of them are in Trash, and the button that puts them back is true again.
        assertEquals("m1", c.ui.value.result?.batch)
        assertFalse(pageText(), pageText().contains("still being settled"))
        val buttons = FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Buttons>().single()
        assertEquals(FreeUpAction.DONE, buttons.primary!!.action)
        assertTrue(FreeUpAction.OPEN_TRASH in buttons.secondary.map { it.action })
        assertTrue(FreeUpAction.PUT_BACK in buttons.secondary.map { it.action })
    }

    @Test
    fun aPutBackNoteWhoseSettlingCountHasNotMovedOnIsKeptWithTheNextReads() {
        movedTwoHundred()
        engine.putBackAnswer = 120
        engine.putBackStill = 80
        engine.summaryAnswer = aSummary(inTrash = 80, inTrashBytes = 1, moving = 7)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("not busy") { !c.ui.value.busy }
        val reads = engine.count("summary")
        c.refresh()
        waitFor("the read") { engine.count("summary") > reads && !c.ui.value.busy }
        assertNotNull("seven are still being settled: the words are still true", c.ui.value.putBack)
        // Another count of them is another state: the words were about seven.
        engine.summaryAnswer = aSummary(inTrash = 80, inTrashBytes = 1, moving = 3)
        c.refresh()
        waitFor("the read") { c.ui.value.summary.moving == 3 }
        assertNull(c.ui.value.putBack)
    }

    @Test
    fun aBusyPutBackNoteCarriesTheCountOfPhotosBeingSettledOfTheAnswerBeforeItAndGoesWithIt() {
        movedTwoHundred()
        engine.putBackAnswer = 120
        engine.putBackStill = 80
        engine.summaryAnswer = aSummary(inTrash = 80, inTrashBytes = 1, moving = 7)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("not busy") { !c.ui.value.busy }
        // A busy engine says only that, and the count of the tap before (80 left, with seven being settled) stays.
        engine.putBackBusy = true
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the busy notice") { c.ui.value.putBack?.text == "Free up space is busy. Try again in a moment." }
        assertEquals(80, c.ui.value.putBack?.left)
        // The photos are settled: the count it carried was true of seven being settled, and goes the way the answer's note would have.
        engine.summaryAnswer = aSummary(inTrash = 80, inTrashBytes = 1, moving = 0)
        c.refresh()
        waitFor("the read") { c.ui.value.summary.moving == 0 }
        assertNull(c.ui.value.putBack)
    }

    @Test
    fun aMoveThatMovedSomeAndGotNoAnswerForTheRestKeepsItsResultAndPutThemBackWhenTheLateAllowLands() {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            // Two batches: the first was allowed (200 in Trash), the second waited out (200 still with Android).
            engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 2_000, moving = 200)
            MoveResult(MoveEnd.NO_ANSWER, moved = 200, movedBytes = 2_000, waiting = 200, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null }
        assertTrue(pageText(), pageText().contains(FreeUpText.NO_ANSWER))
        assertTrue(pageText(), pageText().contains("200 are waiting for Android"))
        assertTrue(putBackButton()!!.enabled)
        // The late Allow: Android moved the rest to Trash after all, and nothing waits. The 400 in Trash are this move's, so the
        // result and its button stay, and the two lines that said Android had not answered are not said any more.
        engine.summaryAnswer = aSummary(inTrash = 400, inTrashBytes = 4_000, moving = 0)
        c.refresh()
        waitFor("the read") { c.ui.value.summary.moving == 0 }
        assertEquals("m1", c.ui.value.result?.batch)
        assertTrue(putBackButton()!!.enabled)
        assertFalse(pageText(), pageText().contains("has not answered"))
        assertFalse(pageText(), pageText().contains("are waiting for Android"))
        assertTrue(pageText(), pageText().contains("Moved 200 items to Trash."))
        assertTrue("what the headline cannot count is said", pageText().contains(FreeUpText.waitingSettled()))
        assertNull("no figure of the first batch's bytes and date for the Trash of both", headlineSub())
        // Done lets it go as ever.
        c.dismiss()
        assertNull(c.ui.value.result)
    }

    @Test
    fun aPutBackBeforeTheLateAllowLandsStillHasItsButtonAndItsResultAfterwards() {
        openReady()
        engine.moveAnswer = { _, _, _ ->
            engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 2_000, moving = 200)
            MoveResult(MoveEnd.NO_ANSWER, moved = 200, movedBytes = 2_000, waiting = 200, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        waitFor("the result") { c.ui.value.result != null }
        // The owner puts the 200 in Trash back and is told to tap again for the ones Android still holds.
        engine.putBackAnswer = 200
        engine.summaryAnswer = aSummary(inTrash = 0, moving = 200)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("not busy") { !c.ui.value.busy }
        assertEquals("Put back 200 items. Some photos are still being settled. Put them back again once they are in Trash as they were moved.", c.ui.value.putBack?.text)
        // Then Allow on the dialog still up: they settle into Trash, and nothing of the page vanishes with the note.
        engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 2_000, moving = 0)
        c.refresh()
        waitFor("the read") { c.ui.value.summary.moving == 0 }
        assertNull("the words about photos being settled are the past", c.ui.value.putBack)
        assertEquals("m1", c.ui.value.result?.batch)
        assertTrue("Put them back is there for the 200 that settled", putBackButton()!!.enabled)
        engine.putBackAnswer = 200
        engine.summaryAnswer = aSummary()
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the third put back") { engine.count("putBack:m1") == 2 && !c.ui.value.busy }
        assertNull("all back: the result goes", c.ui.value.result)
    }

    @Test
    fun twoPutBacksWhoseRequestWasDeclinedOrCouldNotOpenAreNeverTheSameAnswerAndKeepTheButton() {
        movedTwoHundred()
        engine.putBackAnswer = 0
        engine.putBackStill = 200
        engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 1)
        // A Restore the owner declined: a dialog was shown and answered each time, and the next tap may raise one that is allowed.
        engine.onPutBack = { requests.answered++ }
        repeat(3) { n ->
            c.perform(FreeUpAction.PUT_BACK)
            waitFor("put back ${n + 1}") { engine.count("putBack:m1") == n + 1 && !c.ui.value.busy }
            assertEquals("m1", c.ui.value.result?.batch)
            assertTrue(putBackButton()!!.enabled)
        }
        assertEquals("Nothing was put back yet.\n200 items are still in Trash. Tap Put them back to try again.", c.ui.value.putBack?.text)
        // A dialog that could not open: counted by the shell as not asked, which is a request as well.
        engine.onPutBack = { requests.unasked++ }
        repeat(2) { n ->
            c.perform(FreeUpAction.PUT_BACK)
            waitFor("put back ${n + 4}") { engine.count("putBack:m1") == n + 4 && !c.ui.value.busy }
            assertEquals("m1", c.ui.value.result?.batch)
        }
        // No request went out this time. The tap before sent one, so this is not the same answer as it, and a third tap may raise a
        // working dialog (a dialog left unanswered through the engine's wait is one that moved no count).
        engine.onPutBack = {}
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("put back 6") { engine.count("putBack:m1") == 6 && !c.ui.value.busy }
        assertEquals("m1", c.ui.value.result?.batch)
        assertTrue(putBackButton()!!.enabled)
        // Two taps with no request and the same answer: nothing can come of another tap.
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("put back 7") { engine.count("putBack:m1") == 7 && !c.ui.value.busy }
        assertNull(c.ui.value.result)
        assertEquals("Nothing was put back.\n200 items are still in Trash. Restore in Trash puts them back.", c.ui.value.putBack?.text)
        assertEquals("the note says nothing of photos being settled, so it is not tied to them", -1, c.ui.value.putBack?.movingAt)
    }

    @Test
    fun aTapThatSentARequestIsNeverTheSameAnswerWhateverTheTapBeforeDid() {
        movedTwoHundred()
        engine.putBackAnswer = 0
        engine.putBackStill = 200
        engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 1)
        // The first tap sends nothing (a Trash row that cannot be read).
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the first answer") { engine.count("putBack:m1") == 1 && !c.ui.value.busy }
        // The second raises a dialog that the owner declines: the counts are the same, and a third tap may be allowed.
        engine.onPutBack = { requests.answered++ }
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the second answer") { engine.count("putBack:m1") == 2 && !c.ui.value.busy }
        assertEquals("m1", c.ui.value.result?.batch)
        assertTrue(putBackButton()!!.enabled)
        assertEquals("Nothing was put back yet.\n200 items are still in Trash. Tap Put them back to try again.", c.ui.value.putBack?.text)
    }

    @Test
    fun aPutBackThatPutNothingBackAndLeavesFewerOfTheMovesOwnInTrashIsNotTheSameAnswerEvenWhenTheJournalsCountIsTheSame() {
        movedTwoHundred()
        engine.putBackAnswer = 0
        engine.putBackStill = 200
        engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 1)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the first answer") { c.ui.value.putBack != null && !c.ui.value.busy }
        // 50 of this move's left Trash by other means while 50 of another move's went in: the journal's count is the same 200.
        engine.putBackStill = 150
        engine.putBackGone = 50
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the second answer") { engine.count("putBack:m1") == 2 && !c.ui.value.busy }
        assertEquals("m1", c.ui.value.result?.batch)
        assertTrue(putBackButton()!!.enabled)
        assertEquals(150, c.ui.value.putBack?.left)
    }

    @Test
    fun aPutBackThatPutNothingBackWithSomeStillInTrashKeepsItsButtonEvenWithPhotosBeingSettled() {
        movedTwoHundred()
        engine.putBackAnswer = 0
        engine.putBackStill = 200
        engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 1)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the first answer") { c.ui.value.putBack != null && !c.ui.value.busy }
        assertTrue(putBackButton()!!.enabled)
        // Seven photos are being settled now: that is a change in the journal, so the same engine answer is not the same answer, and
        // a request that was declined can still be asked again, so the button is not dead.
        engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 1, moving = 7)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the second answer") { engine.count("putBack:m1") == 2 && !c.ui.value.busy }
        assertEquals(
            "Nothing was put back yet.\n200 items are still in Trash. Tap Put them back to try again. Some photos are still being settled.",
            c.ui.value.putBack?.text,
        )
        assertEquals(7, c.ui.value.putBack?.movingAt)
        assertEquals("m1", c.ui.value.result?.batch)
        assertTrue(putBackButton()!!.enabled)
    }

    @Test
    fun aPutBackThatGivesTheSameAnswerTwiceWithPhotosStillBeingSettledStopsOfferingAnotherTapUntilTheJournalChanges() {
        movedTwoHundred()
        // A full disk: the 200 rows are out of Trash and count as back, nothing is written, and the batch stays MOVING in the journal.
        engine.putBackAnswer = 200
        engine.summaryAnswer = aSummary(inTrash = 0, moving = 200)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("not busy") { !c.ui.value.busy }
        assertEquals("Put back 200 items. Some photos are still being settled. Put them back again once they are in Trash as they were moved.", c.ui.value.putBack?.text)
        assertTrue(putBackButton()!!.enabled)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the second put back") { engine.count("putBack:m1") == 2 && !c.ui.value.busy }
        assertNotNull(c.ui.value.result)
        assertEquals("the same three counts and no request: nothing is said to have been put back now, and no invitation to tap again",
            "200 items are out of Trash. Some photos are still being settled. Open Free up space again in a few minutes.",
            c.ui.value.putBack?.text)
        assertFalse(putBackButton()!!.enabled)
        c.perform(FreeUpAction.PUT_BACK)
        assertEquals(2, engine.count("putBack:m1"))
        // There is room again and the batch settles: the journal changed, and so did what a tap can do.
        engine.summaryAnswer = aSummary(inTrash = 0, moving = 0)
        c.refresh()
        waitFor("the read") { c.ui.value.summary.moving == 0 }
        assertNull(c.ui.value.putBack)
        assertNull("nothing is in Trash: the result is over", c.ui.value.result)
    }

    @Test
    fun aPutBackNoteIsMadeFromTheSameReadThePageHoldsSoAnAllowBetweenReadsNeverDropsItAtOnce() {
        movedTwoHundred()
        engine.putBackAnswer = 120
        engine.putBackStill = 80
        engine.summaryAnswer = aSummary(inTrash = 80, inTrashBytes = 1, moving = 7)
        // Every read after the first sees the Allow that landed right after it.
        var reads = 0
        engine.onSummary = { if (++reads > 1) engine.summaryAnswer = aSummary(inTrash = 80, inTrashBytes = 1, moving = 0) }
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("not busy") { !c.ui.value.busy }
        assertEquals("the put back reads the journal once", 1, reads)
        assertEquals(7, c.ui.value.summary.moving)
        assertEquals(
            "Put back 120 of 200 items.\n80 are still in Trash. Tap Put them back again for them. Some photos are still being settled.",
            c.ui.value.putBack?.text,
        )
        assertEquals(7, c.ui.value.putBack?.movingAt)
    }

    @Test
    fun aSecondPutBackThatChangedNothingAndLeavesTheSameOnesInTrashEndsTheButtonAndSaysWhereTheyAre() {
        movedTwoHundred()
        // A photo whose Trash row cannot be read stays in Trash however often this is tapped.
        engine.putBackAnswer = 0
        engine.putBackStill = 200
        engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 1)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the first answer") { c.ui.value.putBack != null && !c.ui.value.busy }
        assertEquals("one tap that put nothing back may be a request that was declined: the button stays", "m1", c.ui.value.result?.batch)
        assertEquals("Nothing was put back yet.\n200 items are still in Trash. Tap Put them back to try again.", c.ui.value.putBack?.text)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the second answer") { engine.count("putBack:m1") == 2 && !c.ui.value.busy }
        assertNull("the same answer twice running: no button that never ends", c.ui.value.result)
        assertEquals("Nothing was put back.\n200 items are still in Trash. Restore in Trash puts them back.", c.ui.value.putBack?.text)
        // Where they are: the page says it, with the way to Trash, and nothing offers a third tap.
        assertFalse(FreeUpAction.PUT_BACK in pageActions())
        assertTrue(FreeUpAction.OPEN_TRASH in pageActions())
        assertTrue(pageText(), pageText().contains("Restore in Trash puts them back."))
        // And the note stays with the next reads while the journal holds the same 200 in Trash.
        val reads = engine.count("summary")
        c.refresh()
        waitFor("the read") { engine.count("summary") > reads && !c.ui.value.busy }
        assertNotNull(c.ui.value.putBack)
        assertNull(c.ui.value.result)
        // The user follows it: opens Trash and restores them. The sentence says how many are in Trash, so it is the past now.
        engine.summaryAnswer = aSummary(inTrash = 0)
        c.refresh()
        waitFor("the read") { c.ui.value.summary.inTrash == 0 }
        assertNull("a note that says how many are in Trash goes when that count moves", c.ui.value.putBack)
        assertFalse(pageText(), pageText().contains("still in Trash"))
    }

    @Test
    fun aPutBackNoteThatEndedTheResultAndSaysNoCountStaysWhateverIsInTrashAfterwards() {
        movedTwoHundred()
        engine.putBackAnswer = 200
        engine.summaryAnswer = aSummary()
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("not busy") { !c.ui.value.busy && c.ui.value.putBack != null }
        assertEquals("Put back 200 items.", c.ui.value.putBack?.text)
        // Something else lands in Trash (another move): the note says nothing of a count in Trash, and stays as it did.
        engine.summaryAnswer = aSummary(inTrash = 40, inTrashBytes = 1)
        c.refresh()
        waitFor("the read") { c.ui.value.summary.inTrash == 40 }
        assertEquals("Put back 200 items.", c.ui.value.putBack?.text)
    }

    @Test
    fun aPutBackThatPutSomeBackBetweenTwoThatPutNothingBackKeepsTheButtonForTheNextOneToo() {
        movedTwoHundred()
        engine.putBackAnswer = 0
        engine.putBackStill = 200
        engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 1)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the first answer") { c.ui.value.putBack != null && !c.ui.value.busy }
        // Some came back this time: not the same answer, so the ones left are worth another tap.
        engine.putBackAnswer = 50
        engine.putBackStill = 150
        engine.summaryAnswer = aSummary(inTrash = 150, inTrashBytes = 1)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the second answer") { engine.count("putBack:m1") == 2 && !c.ui.value.busy }
        assertEquals("m1", c.ui.value.result?.batch)
        // Then nothing came back with 150 left: the first such tap since, so the button stays once more.
        engine.putBackAnswer = 0
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the third answer") { engine.count("putBack:m1") == 3 && !c.ui.value.busy }
        assertEquals("m1", c.ui.value.result?.batch)
        assertEquals("Nothing was put back yet.\n150 items are still in Trash. Tap Put them back to try again.", c.ui.value.putBack?.text)
    }

    @Test
    fun aSecondPutBackThatPutNothingBackButLeavesFewerInTrashIsNotTheSameAnswerAndKeepsTheButton() {
        movedTwoHundred()
        engine.putBackAnswer = 0
        engine.putBackStill = 200
        engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 1)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the first answer") { c.ui.value.putBack != null && !c.ui.value.busy }
        // Nothing came back, but 50 left Trash by other means (deleted, or restored in the Trash screen): the answer is not the same.
        engine.putBackStill = 150
        engine.putBackGone = 50
        engine.summaryAnswer = aSummary(inTrash = 150, inTrashBytes = 1)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the second answer") { engine.count("putBack:m1") == 2 && !c.ui.value.busy }
        assertEquals("m1", c.ui.value.result?.batch)
        assertEquals(
            "Nothing was put back yet.\n50 could not be put back: they were deleted from Trash, or put there again later. A deleted one has its only copy on Backup SSD, as last checked.\n" +
                "150 items are still in Trash. Tap Put them back to try again.",
            c.ui.value.putBack?.text,
        )
    }

    @Test
    fun aBusyEngineBetweenTwoPutBacksThatChangedNothingKeepsWhatTheFirstOneSaid() {
        movedTwoHundred()
        engine.putBackAnswer = 0
        engine.putBackStill = 200
        engine.summaryAnswer = aSummary(inTrash = 200, inTrashBytes = 1)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the first answer") { c.ui.value.putBack != null && !c.ui.value.busy }
        engine.putBackBusy = true
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the busy notice") { c.ui.value.putBack?.text == "Free up space is busy. Try again in a moment." }
        engine.putBackBusy = false
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the third call") { engine.count("putBack:m1") == 3 && !c.ui.value.busy }
        // Busy says nothing of the items: the second real answer is the second one that changed nothing.
        assertNull(c.ui.value.result)
        assertEquals("Nothing was put back.\n200 items are still in Trash. Restore in Trash puts them back.", c.ui.value.putBack?.text)
    }

    @Test
    fun putThemBackThatPutSomeBackWithOthersUnsettledKeepsTheButtonForAnotherTapAndThenWaitsForTheJournal() {
        movedTwoHundred()
        engine.putBackAnswer = 120
        engine.summaryAnswer = aSummary(inTrash = 0, moving = 7)
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("not busy") { !c.ui.value.busy }
        assertNotNull("some came back, so a tap again is worth it", c.ui.value.result)
        assertTrue(putBackButton()!!.enabled)
        engine.putBackAnswer = 0
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("the second put back") { engine.count("putBack:m1") == 2 && !c.ui.value.busy }
        assertNotNull("a tap that changed nothing keeps the result for what settles", c.ui.value.result)
        assertFalse("and does not offer a third tap until the journal changes", putBackButton()!!.enabled)
        engine.summaryAnswer = aSummary(inTrash = 0, moving = 0)
        c.refresh()
        waitFor("the read") { c.ui.value.summary.moving == 0 }
        assertNull("nothing settled into Trash: the result is over", c.ui.value.result)
    }

    @Test
    fun aPutBackThatLeavesNothingUnsettledStillLetsTheResultGo() {
        movedTwoHundred()
        engine.putBackAnswer = 200
        engine.summaryAnswer = aSummary()
        c.perform(FreeUpAction.PUT_BACK)
        waitFor("not busy") { !c.ui.value.busy }
        assertNull(c.ui.value.result)
        assertEquals("Put back 200 items.", c.ui.value.putBack?.text)
    }

    @Test
    fun aFreedOrNoMatchListThatCannotBeReadIsNullAndNeverThrows() = runBlocking {
        engine.noMatchList = listOf(record(1, com.markfoundry.gallery.freeup.FreeUpState.NO_MATCH))
        engine.freedList = listOf(record(2))
        assertEquals(1, c.noMatches()!!.size)
        assertEquals(1, c.freed()!!.size)
        engine.throwOn += "noMatches"
        engine.throwOn += "freed"
        assertNull(c.noMatches())
        assertNull(c.freed())
    }
}

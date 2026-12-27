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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun recoveryIsGivenTheScreensRequestsSoAChangedItemCanBePutBack() {
        var given: Any? = null
        val spy = object : com.markfoundry.gallery.freeup.TrashRequests by requests {}
        val e = object : FreeUpEngineByDelegation(engine) {
            override suspend fun recover(requests: com.markfoundry.gallery.freeup.TrashRequests?) {
                given = requests
            }
        }
        controller(e, spy).also { it.open() }
        assertSame(spy, given)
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
    fun openingAgainAfterARotationReadsAgainButSettlesOnce() {
        c.open()
        c.open()
        c.open()
        assertEquals(1, engine.recovered)
        assertTrue(engine.count("offer") >= 2)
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
        assertSame(requests, given)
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
    fun stopWhenNothingMovesDoesNothing() {
        openReady()
        c.requestStop()
        assertNull(c.ui.value.move)
    }

    @Test
    fun aMoveThatFailsWithAnExceptionEndsAsNoAnswerAndTheJournalDecides() {
        openReady()
        engine.moveAnswer = { _, _, _ -> throw IllegalStateException("launcher is gone") }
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
        assertEquals("Put back 9,790 items.", c.ui.value.notice)
        assertEquals(FreeUpStep.CHOOSE, c.step)
        // It is said on the page, once.
        assertTrue(FreeUpPages.of(c.ui.value, US, UTC).blocks.filterIsInstance<FreeUpBlock.Note>().any { it.text == "Put back 9,790 items." })
        c.dismiss()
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
        assertTrue("on a result, Go on shows the confirm again", c.ui.value.confirming)
        c.cancelMove()
        c.perform(FreeUpAction.TRY_AGAIN)
        assertTrue(c.ui.value.confirming)
    }

    @Test
    fun theButtonsThatLeaveTheScreenAreLeftToTheScreen() {
        val leaving = setOf(
            FreeUpAction.OPEN_TRASH, FreeUpAction.SHOW_THEM, FreeUpAction.FREED_UP, FreeUpAction.BACK_UP_PHOTOS, FreeUpAction.BACK_UP_NOW,
            FreeUpAction.OPEN_VAULT, FreeUpAction.SETTINGS_PAGE, FreeUpAction.ALLOW_MEDIA_MANAGEMENT, FreeUpAction.DRIVES,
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
        assertEquals(1, c.noMatches().size)
        assertEquals(2, c.freed().size)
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
}

/** Lets a test override one engine function and send the rest to the recording engine. */
internal open class FreeUpEngineByDelegation(val engine: FakeFreeUpEngine) : com.markfoundry.gallery.freeup.FreeUpEngine by engine

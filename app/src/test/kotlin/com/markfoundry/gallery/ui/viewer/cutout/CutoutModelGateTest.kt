package com.markfoundry.gallery.ui.viewer.cutout

import com.markfoundry.gallery.ml.FailureKind
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.WorkFailure
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the cut-out screen shows and does about the downloaded model, state by state: the screen does exactly what [CutoutModelGate.step] says. */
class CutoutModelGateTest {
    private val missing = ModelUi.Missing(0, 1)
    private val corrupt = ModelUi.Corrupt(listOf("u2netp.onnx"))
    private val failed = FailureKind.entries.map { ModelUi.Failed(WorkFailure(it, code = 404)) }
    private val busy = listOf(ModelUi.Waiting(false), ModelUi.Waiting(true), ModelUi.Downloading(10, 100), ModelUi.Retrying(1))
    private val everyState: List<ModelUi> = listOf(ModelUi.Ready, missing, corrupt) + busy + failed

    private fun step(ui: ModelUi?, begun: Boolean = false, asked: Boolean = false) = CutoutModelGate.step(ui, begun, asked)

    @Test
    fun beforeTheFirstAnswerItShowsAPlainLoaderAndDoesNothing() {
        assertEquals(CutoutStep(CutoutStage.CHECKING, ask = false, start = false), step(null))
        assertEquals(CutoutStep(CutoutStage.CHECKING, ask = false, start = false), step(null, asked = true))
    }

    @Test
    fun withTheFileItStartsOnceAndShowsTheCutOut() {
        assertEquals(CutoutStep(CutoutStage.CUT_OUT, ask = false, start = true), step(ModelUi.Ready))
        assertEquals(CutoutStep(CutoutStage.CUT_OUT, ask = false, start = false), step(ModelUi.Ready, begun = true))
    }

    @Test
    fun withoutTheFileItShowsThePanelAndNeverStarts() {
        for (ui in everyState.filter { it != ModelUi.Ready }) {
            val s = step(ui)
            assertEquals("$ui", CutoutStage.MODEL_PANEL, s.stage)
            assertFalse("$ui must not start the cut-out", s.start)
        }
    }

    @Test
    fun itAsksByItselfOnlyWhenTheFileIsNotHereAndNothingIsBeingFetchedAndOnlyOnce() {
        assertTrue(step(missing).ask)
        assertTrue(step(corrupt).ask)
        for (ui in busy + failed + ModelUi.Ready) assertFalse("$ui", step(ui).ask)
        // After "Not now" or a cancel the panel's buttons ask again; the screen does not.
        for (ui in everyState) assertFalse("$ui", step(ui, asked = true).ask)
    }

    @Test
    fun aFailureIsShownNotAskedOverAndTheFailedStatesNeverStart() {
        for (ui in failed) {
            assertEquals(CutoutStep(CutoutStage.MODEL_PANEL, ask = false, start = false), step(ui))
        }
    }

    @Test
    fun onceARunHasBegunTheModelNoLongerChangesTheScreen() {
        for (ui in everyState + listOf(null)) assertEquals("$ui", CutoutStep(CutoutStage.CUT_OUT, ask = false, start = false), step(ui, begun = true))
    }

    /** The decision is only worth anything if the screen obeys it: these lines are what a test cannot see in a composable. */
    @Test
    fun theScreenStartsAndAsksOnlyThroughTheDecision() {
        val lines = File("src/main/kotlin/com/markfoundry/gallery/ui/viewer/cutout/CutoutScreen.kt").readLines()
        assertTrue("the screen must take its decision from CutoutModelGate.step", lines.any { it.contains("CutoutModelGate.step(") })
        val starts = lines.withIndex().filter { it.value.contains("session.start()") }
        assertEquals("session.start() is called from the model effect and the Try again button only: ${starts.map { it.index + 1 }}", 2, starts.size)
        assertTrue("an unconditional session.start()", starts.any { it.value.contains("if (step.start) session.start()") })
        assertTrue("the Try again button", starts.any { it.value.contains("onAction") })
        val asks = lines.withIndex().filter { it.value.contains("downloads.request(ModelCatalog.CUTOUT)") }
        assertEquals("one ask by itself: ${asks.map { it.index + 1 }}", 1, asks.size)
        assertTrue("the ask must sit under `if (step.ask)`", lines.subList(maxOf(0, asks.single().index - 3), asks.single().index).any { it.contains("if (step.ask)") })
        assertTrue("the panel offers Try again after every failure", lines.any { it.contains("retryAnyFailure = true") })
    }
}

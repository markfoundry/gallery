package com.markfoundry.gallery.ui.viewer.cutout

import com.markfoundry.gallery.ml.FailureKind
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.WorkFailure
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the cut-out screen does about the downloaded model, state by state. */
class CutoutModelGateTest {
    private val everyState = listOf(
        ModelUi.Ready, ModelUi.Missing(0, 1), ModelUi.Corrupt(listOf("u2netp.onnx")), ModelUi.Waiting(false), ModelUi.Waiting(true),
        ModelUi.Downloading(10, 100), ModelUi.Retrying(1), ModelUi.Failed(WorkFailure(FailureKind.NETWORK)),
    )

    @Test
    fun nothingHappensBeforeTheFirstAnswer() {
        assertFalse(CutoutModelGate.starts(null, begun = false))
        assertFalse(CutoutModelGate.needsModel(null, begun = false))
        assertFalse(CutoutModelGate.asksOnOpen(null, asked = false))
    }

    @Test
    fun theCutOutStartsOnlyWithTheFileAndOnlyOnce() {
        for (ui in everyState) assertTrue("$ui", CutoutModelGate.starts(ui, begun = false) == (ui == ModelUi.Ready))
        for (ui in everyState) assertFalse("$ui", CutoutModelGate.starts(ui, begun = true))
    }

    @Test
    fun theModelPanelShowsForEveryStateButReadyAndNeverOnceItRan() {
        for (ui in everyState) assertTrue("$ui", CutoutModelGate.needsModel(ui, begun = false) == (ui != ModelUi.Ready))
        for (ui in everyState) assertFalse("$ui", CutoutModelGate.needsModel(ui, begun = true))
    }

    @Test
    fun itAsksByItselfOnlyWhenTheFileIsNotHereAndNothingIsBeingFetchedAndOnlyOnce() {
        assertTrue(CutoutModelGate.asksOnOpen(ModelUi.Missing(0, 1), asked = false))
        assertTrue(CutoutModelGate.asksOnOpen(ModelUi.Corrupt(listOf("u2netp.onnx")), asked = false))
        for (ui in listOf(ModelUi.Ready, ModelUi.Waiting(false), ModelUi.Waiting(true), ModelUi.Downloading(1, 2), ModelUi.Retrying(1), ModelUi.Failed(WorkFailure(FailureKind.HTTP, code = 500)))) {
            assertFalse("$ui", CutoutModelGate.asksOnOpen(ui, asked = false))
        }
        // After "Not now" or a cancel the panel's buttons ask again; the screen does not.
        for (ui in everyState) assertFalse("$ui", CutoutModelGate.asksOnOpen(ui, asked = true))
    }
}

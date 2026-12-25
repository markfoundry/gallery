package com.markfoundry.gallery.ui.viewer.cutout

import com.markfoundry.gallery.ml.ModelUi

/** What the cut-out stage shows while the model is sorted out. */
internal enum class CutoutStage {
    /** The first answer about the model file is not in yet: a plain loader, nothing announced. */
    CHECKING,

    /** The file is not on the phone: the model panel (what is needed, the download's state and buttons) in place of the photo. */
    MODEL_PANEL,

    /** The file is here, or the run has started: the cut-out screen as it always was. */
    CUT_OUT,
}

/** What the screen shows ([stage]) and does ([ask]: raise the consent sheet, [start]: begin the cut-out) for one state of the model file. */
internal data class CutoutStep(val stage: CutoutStage, val ask: Boolean, val start: Boolean)

/**
 * The one decision of the cut-out screen about the downloaded model, from where the file stands ([ui] is null until the first
 * answer is in), whether a run has [begun] and whether the screen has already [asked] in this opening. The menu entry is always
 * there; opening it with no model asks for it (the consent sheet comes first), shows the download, and runs the cut-out by itself
 * once the file is on the phone. The screen does exactly what this says, nothing else (`CutoutModelGateTest` pins the table, and
 * `CutoutScreenGuardTest` that the screen calls the session and the sheet only through it). Pure, so the rules are unit tested.
 */
internal object CutoutModelGate {
    fun step(ui: ModelUi?, begun: Boolean, asked: Boolean): CutoutStep = when {
        // Once a run has started the screen is the cut-out's own, whatever happens to the file after that.
        begun -> CutoutStep(CutoutStage.CUT_OUT, ask = false, start = false)
        ui == null -> CutoutStep(CutoutStage.CHECKING, ask = false, start = false)
        ui is ModelUi.Ready -> CutoutStep(CutoutStage.CUT_OUT, ask = false, start = true)
        // Not on the phone and nothing is being fetched: ask once per opening. After "Not now" (or a cancel) the panel's own
        // buttons ask again; a failed download shows why and offers Try again, whatever the failure was.
        else -> CutoutStep(CutoutStage.MODEL_PANEL, ask = !asked && (ui is ModelUi.Missing || ui is ModelUi.Corrupt), start = false)
    }
}

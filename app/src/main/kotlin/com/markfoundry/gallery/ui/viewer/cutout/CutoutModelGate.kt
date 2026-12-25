package com.markfoundry.gallery.ui.viewer.cutout

import com.markfoundry.gallery.ml.ModelUi

/**
 * What the cut-out screen does about the downloaded model, from where the file stands ([ui] is null until the first answer is
 * in). The menu entry is always there; opening it with no model asks for it (the consent sheet comes first), shows the download,
 * and runs the cut-out by itself once the file is on the phone. Pure, so the rules are unit tested.
 */
internal object CutoutModelGate {
    /** The cut-out starts: the file is here and the run has not started yet. */
    fun starts(ui: ModelUi?, begun: Boolean): Boolean = !begun && ui is ModelUi.Ready

    /** The screen shows the model panel instead of the photo: the answer is in, the file is not here, and no run has started. */
    fun needsModel(ui: ModelUi?, begun: Boolean): Boolean = !begun && ui != null && ui !is ModelUi.Ready

    /**
     * The screen asks for the file by itself, once per opening: it is not on the phone and nothing is being fetched. After
     * "Not now" (or a cancel) the panel's own buttons ask again; a failed download shows why and offers Try again.
     */
    fun asksOnOpen(ui: ModelUi?, asked: Boolean): Boolean = !asked && (ui is ModelUi.Missing || ui is ModelUi.Corrupt)
}

package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.ml.ModelUi

/**
 * When the viewer offers "Get Live Text". The model files are downloaded on request, so on a fresh install a photo with writing
 * in it has nothing to read it with. The offer is a chip, never a sheet that pops up by itself: tapping it asks (the consent
 * sheet names the files and where they come from). Once asked in this run it stays away until the next start; nothing is stored,
 * and turning Live Text off removes it for good.
 */
internal object LiveTextOffer {
    /** [ui] is null until the first answer about the files is in. */
    fun shows(ui: ModelUi?, askedThisRun: Boolean): Boolean = when (ui) {
        null, ModelUi.Ready, is ModelUi.Waiting, is ModelUi.Downloading, is ModelUi.Retrying -> false
        is ModelUi.Missing, is ModelUi.Corrupt -> !askedThisRun
        // A failed download can be tried again from the chip.
        is ModelUi.Failed -> true
    }
}

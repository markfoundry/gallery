package com.markfoundry.gallery.settings

import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.smart.ModelPhase

/**
 * Where a feature's model files stand, as its row on the Settings home needs them. [UNKNOWN]: not read yet (the background work
 * data loads a moment after the screen opens), and the row then says what it says with the files in place, so opening Settings
 * never flashes a warning that a moment later turns out untrue.
 */
enum class ModelHome { UNKNOWN, READY, MISSING, DOWNLOADING, COPYING }

object ModelHomeStates {
    /** A model that is downloaded by [ModelUi]: [ui] is null until the work data has loaded. */
    fun of(ui: ModelUi?): ModelHome = when (ui) {
        null -> ModelHome.UNKNOWN
        ModelUi.Ready -> ModelHome.READY
        is ModelUi.Downloading, is ModelUi.Waiting, is ModelUi.Retrying -> ModelHome.DOWNLOADING
        is ModelUi.Missing, is ModelUi.Corrupt, is ModelUi.Failed -> ModelHome.MISSING
    }

    /**
     * Smart search's files come from a download ([download], null until loaded) or from a folder ([phase] INSTALLING while they are
     * copied). The disk state wins: files in place are ready, whatever the download says.
     */
    fun smart(phase: ModelPhase, download: ModelUi?): ModelHome = when (phase) {
        ModelPhase.READY -> ModelHome.READY
        ModelPhase.INSTALLING -> ModelHome.COPYING
        ModelPhase.NOT_INSTALLED, ModelPhase.WRONG_FILE -> when (val d = of(download)) {
            ModelHome.READY -> ModelHome.MISSING
            else -> d
        }
    }
}

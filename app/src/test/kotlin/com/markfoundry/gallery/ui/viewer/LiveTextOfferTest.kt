package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.ml.FailureKind
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.WorkFailure
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the viewer offers "Get Live Text" (the model files are downloaded on request, so a fresh install has none). */
class LiveTextOfferTest {
    private val missing = ModelUi.Missing(0, 2)

    @Test
    fun offeredWhenTheFilesAreNotHereAndNobodyAskedYet() {
        assertTrue(LiveTextOffer.shows(missing, askedThisRun = false))
        assertTrue(LiveTextOffer.shows(ModelUi.Corrupt(listOf("ocr_det.onnx")), askedThisRun = false))
    }

    @Test
    fun notOfferedAgainOnceTheSheetWasAnsweredInThisRun() {
        assertFalse(LiveTextOffer.shows(missing, askedThisRun = true))
        assertFalse(LiveTextOffer.shows(ModelUi.Corrupt(emptyList()), askedThisRun = true))
    }

    @Test
    fun aFailedDownloadIsOfferedAgainSoItCanBeRetried() {
        assertTrue(LiveTextOffer.shows(ModelUi.Failed(WorkFailure(FailureKind.NETWORK)), askedThisRun = true))
    }

    @Test
    fun notOfferedWhileOrAfterTheFilesComeIn() {
        for (ui in listOf(ModelUi.Ready, ModelUi.Waiting(false), ModelUi.Downloading(1, 2), ModelUi.Retrying(1))) {
            assertFalse("$ui", LiveTextOffer.shows(ui, askedThisRun = false))
        }
    }

    @Test
    fun notOfferedBeforeTheStateIsKnown() {
        // The first answer takes a moment (the files are hashed once); a chip must not flash for a phone that has them.
        assertFalse(LiveTextOffer.shows(null, askedThisRun = false))
    }
}

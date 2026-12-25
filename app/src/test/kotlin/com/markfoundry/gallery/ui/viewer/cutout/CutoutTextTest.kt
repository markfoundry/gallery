package com.markfoundry.gallery.ui.viewer.cutout

import com.markfoundry.gallery.ml.FailureKind
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.WorkFailure
import com.markfoundry.gallery.ml.cutout.CutoutFailure
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CutoutTextTest {
    @Test
    fun everyProblemHasItsOwnTitleAndSentence() {
        val titles = CutoutFailure.entries.map(CutoutText::failureTitle)
        val bodies = CutoutFailure.entries.map(CutoutText::failureBody)
        assertTrue(titles.all { it.isNotBlank() } && bodies.all { it.isNotBlank() })
        assertEquals(titles.size, titles.toSet().size)
        assertEquals(bodies.size, bodies.toSet().size)
    }

    @Test
    fun onlyAProblemThatMayPassOffersAnotherTry() {
        assertTrue(CutoutText.canRetry(CutoutFailure.UNREADABLE))
        assertTrue(CutoutText.canRetry(CutoutFailure.MEMORY))
        assertFalse(CutoutText.canRetry(CutoutFailure.MODEL))
        assertFalse(CutoutText.canRetry(CutoutFailure.ANIMATED))
    }

    @Test
    fun theSoftEdgeIsShownAsAPercentage() {
        assertEquals("0%", CutoutText.softness(0f))
        assertEquals("50%", CutoutText.softness(0.5f))
        assertEquals("100%", CutoutText.softness(1f))
        assertEquals("0%", CutoutText.softness(-3f))
        assertEquals("100%", CutoutText.softness(7f))
    }

    @Test
    fun theLineUnderTheBackgroundChoicesSaysTheyOnlyChangeThePreview() {
        val note = CutoutText.BACKGROUND_NOTE
        assertTrue(note, note.contains("preview") && note.contains("see-through"))
        assertTrue("one short line, not a paragraph: ${note.length} characters", note.length <= 70)
    }

    @Test
    fun theBackgroundChoicesAreTheFourTheBriefNamesWithDistinctLabels() {
        assertEquals(4, CutoutBackground.entries.size)
        assertEquals(CutoutBackground.entries.size, CutoutBackground.entries.map { it.label }.toSet().size)
        assertEquals(CutoutBackground.TRANSPARENT, CutoutBackground.entries.first())
    }

    private val us = Locale.US
    private val model = ModelCatalog.CUTOUT

    @Test
    fun withoutTheModelThePanelSaysWhatIsNeededItsSizeAndThatItRunsOnThePhone() {
        val body = CutoutText.modelBody(ModelUi.Missing(0, 1), model, us)
        assertTrue(body, body.contains("4.6 MB"))
        assertTrue(body, body.contains("after you say yes"))
        assertTrue(body, body.contains("runs on this phone"))
        assertEquals("Cut out needs a model", CutoutText.modelTitle(ModelUi.Missing(0, 1)))
        assertTrue(CutoutText.modelBody(ModelUi.Corrupt(listOf("u2netp.onnx")), model, us).contains("damaged"))
    }

    @Test
    fun aWaitingDownloadSaysWhyItWaitsAndThatTheCutOutFollows() {
        val wifi = CutoutText.modelBody(ModelUi.Waiting(false), model, us)
        assertTrue(wifi, wifi.startsWith("Waiting for Wi-Fi"))
        assertTrue(wifi, wifi.contains("mobile data") && wifi.contains("battery"))
        assertTrue(wifi, wifi.endsWith(CutoutText.MODEL_NOTE))
        val any = CutoutText.modelBody(ModelUi.Waiting(true), model, us)
        assertTrue(any, any.startsWith("Waiting for a connection"))
        assertEquals("Waiting to download", CutoutText.modelTitle(ModelUi.Waiting(false)))
    }

    @Test
    fun aRunningDownloadShowsItsProgressInTheDownloadScreensWords() {
        val body = CutoutText.modelBody(ModelUi.Downloading(1_500_000, 4_574_861), model, us)
        assertEquals("Downloading 32%: 1.5 MB of 4.6 MB. ${CutoutText.MODEL_NOTE}", body)
        assertTrue(CutoutText.modelBody(ModelUi.Retrying(1), model, us).endsWith(CutoutText.MODEL_NOTE))
        assertEquals(CutoutText.modelTitle(ModelUi.Downloading(1, 2)), CutoutText.modelTitle(ModelUi.Retrying(1)))
    }

    @Test
    fun aFailedDownloadSaysPlainlyWhy() {
        val offline = CutoutText.modelBody(ModelUi.Failed(WorkFailure(FailureKind.NETWORK)), model, us)
        assertEquals("The connection failed. Check it and try again.", offline)
        val full = CutoutText.modelBody(ModelUi.Failed(WorkFailure(FailureKind.NO_SPACE, needed = 4_574_861, free = 1_000_000)), model, us)
        assertTrue(full, full.contains("4.6 MB") && full.contains("1.0 MB"))
        assertTrue(CutoutText.modelBody(ModelUi.Failed(WorkFailure(FailureKind.NO_CONSENT)), model, us).contains("Downloads are off"))
        assertEquals("The model was not downloaded", CutoutText.modelTitle(ModelUi.Failed(WorkFailure(FailureKind.HTTP, code = 404))))
    }
}

package com.markfoundry.gallery.ui.viewer.lift

import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiftPolicyTest {
    private fun situation(
        supported: Boolean = true,
        covered: Boolean = false,
        model: ModelUi? = ModelUi.Ready,
        askDeclined: Boolean = false,
    ) = LiftSituation(supported, covered, model, askDeclined)

    @Test
    fun withTheModelAPressRuns() {
        assertEquals(LiftVerdict.RUN, LiftGate.decide(situation()))
    }

    @Test
    fun aCoveredPageOrAPhotoTheLiftIsNotForIsIgnoredWhateverTheModelSays() {
        for (model in listOf(ModelUi.Ready, ModelUi.Missing(0, 1), ModelUi.Corrupt(listOf("x")), null)) {
            assertEquals("covered, $model", LiftVerdict.IGNORE, LiftGate.decide(situation(covered = true, model = model)))
            assertEquals("unsupported, $model", LiftVerdict.IGNORE, LiftGate.decide(situation(supported = false, model = model)))
        }
    }

    @Test
    fun withoutTheModelTheFirstPressAsksForIt() {
        assertEquals(LiftVerdict.ASK_MODEL, LiftGate.decide(situation(model = ModelUi.Missing(0, 1))))
        assertEquals(LiftVerdict.ASK_MODEL, LiftGate.decide(situation(model = ModelUi.Corrupt(listOf("u2netp.onnx")))))
    }

    @Test
    fun afterNotNowAPressNeverAsksAgain() {
        assertEquals(LiftVerdict.IGNORE, LiftGate.decide(situation(model = ModelUi.Missing(0, 1), askDeclined = true)))
        assertEquals(LiftVerdict.IGNORE, LiftGate.decide(situation(model = ModelUi.Corrupt(listOf("x")), askDeclined = true)))
    }

    @Test
    fun aDeclinedPersonWhoDownloadedItAnotherWayStillLifts() {
        assertEquals(LiftVerdict.RUN, LiftGate.decide(situation(model = ModelUi.Ready, askDeclined = true)))
    }

    @Test
    fun whileTheModelIsOnItsWayOrBeforeTheFirstAnswerAPressDoesNothing() {
        for (model in listOf(null, ModelUi.Waiting(false), ModelUi.Downloading(1, 2), ModelUi.Retrying(1))) {
            assertEquals("$model", LiftVerdict.IGNORE, LiftGate.decide(situation(model = model)))
        }
    }

    private class Memory : LiftAskStore {
        override var declined = false
    }

    @Test
    fun theDeclineIsRememberedByTheStore() {
        val store = Memory()
        val policy = LiftAskPolicy(store)
        assertFalse(policy.declined)
        policy.noteDeclined()
        assertTrue(policy.declined)
        assertTrue("a new policy over the same store knows it (the next start)", LiftAskPolicy(store).declined)
    }

    @Test
    fun theBuzzAtEachMoment() {
        assertEquals(LiftBuzz.PRESS, LiftFeel.buzz(LiftEvent.PRESSED))
        assertEquals(LiftBuzz.LIFTED, LiftFeel.buzz(LiftEvent.LIFTED))
        assertEquals(LiftBuzz.NOTHING_THERE, LiftFeel.buzz(LiftEvent.NO_SUBJECT))
        assertEquals(LiftBuzz.NOTHING_THERE, LiftFeel.buzz(LiftEvent.COULD_NOT))
    }

    @Test
    fun reducedMotionHasNoShimmerNoRiseAndNoPulseButTheSameDim() {
        val normal = LiftLook.of(reducedMotion = false)
        val reduced = LiftLook.of(reducedMotion = true)
        assertEquals(0.35f, normal.dim, 0f)
        assertEquals(normal.dim, reduced.dim, 0f)
        assertTrue(normal.shimmer && normal.pulse && normal.rise > 0f)
        assertFalse(reduced.shimmer || reduced.pulse)
        assertEquals(0f, reduced.rise, 0f)
    }

    @Test
    fun theLiftIsForStillPhotosOfTheLibraryOnly() {
        val photo = testItem(1)
        assertTrue(LiftGate.supported(photo, 36))
        assertFalse("a video", LiftGate.supported(testItem(2, isVideo = true), 36))
        assertFalse("a GIF", LiftGate.supported(photo.copy(mime = "image/gif", name = "a.gif"), 36))
        assertFalse("a RAW file", LiftGate.supported(photo.copy(mime = "image/x-adobe-dng", name = "a.dng"), 36))
        assertFalse("a vector", LiftGate.supported(photo.copy(mime = "image/svg+xml", name = "a.svg"), 36))
        assertFalse("in the Trash", LiftGate.supported(photo.copy(expiresSec = 100), 36))
        assertFalse("untyped in MediaStore", LiftGate.supported(photo.copy(untyped = true), 36))
        assertFalse("AVIF on Android 11", LiftGate.supported(photo.copy(mime = "image/avif", name = "a.avif"), 30))
    }
}

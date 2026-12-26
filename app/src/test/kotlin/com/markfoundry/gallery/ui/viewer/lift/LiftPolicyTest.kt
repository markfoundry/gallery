package com.markfoundry.gallery.ui.viewer.lift

import android.content.SharedPreferences
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.testItem
import com.markfoundry.gallery.ui.viewer.ZOOM_START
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

    /** A SharedPreferences in memory: what the store writes is what a later start reads. */
    private class MemoryPrefs(val values: MutableMap<String, Any?> = HashMap()) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = values
        override fun getString(key: String?, defValue: String?): String? = values[key] as String? ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = values[key] as Int? ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = values[key] as Long? ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = values[key] as Float? ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as Boolean? ?: defValue
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = HashMap<String, Any?>()
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { pending[key] = values }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun remove(key: String) = apply { pending[key] = null }
            override fun clear() = apply { values.clear() }
            override fun commit(): Boolean = true.also { apply() }
            override fun apply() {
                values.putAll(pending)
            }
        }
    }

    @Test
    fun theDeclineIsKeptInTheHintsFileUnderItsOwnKey() {
        val prefs = MemoryPrefs()
        assertFalse(PrefsLiftAskStore(prefs).declined)
        LiftAskPolicy(PrefsLiftAskStore(prefs)).noteDeclined()
        assertEquals(true, prefs.values[PrefsLiftAskStore.KEY])
        assertEquals("grid_hints", PrefsLiftAskStore.FILE)
        // The next start: a new store over the same file says no to the sheet, and a press is ignored.
        val next = LiftAskPolicy(PrefsLiftAskStore(prefs))
        assertTrue(next.declined)
        assertEquals(LiftVerdict.IGNORE, LiftGate.decide(situation(model = ModelUi.Missing(0, 1), askDeclined = next.declined)))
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
        assertTrue("a still photo is drawn lifted", normal.picture && reduced.picture)
    }

    @Test
    fun pastTheDetailLayerThePictureIsDrawnOnlyWhileThePhotoOnScreenIsNoWiderThanItsPreview() {
        val look = LiftLook.of(reducedMotion = false)
        val zoomed = 2f
        val edge = look.shown(zoomed, 1600f, previewW = 1600)
        assertTrue("1:1 is still drawn", edge.picture && edge.rise > 0f)
        val past = look.shown(zoomed, 1600.5f, previewW = 1600)
        assertFalse("the 1600 px preview would be softer than the photo", past.picture)
        assertEquals(0f, past.rise, 0f)
        assertEquals(LiftLook.DIM, past.dim, 0f)
        assertTrue("the shimmer runs on the outline", past.shimmer)
        assertFalse(LiftLook.of(reducedMotion = true).shown(zoomed, 5000f, previewW = 1600).picture)
    }

    @Test
    fun theLineIsThePreviewsWidthSoALandscapeAndAPortraitPhotoStopAtDifferentZooms() {
        val screen = 1080f
        // 4:3 landscape: preview 1600 x 1200, fitted to the screen's width.
        assertTrue(LiftLook.pictureFits(1.48f, screen * 1.48f, 1600))
        assertFalse(LiftLook.pictureFits(1.5f, screen * 1.5f, 1600))
        // 3:4 portrait: preview 1200 x 1600, fitted to the screen's width as well (a tall screen).
        assertTrue(LiftLook.pictureFits(1.11f, screen * 1.11f, 1200))
        assertFalse("past 1.1x the detail layer is sharper, and the preview is no longer 1:1 at 1.12x", LiftLook.pictureFits(1.12f, screen * 1.12f, 1200))
    }

    @Test
    fun aTallPhotoWhosePreviewIsNarrowerThanTheScreenIsStillDrawnUntilTheDetailLayerComesIn() {
        // 9:16 (a phone screenshot): preview 900 x 1600 under a 1080 px wide photo at rest.
        val screen = 1080f
        assertTrue("at rest", LiftLook.pictureFits(1f, screen, 900))
        assertTrue("up to where the detail layer starts", LiftLook.pictureFits(ZOOM_START, screen * ZOOM_START, 900))
        assertFalse("then the sharper layer is under it", LiftLook.pictureFits(1.12f, screen * 1.12f, 900))
        assertTrue(LiftLook.of(reducedMotion = false).shown(1f, screen, 900).picture)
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

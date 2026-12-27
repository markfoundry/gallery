package com.markfoundry.gallery.ui.people

import com.markfoundry.gallery.ml.HoldReason
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The controller's error wrapper and the "photos are missing" copy (review 25 Dec: P0 3, P2 People). */
class PeopleSafetyTest {
    private val us = Locale.US

    @Test
    fun aFailingTaskReportsItsErrorInsteadOfThrowing() = runBlocking {
        val seen = ArrayList<Throwable>()
        val boom = IllegalStateException("database is locked")
        val r = PeopleTasks.guarded(seen::add) { throw boom }
        assertNull(r)
        assertSame(boom, seen.single())
    }

    @Test
    fun aTaskThatWorksReturnsItsValueAndReportsNothing() = runBlocking {
        val seen = ArrayList<Throwable>()
        assertEquals(7, PeopleTasks.guarded(seen::add) { 7 })
        assertTrue(seen.isEmpty())
    }

    @Test
    fun aCancelledTaskIsNotAnError() = runBlocking {
        val seen = ArrayList<Throwable>()
        try {
            PeopleTasks.guarded(seen::add) { throw CancellationException("newer library") }
            fail("cancellation must propagate")
        } catch (_: CancellationException) {
        }
        assertTrue(seen.isEmpty())
    }

    @Test
    fun everyEncryptionClaimSaysWhatIsNotEncryptedToo() {
        // FaceStore seals face vectors and names only; photo ids, face boxes, groups and "Not X" links are plain. The copy says
        // "the numbers made from each face" for the vectors, in plain words (not "that tell faces apart", which says what recognition
        // does), and still names both things that are sealed.
        val claims = listOf(PeopleText.CONSENT_STAYS_BODY, PeopleText.SETTINGS_AT_REST, PeopleText.PRIVACY_AT_REST)
        for (c in claims) {
            assertTrue(c, c.contains("numbers", ignoreCase = true) && c.contains("names", ignoreCase = true))
            assertFalse(c, c.contains("vector", ignoreCase = true))
            assertTrue(c, c.contains("encrypted"))
            assertTrue(c, c.contains("not") && c.contains("grouped") || c.contains("groups are not"))
            assertTrue(c, c.contains("Where faces are") || c.contains("face positions"))
        }
    }

    @Test
    fun theConsentPromiseMatchesWhenBackgroundScansRun() {
        // The default background pass needs the charger AND an idle phone (ScanPolicy), so the consent copy says both.
        val c = com.markfoundry.gallery.ml.ScanPolicy.background(onlyWhileCharging = true)
        assertTrue(c.requiresCharging && c.requiresDeviceIdle)
        assertTrue(PeopleText.CONSENT_SCAN_BODY.contains("charging"))
        assertTrue(PeopleText.CONSENT_SCAN_BODY.contains("not in use"))
    }

    @Test
    fun theMissingBannerSaysHowManyAndWhy() {
        assertEquals(
            "No photos could be read just now, so People kept the faces from 1 photo.",
            PeopleText.missingBanner(MissingPhotos(1, HoldReason.EMPTY_LIBRARY, partial = false), us),
        )
        assertEquals(
            "1,204 photos with faces have been missing for 30 days. People kept their faces in case they did not load.",
            PeopleText.missingBanner(MissingPhotos(1204, HoldReason.TOO_MANY, partial = false), us),
        )
        assertEquals(
            "3 photos with faces have been missing for 30 days while a memory card or drive is out. People kept their faces in case they are on it.",
            PeopleText.missingBanner(MissingPhotos(3, HoldReason.VOLUME_MISSING, partial = false), us),
        )
        assertTrue(PeopleText.forgetMissingBody(HoldReason.VOLUME_MISSING).contains("put it back"))
        assertEquals(
            "980 photos with faces have been out of sight for 30 days. People kept their faces in case they are only unselected.",
            PeopleText.missingBanner(MissingPhotos(980, HoldReason.TOO_MANY, partial = true), us),
        )
        assertEquals("Forget 1,204 photos?", PeopleText.forgetMissingTitle(1204, us))
        assertTrue(PeopleText.forgetMissingBody(HoldReason.EMPTY_LIBRARY).contains("try again later"))
        assertFalse(PeopleText.forgetMissingBody(HoldReason.TOO_MANY).contains("try again later"))
        assertEquals("Forgot 1 photo", PeopleText.forgotMissing(1, us))
    }
}

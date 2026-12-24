package com.markfoundry.gallery.ui.people

import com.markfoundry.gallery.ml.HoldReason
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
    fun theMissingBannerSaysHowManyAndWhy() {
        assertEquals(
            "No photos could be read just now, so People kept the faces from 1 photo.",
            PeopleText.missingBanner(MissingPhotos(1, HoldReason.EMPTY_LIBRARY, partial = false), us),
        )
        assertEquals(
            "1,204 photos with faces are missing, so People kept their faces in case they did not load.",
            PeopleText.missingBanner(MissingPhotos(1204, HoldReason.TOO_MANY, partial = false), us),
        )
        assertEquals(
            "980 photos with faces have been out of sight for 30 days. People kept their faces in case they are only unselected.",
            PeopleText.missingBanner(MissingPhotos(980, HoldReason.TOO_MANY, partial = true), us),
        )
        assertEquals("Forget 1,204 photos?", PeopleText.forgetMissingTitle(1204, us))
        assertEquals("Forgot 1 photo", PeopleText.forgotMissing(1, us))
    }
}

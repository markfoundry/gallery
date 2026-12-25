package com.markfoundry.gallery.actions

import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** A rotated copy says where it landed, so the screen can tell when that folder is not blurred (docs/PRIVATE-BLUR.md). */
class RotateOutcomeLandingTest {
    @Test
    fun aCopyCarriesTheFolderItLandedIn() {
        val out = RotateOutcome(WriteResult.COPIED, "Saved a rotated copy").landedIn("Pictures/")
        assertEquals("Pictures/", out.copyPath)
        assertEquals("Saved a rotated copy", out.message)
    }

    @Test
    fun anInPlaceRotateOrAFailureHasNoCopyFolder() {
        val done = RotateOutcome(WriteResult.DONE, "Rotated")
        assertSame(done, done.landedIn("Pictures/"))
        assertNull(done.landedIn("Pictures/").copyPath)
        assertNull(RotateOutcome(WriteResult.FAILED, "no").landedIn("Pictures/").copyPath)
    }

    @Test
    fun aCopyWhoseFolderIsUnknownKeepsNoFolder() {
        assertNull(RotateOutcome(WriteResult.COPIED, "x").landedIn(null).copyPath)
    }
}

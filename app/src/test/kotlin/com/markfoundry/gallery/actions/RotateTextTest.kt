package com.markfoundry.gallery.actions

import com.markfoundry.gallery.AppInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the snackbar and the dialog say, in plain words (owner request 12-25). */
class RotateTextTest {
    @Test
    fun aLosslessRotateInPlaceSaysItStayedTheSame() {
        assertEquals("Rotated, still HEIC, same size", RotateText.rotatedInPlace("HEIC"))
        assertEquals("Rotated", RotateText.rotatedInPlace("JPEG"))
    }

    @Test
    fun aCopySaysItsFormat() {
        assertEquals("Saved a rotated copy as HEIC", RotateText.copySaved("HEIC"))
        assertEquals("Saved a rotated copy as PNG", RotateText.copySaved("PNG"))
        assertEquals("Saved a rotated copy", RotateText.copySaved("JPEG"))
    }

    @Test
    fun theOfferNamesTheFormatAndWhatAJpegCosts() {
        val o = RotateText.offer("HEIC", "${AppInfo.NAME} could not turn this HEIC without changing it.")
        assertTrue(o.title.contains("JPEG"))
        assertTrue(o.body.contains("${AppInfo.NAME} could not turn this HEIC"))
        assertTrue(o.body.contains("original stays"))
        assertEquals("Save as JPEG copy", o.confirm)
        assertFalse(o.body.contains("  "))
    }

    @Test
    fun aPngOfferWarnsThatTransparencyGoes() {
        assertTrue(RotateText.offer("PNG", "x").body.contains("transparent"))
        assertFalse(RotateText.offer("AVIF", "x").body.contains("transparent"))
    }

    @Test
    fun theFailureLineIsTheOldOne() {
        assertEquals("Could not rotate. The file could not be changed.", RotateText.failed())
    }
}

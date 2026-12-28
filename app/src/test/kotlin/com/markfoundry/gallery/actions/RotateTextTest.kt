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
    fun aRefusedTurnSaysNothingChangedAndWhatToCheck() {
        val text = RotateText.unsettled()
        assertTrue(text.contains("Nothing changed"))
        assertTrue("the card or the location access may be the cause, not only space", text.contains("card in, location access on"))
        assertFalse("no 'try again in a moment' for something that does not clear", text.contains("moment"))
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
    fun aJpegCopyThatWillBeSmallerSaysItsSizeInsteadOfPromisingThePicture() {
        val plain = RotateText.offer("AVIF", "x")
        assertTrue(plain.body.contains("keeps the picture"))
        assertFalse(plain.body.contains("smaller"))
        val shrunk = RotateText.offer("HEIC", "x", RotateText.Shrink(7000, 5000, 3500, 2500))
        assertTrue(shrunk.body, shrunk.body.contains("smaller"))
        assertTrue(shrunk.body, shrunk.body.contains("3500 x 2500"))
        assertTrue(shrunk.body, shrunk.body.contains("7000 x 5000"))
        assertFalse("it must not promise the whole picture", shrunk.body.contains("keeps the picture"))
        assertTrue(shrunk.body.contains("original stays"))
    }

    @Test
    fun aPngOfferWarnsThatTransparencyGoes() {
        assertTrue(RotateText.offer("PNG", "x").body.contains("transparent"))
        assertFalse(RotateText.offer("AVIF", "x").body.contains("transparent"))
    }

    @Test
    fun theHeicOfferNamesWhatTheCopyLosesAndAsksFirst() {
        val o = RotateText.heicOffer(canReadLocation = true)
        assertEquals(RotateText.OfferKind.HEIC_COPY, o.kind)
        assertEquals("Save as HEIC copy", o.confirm)
        assertEquals("Cancel", o.dismiss)
        for (lost in listOf("gain map", "thumbnail", "8-bit", "new photo", "favourites", "original stays")) {
            assertTrue("the offer must say: $lost\n${o.body}", o.body.contains(lost))
        }
        assertFalse(o.body.contains("  "))
        assertFalse(o.body.contains("location"))
        assertTrue(RotateText.heicOffer(canReadLocation = false).body.contains("location"))
        assertEquals(RotateText.OfferKind.JPEG_COPY, RotateText.offer("HEIC", "x").kind)
    }

    @Test
    fun aCopyMadeWithoutLocationAccessSaysTheLocationWasNotCopied() {
        assertEquals(
            "Saved a rotated copy as PNG. Location could not be copied: the app is not allowed to read it.",
            RotateText.copySaved("PNG", locationReadable = false),
        )
        assertEquals("Saved a rotated copy as PNG", RotateText.copySaved("PNG", locationReadable = true))
    }

    @Test
    fun aTapWhileAnotherRotateRunsIsToldWhy() {
        assertEquals("Still rotating the last photo", RotateText.stillRotating())
    }

    @Test
    fun theFailureLineIsTheOldOne() {
        assertEquals("Could not rotate. The file could not be changed.", RotateText.failed())
    }
}

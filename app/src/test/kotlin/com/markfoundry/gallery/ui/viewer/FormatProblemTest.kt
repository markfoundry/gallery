package com.markfoundry.gallery.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FormatProblemTest {
    @Test
    fun aGoneFileIsMissingWhateverItsFormat() {
        assertEquals(ImageProblem.MISSING, ImageProblem.of(missing = true, mime = "image/tiff", name = "a.tif", sdk = 35))
    }

    @Test
    fun aFormatThePhoneCannotDecodeIsUnsupported() {
        assertEquals(ImageProblem.UNSUPPORTED, ImageProblem.of(false, "image/tiff", "a.tif", 35))
        assertEquals(ImageProblem.UNSUPPORTED, ImageProblem.of(false, "image/jxl", "a.jxl", 35))
        assertEquals(ImageProblem.UNSUPPORTED, ImageProblem.of(false, "image/avif", "a.avif", 30))
        assertEquals(ImageProblem.UNSUPPORTED, ImageProblem.of(false, "image/svg+xml", "a.svg", 35))
        // Unknown to the table: nothing is promised about it either.
        assertEquals(ImageProblem.UNSUPPORTED, ImageProblem.of(false, "image/x-made-up", "a.foo", 35))
    }

    @Test
    fun aFormatThePhoneDecodesThatStillFailedIsDamaged() {
        assertEquals(ImageProblem.DAMAGED, ImageProblem.of(false, "image/jpeg", "a.jpg", 35))
        assertEquals(ImageProblem.DAMAGED, ImageProblem.of(false, "image/avif", "a.avif", 31))
        assertEquals(ImageProblem.DAMAGED, ImageProblem.of(false, "image/heic", "a.heic", 30))
    }

    @Test
    fun theCopyNamesTheFormat() {
        assertEquals("TIFF can't be shown on this phone", ImageProblem.UNSUPPORTED.title("TIFF"))
        assertEquals("This photo can't be shown on this phone", ImageProblem.UNSUPPORTED.title(""))
        assertEquals("This HEIC file looks damaged or incomplete", ImageProblem.DAMAGED.title("HEIC"))
        assertEquals("This file could not be opened", ImageProblem.MISSING.title("JPEG"))
        assertEquals("Open with another app", ImageProblem.UNSUPPORTED.action)
        assertNull(ImageProblem.MISSING.action)
    }
}

package com.markfoundry.gallery.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `ExifDates.canHold` is asked once per photo by the library index and by every Stats count: same answers, no allocation. */
class ExifCanHoldTest {
    @Test
    fun theKnownStillFormatsHoldExifInAnyCase() {
        for (m in listOf("image/jpeg", "image/jpg", "image/png", "image/webp", "image/heic", "image/heif", "image/avif", "IMAGE/JPEG", "Image/Heic", "image/WebP")) {
            assertTrue(m, ExifDates.canHold(m))
        }
    }

    @Test
    fun cameraRawFormatsHoldExifInAnyCase() {
        for (m in listOf("image/x-adobe-dng", "image/x-sony-arw", "image/x-canon-cr2", "image/x-nikon-nef")) assertTrue(m, ExifDates.canHold(m))
    }

    @Test
    fun everythingElseDoesNot() {
        for (m in listOf("image/gif", "image/bmp", "video/mp4", "video/x-matroska", "audio/mpeg", "", "image/", "image/jpegx", "xmage/x-raw", "image/svg+xml")) {
            assertFalse(m, ExifDates.canHold(m))
        }
    }
}

package com.markfoundry.gallery.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two small byte-level helpers of the HEIC re-encode. */
class ExifPayloadAndYuvTest {
    @Test
    fun theExifBlockOfAJpegComesWithItsPrefix() {
        val tiff = MetadataFixtures.tiff(little = false, orientation = 6)
        val block = ExifPayload.fromJpeg(MetadataFixtures.jpeg(exif = tiff))
        assertNotNull(block)
        assertEquals("Exif\u0000\u0000", String(block!!, 0, 6, Charsets.ISO_8859_1))
        assertTrue(tiff.contentEquals(block.copyOfRange(6, block.size)))
    }

    @Test
    fun aJpegWithoutExifOrANonJpegGivesNothing() {
        assertNull(ExifPayload.fromJpeg(MetadataFixtures.jpeg(exif = null)))
        assertNull(ExifPayload.fromJpeg(MetadataFixtures.png()))
        assertNull(ExifPayload.fromJpeg(ByteArray(0)))
        assertNull(ExifPayload.fromJpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0xFF.toByte(), 0xFF.toByte())))
    }

    @Test
    fun theXmpBlockIsNotTakenForExif() {
        val jpeg = MetadataFixtures.jpeg(exif = null, xmp = MetadataFixtures.XMP_PLAIN)
        assertNull(ExifPayload.fromJpeg(jpeg))
    }

    private fun frame(w: Int, h: Int, argb: Int): ByteArray {
        val out = ByteArray(Yuv420.size(w, h))
        val row = IntArray(w) { argb }
        for (y in 0 until h step 2) Yuv420.putRows(out, w, h, y, row, row)
        return out
    }

    @Test
    fun whiteBlackAndGreyKeepTheirLumaAndHaveNeutralChroma() {
        val white = frame(4, 2, 0xFFFFFFFF.toInt())
        assertEquals(255, white[0].toInt() and 0xFF)
        assertEquals(128, white[8].toInt() and 0xFF)
        assertEquals(128, white[9].toInt() and 0xFF)
        val black = frame(4, 2, 0xFF000000.toInt())
        assertEquals(0, black[0].toInt() and 0xFF)
        assertEquals(128, black[8].toInt() and 0xFF)
        val grey = frame(2, 2, 0xFF808080.toInt())
        assertEquals(128, grey[0].toInt() and 0xFF)
    }

    @Test
    fun redIsHighInVAndBlueIsHighInU() {
        val red = frame(2, 2, 0xFFFF0000.toInt())
        assertTrue((red[5].toInt() and 0xFF) > 200)
        assertTrue((red[4].toInt() and 0xFF) < 100)
        val blue = frame(2, 2, 0xFF0000FF.toInt())
        assertTrue((blue[4].toInt() and 0xFF) > 200)
    }

    @Test
    fun theFrameHoldsOneAndAHalfBytesAPixelAndOddSizesAreRefused() {
        assertEquals(4 * 2 * 3 / 2, Yuv420.size(4, 2))
        try {
            Yuv420.size(3, 2)
            throw AssertionError("expected a refusal")
        } catch (_: IllegalArgumentException) {
        }
    }
}

package com.markfoundry.gallery.convert

import com.markfoundry.gallery.actions.ArraySource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JpegStructureTest {
    @Test
    fun aCameraJpegHasItsExifFrameAndEnd() {
        val tiff = TiffBuilder(false).camera()
        val bytes = Jpeg.camera(tiff)
        val s = JpegStructure.read(ArraySource(bytes))!!
        val exif = s.exif!!
        assertEquals("Exif\u0000\u0000", String(bytes, exif.offset.toInt(), 6, Charsets.ISO_8859_1))
        assertEquals(6 + tiff.size, exif.length)
        assertEquals(JpegStructure.Coding.BASELINE, s.frame!!.coding)
        assertEquals(8, s.frame!!.precision)
        assertEquals(3, s.frame!!.components)
        assertEquals(4000, s.frame!!.width)
        assertEquals(3000, s.frame!!.height)
        assertTrue(s.trusted)
        assertEquals(bytes.size.toLong(), JpegStructure.imageEnd(ArraySource(bytes), s))
    }

    @Test
    fun exifIsFoundAfterAnXmpSegmentAndOnlyTheFirstExifCounts() {
        val tiff = TiffBuilder(true).camera(orientation = 6)
        val other = TiffBuilder(true).camera(orientation = 3)
        val bytes = Jpeg.file(Jpeg.xmp("<x:xmpmeta/>"), Jpeg.exif(tiff), Jpeg.exif(other), Jpeg.sof(), Jpeg.scan())
        val exif = JpegStructure.read(ArraySource(bytes))!!.exif!!
        assertEquals(6 + tiff.size, exif.length)
        assertEquals('I'.code.toByte(), bytes[exif.offset.toInt() + 6])
    }

    @Test
    fun aTruncatedOrBrokenFileGivesWhatItCanWithoutThrowing() {
        val bytes = Jpeg.camera()
        // Cut inside the APP1: no EXIF, no frame.
        val cut = bytes.copyOf(30)
        val s = JpegStructure.read(ArraySource(cut))
        assertTrue(s == null || (s.exif == null && s.frame == null))
        // A segment length that runs past the end.
        val bad = Jpeg.SOI + byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0x7F, 0x00) + ByteArray(20)
        assertNull(JpegStructure.read(ArraySource(bad))?.exif)
        // Not a JPEG at all.
        assertNull(JpegStructure.read(ArraySource("RIFF....WEBP".toByteArray())))
        // Cut inside the scan: no end of image.
        val noEnd = bytes.copyOf(bytes.size - 4)
        assertNull(JpegStructure.imageEnd(ArraySource(noEnd), JpegStructure.read(ArraySource(noEnd))!!))
    }

    @Test
    fun stuffedBytesAndRestartMarkersDoNotEndTheImageButTrailingDataIsCounted() {
        val trailer = ByteArray(5000) { 7 }
        val bytes = Jpeg.camera(trailer = trailer)
        val s = JpegStructure.read(ArraySource(bytes))!!
        assertEquals((bytes.size - trailer.size).toLong(), JpegStructure.imageEnd(ArraySource(bytes), s))
    }

    @Test
    fun progressiveAndGrayAreTrustedButCmykTwelveBitArithmeticAndLosslessAreNot() {
        fun trusted(vararg parts: ByteArray) = JpegStructure.read(ArraySource(Jpeg.file(*parts, Jpeg.scan())))!!.trusted
        assertTrue(trusted(Jpeg.sof(marker = 0xC2)))
        assertTrue(trusted(Jpeg.sof(marker = 0xC1)))
        assertTrue(trusted(Jpeg.sof(components = 1)))
        assertFalse(trusted(Jpeg.sof(components = 4)))
        assertFalse(trusted(Jpeg.adobe(2), Jpeg.sof(components = 3)))
        assertFalse(trusted(Jpeg.sof(precision = 12)))
        assertFalse(trusted(Jpeg.sof(marker = 0xC9)))
        assertFalse(trusted(Jpeg.sof(marker = 0xC3)))
        // Adobe transform 1 (YCbCr) with three components is an ordinary JPEG.
        assertTrue(trusted(Jpeg.adobe(1), Jpeg.sof(components = 3)))
    }

    @Test
    fun mpfSecondaryImagesAreListed() {
        val bytes = Jpeg.file(Jpeg.exif(TiffBuilder(false).camera()), Jpeg.mpf(listOf(4_000_000, 300_000)), Jpeg.sof(), Jpeg.scan())
        val s = JpegStructure.read(ArraySource(bytes))!!
        assertEquals(listOf(300_000L), s.mpfSecondarySizes)
        val none = JpegStructure.read(ArraySource(Jpeg.camera()))!!
        assertTrue(none.mpfSecondarySizes.isEmpty())
    }

    @Test
    fun iccAndXmpPresenceIsNoted() {
        val icc = Jpeg.segment(0xE2, "ICC_PROFILE\u0000".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(1, 1) + ByteArray(40))
        val s = JpegStructure.read(ArraySource(Jpeg.file(icc, Jpeg.xmp("<a hdrgm:Version=\"1.0\"/>"), Jpeg.sof(), Jpeg.scan())))!!
        assertTrue(s.hasIcc)
        assertNotNull(s.xmp)
        assertTrue(s.xmp!!.contains("hdrgm"))
    }
}

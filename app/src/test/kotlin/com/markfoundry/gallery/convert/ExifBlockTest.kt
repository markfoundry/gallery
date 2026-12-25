package com.markfoundry.gallery.convert

import com.markfoundry.gallery.actions.ArraySource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExifBlockTest {
    private fun block(tiff: ByteArray): ByteArray {
        val bytes = Jpeg.camera(tiff)
        val src = ArraySource(bytes)
        return ExifBlock.extract(src, JpegStructure.read(src)!!)!!
    }

    @Test
    fun theBlockKeepsTheExifPrefixHeifWriterNeeds() {
        val tiff = TiffBuilder(false).camera()
        val b = block(tiff)
        assertEquals("Exif\u0000\u0000", String(b, 0, 6, Charsets.ISO_8859_1))
        assertArrayEquals(tiff, b.copyOfRange(6, b.size))
    }

    @Test
    fun noExifMeansNoBlock() {
        val bytes = Jpeg.file(Jpeg.sof(), Jpeg.scan())
        val src = ArraySource(bytes)
        assertNull(ExifBlock.extract(src, JpegStructure.read(src)!!))
    }

    @Test
    fun factsReadOrientationAndGpsInBothByteOrders() {
        for (little in listOf(false, true)) {
            val f = ExifBlock.facts(block(TiffBuilder(little).camera(orientation = 6)))!!
            assertEquals(6, f.orientation)
            assertTrue(f.hasGps)
            val g = ExifBlock.facts(block(TiffBuilder(little).camera(gps = false)))!!
            assertEquals(1, g.orientation)
            assertFalse(g.hasGps)
        }
    }

    @Test
    fun aMissingOrientationTagIsNullNotAnError() {
        val t = TiffBuilder(false)
        val tiff = t.tiff(ifd0 = listOf(t.text(0x010F, "samsung")))
        val f = ExifBlock.facts(block(tiff))!!
        assertNull(f.orientation)
        // Nothing to patch: the block comes back as it was.
        assertArrayEquals(block(tiff), ExifBlock.forUpright(block(tiff), 4000, 3000))
    }

    @Test
    fun forUprightWritesOrientationOneSwapsPixelSizeAndDropsTheTurnedThumbnail() {
        for (little in listOf(false, true)) {
            val original = block(TiffBuilder(little).camera(orientation = 6, width = 4000, height = 3000, thumbnail = true))
            assertTrue(ExifBlock.facts(original)!!.hasThumbnail)
            val upright = ExifBlock.forUpright(original, 3000, 4000)!!
            assertEquals(original.size, upright.size)
            val f = ExifBlock.facts(upright)!!
            assertEquals(1, f.orientation)
            assertEquals(3000, f.pixelWidth)
            assertEquals(4000, f.pixelHeight)
            assertFalse(f.hasThumbnail)
            assertTrue(f.hasGps)
        }
    }

    @Test
    fun anUprightPhotoKeepsItsThumbnail() {
        val original = block(TiffBuilder(false).camera(orientation = 1, thumbnail = true))
        val same = ExifBlock.forUpright(original, 4000, 3000)!!
        assertTrue(ExifBlock.facts(same)!!.hasThumbnail)
        assertArrayEquals(original, same)
    }

    @Test
    fun aDamagedBlockIsRefused() {
        val good = block(TiffBuilder(false).camera())
        // Bad byte order mark.
        val badOrder = good.copyOf().also { it[6] = 'X'.code.toByte() }
        assertNull(ExifBlock.facts(badOrder))
        assertNull(ExifBlock.forUpright(badOrder, 4000, 3000))
        // IFD0 offset past the end.
        val badOffset = good.copyOf().also { it[10] = 0x7F }
        assertNull(ExifBlock.facts(badOffset))
        // Truncated in the middle of IFD0.
        assertNull(ExifBlock.facts(good.copyOf(20)))
        // Too short to be EXIF.
        assertNull(ExifBlock.facts(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun redactedGpsIsStillGps() {
        // Android zeroes the GPS values for apps without location access; the tags stay.
        val t = TiffBuilder(false)
        val tiff = t.tiff(
            ifd0 = listOf(t.short(0x0112, 1)),
            gps = listOf(t.text(0x0001, "N"), t.rationals(0x0002, 0, 0, 0, 0, 0, 0), t.text(0x0003, "E"), t.rationals(0x0004, 0, 0, 0, 0, 0, 0)),
        )
        val f = ExifBlock.facts(block(tiff))!!
        assertTrue(f.hasGps)
        assertNotNull(f)
    }

    @Test
    fun aTrimmedUprightPhotoGetsItsNewPixelSizeAndKeepsEverythingElse() {
        for (little in listOf(false, true)) {
            val original = block(TiffBuilder(little).camera(orientation = 1, width = 4001, height = 3000, thumbnail = true))
            // Without the trim flag nothing is patched, as before.
            assertArrayEquals(original, ExifBlock.forUpright(original, 4000, 3000)!!)
            val trimmed = ExifBlock.forUpright(original, 4000, 3000, resized = true)!!
            assertEquals(original.size, trimmed.size)
            val f = ExifBlock.facts(trimmed)!!
            assertEquals(4000, f.pixelWidth)
            assertEquals(3000, f.pixelHeight)
            assertEquals(1, f.orientation)
            // One pixel off does not turn the thumbnail sideways.
            assertTrue(f.hasThumbnail)
            assertTrue(f.hasGps)
        }
    }

    @Test
    fun aTurnedAndTrimmedPhotoIsBothUprightAndTheNewSize() {
        // Sensor 4001 x 3000, orientation 6: upright 3000 x 4001, encoded as 3000 x 4000.
        val original = block(TiffBuilder(false).camera(orientation = 6, width = 4001, height = 3000, thumbnail = true))
        val out = ExifBlock.forUpright(original, 3000, 4000, resized = true)!!
        val f = ExifBlock.facts(out)!!
        assertEquals(1, f.orientation)
        assertEquals(3000, f.pixelWidth)
        assertEquals(4000, f.pixelHeight)
        assertFalse(f.hasThumbnail)
    }
}

package com.markfoundry.gallery.convert

import com.markfoundry.gallery.actions.ArraySource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What `PhotoConverter.prepare` decides, on the JVM: the trim, the EXIF it leaves, the gain map and the bytes after the picture. */
class PreparePlanTest {
    private fun block(tiff: ByteArray): ByteArray {
        val src = ArraySource(Jpeg.camera(tiff))
        return ExifBlock.extract(src, JpegStructure.read(src)!!)!!
    }

    private fun go(p: PreparePlan.Frame) = p as PreparePlan.Frame.Go

    private val gainXmp = """<x:xmpmeta><rdf:Description hdrgm:Version="1.0"><Container:Item Item:Semantic="GainMap" Item:Mime="image/jpeg" Item:Length="300000"/></rdf:Description></x:xmpmeta>"""

    // The bytes after the picture ----------------------------------------------------------------------------------

    private fun after(bytes: ByteArray, ultraHdr: Boolean, allow: Allow): SkipReason? {
        val src = ArraySource(bytes)
        val info = JpegStructure.read(src)!!
        return PreparePlan.afterFile(bytes.size.toLong(), JpegStructure.imageEnd(src, info), SamsungTrailer.read(src), info, ultraHdr, allow)
    }

    @Test
    fun aGainMapExplainsTheBytesAfterThePictureOnlyWhenUltraHdrIsAllowed() {
        val hdr = Jpeg.withPictures(listOf(0 to 300_000), xmp = gainXmp)
        assertNull(after(hdr, ultraHdr = true, allow = Allow(ultraHdr = true)))
        assertEquals(SkipReason.EXTRA_DATA, after(hdr, ultraHdr = true, allow = Allow(ultraHdr = false, extraImages = true)))
        assertEquals(SkipReason.EXTRA_DATA, after(hdr, ultraHdr = true, allow = Allow(ultraHdr = false)))
    }

    @Test
    fun anExtraPictureExplainsTheBytesOnlyWhenExtraImagesAreAllowed() {
        val depth = Jpeg.withPictures(listOf(0x020002 to 90_000))
        assertNull(after(depth, ultraHdr = false, allow = Allow(extraImages = true)))
        assertEquals(SkipReason.EXTRA_DATA, after(depth, ultraHdr = false, allow = Allow(ultraHdr = true, extraImages = false)))
    }

    @Test
    fun aLargeThumbnailIsAlwaysExplainedAndNothingElseIs() {
        assertNull(after(Jpeg.withPictures(listOf(JpegStructure.MPF_THUMBNAIL_1 to 20_000)), ultraHdr = false, allow = Allow(ultraHdr = false, extraImages = false)))
        assertEquals(SkipReason.EXTRA_DATA, after(Jpeg.camera(trailer = ByteArray(20_000)), ultraHdr = false, allow = Allow.ALL))
    }

    // The frame ----------------------------------------------------------------------------------------------------

    @Test
    fun anEvenPhotoIsEncodedAsItIsWithItsExifUntouched() {
        val exif = block(TiffBuilder(false).camera(orientation = 1, width = 4000, height = 3000, thumbnail = true))
        val p = go(PreparePlan.frame(4000, 3000, hasGainmap = false, allow = Allow(), exif = exif))
        assertEquals(4000 to 3000, p.width to p.height)
        assertArrayEquals(exif, p.exif)
        assertFalse(p.dropGainmap)
    }

    @Test
    fun anOddPhotoLosesAtMostOnePixelRowOrColumnAndItsExifSaysSo() {
        for (little in listOf(false, true)) {
            val exif = block(TiffBuilder(little).camera(orientation = 1, width = 4001, height = 3001, thumbnail = true))
            val p = go(PreparePlan.frame(4001, 3001, hasGainmap = false, allow = Allow(trimOdd = true), exif = exif))
            assertEquals(4000 to 3000, p.width to p.height)
            val f = ExifBlock.facts(p.exif!!)!!
            assertEquals(4000, f.pixelWidth)
            assertEquals(3000, f.pixelHeight)
            assertTrue("the thumbnail of an upright photo stays", f.hasThumbnail)
            assertTrue(f.hasGps)
            val oneSide = go(PreparePlan.frame(4001, 3000, hasGainmap = false, allow = Allow(), exif = block(TiffBuilder(little).camera(width = 4001, height = 3000))))
            assertEquals(4000 to 3000, oneSide.width to oneSide.height)
            assertEquals(4000, ExifBlock.facts(oneSide.exif!!)!!.pixelWidth)
        }
    }

    @Test
    fun aTurnedOddPhotoIsUprightTrimmedAndWithoutItsSidewaysThumbnail() {
        // Sensor 4001 x 3000, orientation 6: the decoder gives 3000 x 4001, the encoder gets 3000 x 4000.
        val exif = block(TiffBuilder(false).camera(orientation = 6, width = 4001, height = 3000, thumbnail = true))
        val p = go(PreparePlan.frame(3000, 4001, hasGainmap = false, allow = Allow(), exif = exif))
        assertEquals(3000 to 4000, p.width to p.height)
        val f = ExifBlock.facts(p.exif!!)!!
        assertEquals(1, f.orientation)
        assertEquals(3000, f.pixelWidth)
        assertEquals(4000, f.pixelHeight)
        assertFalse(f.hasThumbnail)
    }

    @Test
    fun withoutTheTrimChoiceAnOddPhotoStaysAJpg() {
        assertEquals(PreparePlan.Frame.Kept(SkipReason.ODD_SIZE), PreparePlan.frame(4001, 3000, false, Allow(trimOdd = false), null))
        assertEquals(PreparePlan.Frame.Kept(SkipReason.ODD_SIZE), PreparePlan.frame(4000, 3001, false, Allow(trimOdd = false), null))
        // An even photo needs no choice.
        assertTrue(PreparePlan.frame(4000, 3000, false, Allow(trimOdd = false), null) is PreparePlan.Frame.Go)
    }

    @Test
    fun aSideOfOnePixelCannotBeTrimmed() {
        assertEquals(PreparePlan.Frame.Kept(SkipReason.ODD_SIZE), PreparePlan.frame(1, 3000, false, Allow(trimOdd = true), null))
    }

    @Test
    fun aGainMapTheDecoderFoundNeedsTheUltraHdrChoiceWhateverTheXmpSaid() {
        assertEquals(PreparePlan.Frame.Kept(SkipReason.ULTRA_HDR), PreparePlan.frame(4000, 3000, hasGainmap = true, allow = Allow(ultraHdr = false), exif = null))
        val p = go(PreparePlan.frame(4000, 3000, hasGainmap = true, allow = Allow(ultraHdr = true), exif = null))
        assertTrue(p.dropGainmap)
        assertFalse(go(PreparePlan.frame(4000, 3000, hasGainmap = false, allow = Allow(ultraHdr = true), exif = null)).dropGainmap)
    }

    @Test
    fun noExifStaysNoExifAndADamagedBlockKeepsTheJpg() {
        assertNull(go(PreparePlan.frame(4001, 3000, false, Allow(), exif = null)).exif)
        val damaged = block(TiffBuilder(false).camera()).copyOf().also { it[6] = 'X'.code.toByte() }
        assertEquals(PreparePlan.Frame.Kept(SkipReason.DAMAGED_DETAILS), PreparePlan.frame(4000, 3000, false, Allow(), exif = damaged))
    }
}

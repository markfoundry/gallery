package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.edit.ReplaceRules
import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The decision table of the rotate: what each kind of file gets (docs/ROTATE.md). */
class RotateRulesTest {
    private fun strategy(head: ByteArray, mime: String = "image/jpeg") = RotateRules.strategy(head, mime)

    private fun ftyp(vararg brands: String): ByteArray =
        Isobmff.box("ftyp", brands.first().toByteArray(), ByteArray(4), *brands.drop(1).map { it.toByteArray() }.toTypedArray()) + ByteArray(40)

    @Test
    fun aJpegIsRotatedLosslessly() {
        assertEquals(RotateStrategy.Jpeg, strategy(MetadataFixtures.jpeg()))
    }

    @Test
    fun theHeaderDecidesNotTheListedType() {
        // A HEIC listed as image/jpeg, a JPEG listed as image/png.
        assertEquals(RotateStrategy.Heif, strategy(ftyp("heic", "mif1"), "image/jpeg"))
        assertEquals(RotateStrategy.Jpeg, strategy(MetadataFixtures.jpeg(), "image/png"))
    }

    @Test
    fun heicAndHeifStillsAreRotatedByTheContainer() {
        assertEquals(RotateStrategy.Heif, strategy(ftyp("heic", "mif1", "heic"), "image/heic"))
        assertEquals(RotateStrategy.Heif, strategy(ftyp("mif1", "heic"), "image/heif"))
    }

    @Test
    fun sequenceBrandsAloneDoNotBlockAHeic() {
        // A real sequence has a moov box: the HEIF reader refuses it (IsobmffTest), the brands do not decide.
        assertEquals(RotateStrategy.Heif, strategy(ftyp("hevc", "msf1"), "image/heic-sequence"))
    }

    @Test
    fun aPngKeepsBeingAPng() {
        assertEquals(RotateStrategy.Png, strategy(MetadataFixtures.png(), "image/png"))
    }

    @Test
    fun anAnimatedPngIsNotRotated() {
        val png = MetadataFixtures.png()
        // acTL goes before the first IDAT: put one right after the IHDR (33 bytes in).
        val acTL = MetadataFixtures.Out().u32(8).ascii("acTL").u32(2).u32(0).u32(0).toByteArray()
        val animated = png.copyOfRange(0, 33) + acTL + png.copyOfRange(33, png.size)
        val s = strategy(animated, "image/png")
        assertTrue(s is RotateStrategy.Blocked)
        assertTrue((s as RotateStrategy.Blocked).reason.lowercase().contains("animated"))
    }

    @Test
    fun aWebpKeepsItsModeAndAnAnimatedOneIsNotRotated() {
        assertEquals(RotateStrategy.Webp(lossless = false), strategy(MetadataFixtures.webp(), "image/webp"))
        val lossless = lossless()
        assertTrue(ReplaceRules.isLosslessWebp(lossless))
        assertEquals(RotateStrategy.Webp(lossless = true), strategy(lossless, "image/webp"))
        val animated = webpWithFlags(0x02)
        assertTrue(strategy(animated, "image/webp") is RotateStrategy.Blocked)
    }

    private fun lossless(): ByteArray {
        val body = MetadataFixtures.Out().ascii("WEBP").ascii("VP8L").u32(8, little = true).bytes(ByteArray(8)).toByteArray()
        return MetadataFixtures.Out().ascii("RIFF").u32(body.size.toLong(), little = true).bytes(body).toByteArray()
    }

    private fun webpWithFlags(flags: Int): ByteArray {
        val vp8x = ByteArray(10).also { it[0] = flags.toByte() }
        val body = MetadataFixtures.Out().ascii("WEBP").ascii("VP8X").u32(10, little = true).bytes(vp8x).toByteArray()
        return MetadataFixtures.Out().ascii("RIFF").u32(body.size.toLong(), little = true).bytes(body).toByteArray()
    }

    @Test
    fun aGifIsNotRotated() {
        val gif = "GIF89a".toByteArray() + ByteArray(30)
        val s = strategy(gif, "image/gif")
        assertTrue(s is RotateStrategy.Blocked)
        assertTrue((s as RotateStrategy.Blocked).reason.contains("GIF"))
    }

    @Test
    fun anAvifIsOnlyEverAJpegCopyWhenAsked() {
        val s = strategy(ftyp("avif", "mif1"), "image/avif")
        assertTrue(s is RotateStrategy.JpegOnRequest)
        assertEquals("AVIF", (s as RotateStrategy.JpegOnRequest).format)
    }

    @Test
    fun aBmpIsOnlyEverAJpegCopyWhenAsked() {
        val bmp = "BM".toByteArray() + ByteArray(60)
        assertTrue(strategy(bmp, "image/bmp") is RotateStrategy.JpegOnRequest)
    }

    @Test
    fun aRawFileAndAFormatTheFoneCannotReadAreNotRotated() {
        val tiff = byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 42, 0) + ByteArray(40)
        assertTrue(strategy(tiff, "image/tiff") is RotateStrategy.Blocked)
        val junk = ByteArray(64) { 7 }
        assertTrue(strategy(junk, "image/x-unknown") is RotateStrategy.Blocked)
    }

    @Test
    fun withNoUsableHeaderTheListedTypeStillDecides() {
        assertEquals(RotateStrategy.Jpeg, strategy(ByteArray(0), "image/jpeg"))
        assertTrue(strategy(ByteArray(0), "image/png") == RotateStrategy.Png)
        assertTrue(strategy(ByteArray(0), "image/heic") == RotateStrategy.Heif)
    }

    @Test
    fun thePlainNamesForTheCopies() {
        assertEquals("heic", RotateRules.extensionOf(RotateStrategy.Heif))
        assertEquals("png", RotateRules.extensionOf(RotateStrategy.Png))
        assertEquals("webp", RotateRules.extensionOf(RotateStrategy.Webp(false)))
        assertEquals("image/heic", RotateRules.mimeOf(RotateStrategy.Heif))
        assertEquals("image/webp", RotateRules.mimeOf(RotateStrategy.Webp(true)))
    }

    @Test
    fun sizeCapIsOnePointThree() {
        assertEquals(1.3, RotateRules.MAX_SIZE_RATIO, 0.0)
        assertTrue(RotateRules.withinCap(130, 100))
        assertFalse(RotateRules.withinCap(131, 100))
        assertFalse(RotateRules.withinCap(10, 0))
    }

    @Test
    fun aJpegCopyOfAPhotoAboveTheNoDownsampleLimitIsDownsampledNotRefused() {
        val budget = 48_000_000L
        // A 50 MP HEIC (8000 x 6250): the decoded and the turned picture together would be 100 M pixels, so one step down.
        assertEquals(2, RotateRules.jpegSampleSize(8000, 6250, budget))
        // 12 MP fits whole.
        assertEquals(1, RotateRules.jpegSampleSize(4000, 3000, budget))
        // The long edge is held to 8192 as before, even for a thin panorama that fits the budget.
        assertEquals(3, RotateRules.jpegSampleSize(20_000, 1_000, budget))
        // A small budget (a phone with little memory) takes more steps, and never loops for ever.
        assertEquals(1, RotateRules.jpegSampleSize(0, 0, budget))
        assertTrue(RotateRules.jpegSampleSize(30_000, 30_000, 16_000_000L) in 2..256)
        // Worked by hand: 6000 x 4000 is 2 x 24 M = 48 M, exactly the budget; 8000 x 6000 at 2 is 2 x 12 M; 12000 x 9000 needs 3 (at 2 it is 54 M).
        assertEquals(1, RotateRules.jpegSampleSize(6000, 4000, budget))
        assertEquals(2, RotateRules.jpegSampleSize(8000, 6000, budget))
        assertEquals(3, RotateRules.jpegSampleSize(12_000, 9_000, budget))
    }

    @Test
    fun theJpegCopyIsDecodedDownSampledButPngWebpAndHeicAreRefusedAboveTheBudgetNeverShrunk() {
        val budget = 48_000_000L
        // The 35 MP photo from the emulator run: too big for a whole decode plus its turned copy (70 M > 48 M)...
        assertEquals(RotateRules.DecodePlan.Sample(2), RotateRules.decodePlan(ReencodeFormat.JPEG, 7000, 5000, budget))
        // ...so the formats that are never down-sampled are refused, and only the JPEG copy goes on.
        for (format in listOf(ReencodeFormat.PNG, ReencodeFormat.WEBP_LOSSLESS, ReencodeFormat.WEBP_LOSSY, ReencodeFormat.HEIC)) {
            assertTrue(format.name, RotateRules.decodePlan(format, 7000, 5000, budget) is RotateRules.DecodePlan.Refuse)
        }
        // A photo that fits whole (24 M pixels is half the budget) is decoded whole by all of them.
        for (format in ReencodeFormat.entries) {
            assertEquals(format.name, RotateRules.DecodePlan.Sample(1), RotateRules.decodePlan(format, 6000, 4000, budget))
        }
    }

    @Test
    fun aHeicEncodeNeedsEvenSidesAndRoomInTheHeapAndAJpegCopyDoesNot() {
        val budget = 48_000_000L
        val odd = RotateRules.decodePlan(ReencodeFormat.HEIC, 1001, 800, budget)
        assertTrue(odd is RotateRules.DecodePlan.Refuse)
        assertTrue((odd as RotateRules.DecodePlan.Refuse).why.contains("odd"))
        val tightHeap = RotateRules.decodePlan(ReencodeFormat.HEIC, 4000, 3000, budget, heapPixels = 8_000_000L)
        assertTrue((tightHeap as RotateRules.DecodePlan.Refuse).why.contains("HEIC encode"))
        assertEquals(RotateRules.DecodePlan.Sample(1), RotateRules.decodePlan(ReencodeFormat.JPEG, 1001, 801, budget, heapPixels = 1L))
        assertEquals(RotateRules.DecodePlan.Sample(1), RotateRules.decodePlan(ReencodeFormat.HEIC, 4000, 3000, budget, heapPixels = 12_000_000L))
    }

    @Test
    fun aHeifCopyKeepsTheOriginalExtensionAndMime() {
        assertEquals("heic" to "image/heic", RotateRules.heifCopyKind("IMG_1.heic"))
        assertEquals("heif" to "image/heif", RotateRules.heifCopyKind("IMG_1.heif"))
        assertEquals("hif" to "image/heif", RotateRules.heifCopyKind("DSC0001.HIF"))
        // The type follows the extension that was chosen, whatever the library listed: a pair that disagrees
        // makes MediaStore append the type's own extension (x_rotated.heif.heic).
        assertEquals("heif" to "image/heif", RotateRules.heifCopyKind("x.heif"))
        assertEquals("heic" to "image/heic", RotateRules.heifCopyKind("x.heic"))
        assertEquals("hif" to "image/heif", RotateRules.heifCopyKind("x.hif"))
        // A HEIC named .jpg is saved as .heic.
        assertEquals("heic" to "image/heic", RotateRules.heifCopyKind("photo.jpg"))
        assertEquals("heic" to "image/heic", RotateRules.heifCopyKind("noextension"))
    }

    @Test
    fun anInPlaceTurnOfAPhotoDatedOnlyByItsFileChangeKeepsThatDate() {
        val modified = testItem(1, takenMs = 1_650_000_000_000L).copy(dateSource = DateSource.MODIFIED)
        assertEquals(1_650_000_000_000L, RotateRules.dateToKeep(WriteResult.DONE, modified))
        // A copy is a new photo with its own date; a failed turn changes nothing; every other source of a date is untouched by a write.
        assertNull(RotateRules.dateToKeep(WriteResult.COPIED, modified))
        assertNull(RotateRules.dateToKeep(WriteResult.FAILED, modified))
        assertNull(RotateRules.dateToKeep(WriteResult.CANCELLED, modified))
        for (source in listOf(DateSource.TAKEN, DateSource.FILENAME, DateSource.ADDED, DateSource.SET, DateSource.UNKNOWN)) {
            assertNull(source.name, RotateRules.dateToKeep(WriteResult.DONE, modified.copy(dateSource = source)))
        }
    }
}

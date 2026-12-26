package com.markfoundry.gallery.convert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompressPlanTest {
    @Test
    fun theThreePresetsGoFromLightToStrongAndEachIsUsedAsItsKindsQuality() {
        // Medium is the lightest: its quality is the highest, Tiny the lowest, and a format with a quality is told exactly that number.
        val qualities = CompressPreset.entries.map { CompressPlan.quality(CompressKind.JPEG, it)!! }
        assertEquals(listOf("Medium", "Small", "Tiny"), CompressPreset.entries.map { it.label })
        assertEquals(qualities.sortedDescending(), qualities)
        assertEquals(qualities.size, qualities.toSet().size)
        for (kind in listOf(CompressKind.JPEG, CompressKind.WEBP_LOSSY)) {
            for (p in CompressPreset.entries) assertEquals(p.quality, CompressPlan.quality(kind, p))
        }
        for (p in CompressPreset.entries) assertNull(CompressPlan.quality(CompressKind.RESIZE_ONLY, p))
        // UNVERIFIED guesses (docs/HEIC-CONVERT.md): all above the point where JPEG blocks show.
        assertTrue(qualities.all { it in 40..90 })
    }

    private fun chunk(type: String, payload: ByteArray): ByteArray {
        val n = payload.size
        val len = byteArrayOf(n.toByte(), (n shr 8).toByte(), (n shr 16).toByte(), (n shr 24).toByte())
        return type.toByteArray(Charsets.ISO_8859_1) + len + payload + if (n % 2 == 1) byteArrayOf(0) else byteArrayOf()
    }

    private fun webp(vararg chunks: ByteArray): ByteArray = "RIFF".toByteArray() + byteArrayOf(0, 0, 0, 0) + "WEBP".toByteArray() + chunks.reduce { a, b -> a + b }

    private fun vp8x(flags: Int) = chunk("VP8X", byteArrayOf(flags.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0))

    @Test
    fun anAnimatedWebpIsToldByItsFlagOrItsFrames() {
        // The animation flag of VP8X, then ANIM and ANMF chunks: a copy or a replace would keep the first frame only.
        assertTrue(CompressPlan.isAnimatedWebp(webp(vp8x(0x02), chunk("ANIM", ByteArray(6)), chunk("ANMF", ByteArray(20)))))
        assertTrue(CompressPlan.isAnimatedWebp(webp(vp8x(0x12), chunk("ANMF", ByteArray(20)))))
        // A file whose flag is missing but whose ANIM chunk is there.
        assertTrue(CompressPlan.isAnimatedWebp(webp(vp8x(0x00), chunk("ANIM", ByteArray(6)))))
        // Still ones: lossy, lossless, extended with alpha or a profile.
        assertFalse(CompressPlan.isAnimatedWebp(webp(chunk("VP8 ", ByteArray(10)))))
        assertFalse(CompressPlan.isAnimatedWebp(webp(chunk("VP8L", ByteArray(10)))))
        assertFalse(CompressPlan.isAnimatedWebp(webp(vp8x(0x10), chunk("ICCP", ByteArray(8)), chunk("ALPH", ByteArray(4)), chunk("VP8 ", ByteArray(10)))))
        assertFalse(CompressPlan.isAnimatedWebp(ByteArray(0)))
        assertFalse(CompressPlan.isAnimatedWebp("RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray(Charsets.ISO_8859_1)))
    }

    private fun png(vararg chunks: Pair<String, Int>): ByteArray {
        var out = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        for ((type, n) in chunks) {
            out += byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte()) + type.toByteArray(Charsets.ISO_8859_1) + ByteArray(n) + ByteArray(4)
        }
        return out
    }

    @Test
    fun anAnimatedPngHasItsAnimationControlBeforeTheFirstImageData() {
        assertTrue(CompressPlan.isAnimatedPng(png("IHDR" to 13, "acTL" to 8, "IDAT" to 10)))
        assertFalse(CompressPlan.isAnimatedPng(png("IHDR" to 13, "sRGB" to 1, "IDAT" to 10, "acTL" to 8)))
        assertFalse(CompressPlan.isAnimatedPng(png("IHDR" to 13, "IDAT" to 10, "IEND" to 0)))
        assertFalse(CompressPlan.isAnimatedPng(ByteArray(0)))
        assertFalse(CompressPlan.isAnimatedPng(ByteArray(40)))
    }

    @Test
    fun aReplaceIsBlockedForWhatOnlyTheOpenedFileShows() {
        val plain = com.markfoundry.gallery.edit.MediaFeatures()
        val block = { mime: String, animated: Boolean, gain: Boolean, samsung: Boolean, backup: Boolean ->
            com.markfoundry.gallery.edit.ReplaceRules.block(mime, plain, hasAlpha = false, canReadLocation = true, animated = animated, hasGainmap = gain, samsungData = samsung, backupKept = backup)
        }
        assertNull(block("image/webp", false, false, false, false))
        assertEquals(com.markfoundry.gallery.edit.ReplaceBlock.ANIMATED, block("image/webp", true, false, false, false))
        assertEquals(com.markfoundry.gallery.edit.ReplaceBlock.ULTRA_HDR, block("image/jpeg", false, true, false, false))
        assertEquals(com.markfoundry.gallery.edit.ReplaceBlock.SAMSUNG_DATA, block("image/jpeg", false, false, true, false))
        assertEquals(com.markfoundry.gallery.edit.ReplaceBlock.UNDO_PENDING, block("image/jpeg", false, false, false, true))
    }

    @Test
    fun samsungDataThatACopyCannotCarryBlocksReplaceButOnlyNotesTheCopy() {
        for (k in listOf(SamsungTrailer.Kind.EDIT_HISTORY, SamsungTrailer.Kind.OTHER, SamsungTrailer.Kind.PORTRAIT)) assertTrue(k.name, CompressPlan.losesSamsungData(k))
        // Small facts about the shot are nothing to lose; a Motion Photo is told by its own feature.
        for (k in listOf(SamsungTrailer.Kind.METADATA, SamsungTrailer.Kind.MOTION, null)) assertFalse(k.toString(), CompressPlan.losesSamsungData(k))
        assertEquals(listOf(CompressPlan.SAMSUNG_DROPPED), CompressPlan.notes(samsungData = true))
        assertEquals(emptyList<String>(), CompressPlan.notes(samsungData = false))
    }

    @Test
    fun removeLocationIsHonouredWhenReplacingToo() {
        val source = mapOf("Make" to "Pixel", "GPSLatitude" to "12/1,0/1,0/1", "GPSLongitude" to "77/1,0/1,0/1", "DateTimeOriginal" to "2026:12:01 10:00:00")
        val zone = java.time.ZoneId.of("UTC")
        for (replace in listOf(false, true)) {
            val stripped = CompressPlan.exifTags(source, stripLocation = true, forReplace = replace, fileDateMs = 1_000, zone = zone, width = 100, height = 80, cameraDateMs = 1_000)
            assertFalse("replace=$replace", stripped.keys.any { it.startsWith("GPS") })
            assertEquals("Pixel", stripped["Make"])
            val kept = CompressPlan.exifTags(source, stripLocation = false, forReplace = replace, fileDateMs = 1_000, zone = zone, width = 100, height = 80, cameraDateMs = 1_000)
            assertEquals("12/1,0/1,0/1", kept["GPSLatitude"])
        }
        // A replaced original keeps the date it had: nothing is written for a photo that had no capture time.
        val undated = CompressPlan.exifTags(mapOf("Make" to "Pixel"), stripLocation = false, forReplace = true, fileDateMs = 5_000_000_000, zone = zone, width = 1, height = 1, cameraDateMs = 0)
        assertFalse(undated.containsKey("DateTimeOriginal"))
        val copy = CompressPlan.exifTags(mapOf("Make" to "Pixel"), stripLocation = false, forReplace = false, fileDateMs = 5_000_000_000, zone = zone, width = 1, height = 1, cameraDateMs = 5_000_000_000)
        assertTrue(copy.containsKey("DateTimeOriginal"))
    }

    @Test
    fun aLocationTheOwnerRemovesDoesNotNeedToBeReadable() {
        assertTrue(CompressPlan.locationReadable(canReadLocation = true, stripLocation = false))
        assertTrue(CompressPlan.locationReadable(canReadLocation = false, stripLocation = true))
        assertFalse(CompressPlan.locationReadable(canReadLocation = false, stripLocation = false))
        // So a Replace with the switch on is no longer blocked for a location Photos cannot read.
        val plain = com.markfoundry.gallery.edit.MediaFeatures()
        assertEquals(
            com.markfoundry.gallery.edit.ReplaceBlock.LOCATION_HIDDEN,
            com.markfoundry.gallery.edit.ReplaceRules.block("image/jpeg", plain, false, CompressPlan.locationReadable(false, false), backupKept = false),
        )
        assertNull(com.markfoundry.gallery.edit.ReplaceRules.block("image/jpeg", plain, false, CompressPlan.locationReadable(false, true), backupKept = false))
    }

    @Test
    fun theCopyLineSaysWhatTheCopyReallyKeeps() {
        assertEquals("IMG_1_compressed.jpg next to the original. Date and location are kept.", CompressPlan.copyLine("IMG_1_compressed.jpg", stripLocation = false, canReadLocation = true))
        assertEquals("IMG_1_compressed.jpg next to the original. The date is kept and the location is removed.", CompressPlan.copyLine("IMG_1_compressed.jpg", stripLocation = true, canReadLocation = true))
        // Removed on purpose: the same line whether or not the location could be read.
        assertEquals(CompressPlan.copyLine("a.jpg", true, true), CompressPlan.copyLine("a.jpg", true, false))
        val unreadable = CompressPlan.copyLine("IMG_1_compressed.jpg", stripLocation = false, canReadLocation = false)
        assertFalse(unreadable.contains("Date and location are kept"))
        assertTrue(unreadable.contains("location is not"))
        assertEquals("Undo works for an hour.", CompressPlan.replaceLine(false))
        assertEquals("Undo works for an hour. The location is removed.", CompressPlan.replaceLine(true))
    }

    @Test
    fun resizeKeepsTheShapeAndNeverEnlarges() {
        assertEquals(CompressPlan.Dims(4000, 3000), CompressPlan.target(4000, 3000, ResizeTo.KEEP))
        assertEquals(CompressPlan.Dims(2048, 1536), CompressPlan.target(4000, 3000, ResizeTo.PX2048))
        assertEquals(CompressPlan.Dims(810, 1080), CompressPlan.target(3000, 4000, ResizeTo.PX1080))
        // The long side is already under the limit: nothing changes.
        assertEquals(CompressPlan.Dims(1200, 800), CompressPlan.target(1200, 800, ResizeTo.PX1600))
        assertEquals(CompressPlan.Dims(1600, 1600), CompressPlan.target(1600, 1600, ResizeTo.PX1600))
        // Very thin pictures keep at least one pixel.
        assertEquals(CompressPlan.Dims(2048, 1), CompressPlan.target(20_000, 5, ResizeTo.PX2048))
    }

    @Test
    fun onlyChoicesThatShrinkThePhotoAreOffered() {
        assertEquals(listOf(ResizeTo.KEEP, ResizeTo.PX2048, ResizeTo.PX1600, ResizeTo.PX1080), CompressPlan.resizeChoices(4000, 3000))
        assertEquals(listOf(ResizeTo.KEEP, ResizeTo.PX1080), CompressPlan.resizeChoices(1500, 1000))
        assertEquals(listOf(ResizeTo.KEEP), CompressPlan.resizeChoices(1000, 800))
    }

    @Test
    fun whichFilesCanBeCompressedAndHow() {
        assertEquals(CompressKind.JPEG, CompressPlan.kind("image/jpeg", lossless = false))
        assertEquals(CompressKind.JPEG, CompressPlan.kind("IMAGE/JPG", lossless = false))
        assertEquals(CompressKind.WEBP_LOSSY, CompressPlan.kind("image/webp", lossless = false))
        // PNG and lossless WebP have no quality: only a smaller size makes them smaller.
        assertEquals(CompressKind.RESIZE_ONLY, CompressPlan.kind("image/webp", lossless = true))
        assertEquals(CompressKind.RESIZE_ONLY, CompressPlan.kind("image/png", lossless = false))
        for (m in listOf("image/heic", "image/heif", "image/avif", "image/gif", "video/mp4", "image/bmp")) assertNull(m, CompressPlan.kind(m, lossless = false))
    }

    @Test
    fun aTypeNotOfferedCompressStaysInASelectionInsteadOfFailing() {
        // A selection that holds a HEIC (or a GIF) still offers Compress for the rest: those two stay as they were.
        for (mime in listOf("image/jpeg", "image/jpg", "IMAGE/PNG", "image/webp")) assertTrue(mime, CompressPlan.offered(mime))
        for (mime in listOf("image/heic", "image/avif", "image/gif", "video/mp4")) assertFalse(mime, CompressPlan.offered(mime))
    }

    @Test
    fun theQualityOnlyAppliesToFormatsThatHaveOne() {
        assertEquals(80, CompressPlan.quality(CompressKind.JPEG, CompressPreset.MEDIUM))
        assertEquals(50, CompressPlan.quality(CompressKind.WEBP_LOSSY, CompressPreset.TINY))
        assertNull(CompressPlan.quality(CompressKind.RESIZE_ONLY, CompressPreset.TINY))
        assertTrue(CompressPlan.hasQuality(CompressKind.JPEG))
        assertFalse(CompressPlan.hasQuality(CompressKind.RESIZE_ONLY))
    }

    @Test
    fun aResizeOnlyFileWithNothingToResizeCannotShrink() {
        assertFalse(CompressPlan.canShrink(CompressKind.RESIZE_ONLY, 1000, 800))
        assertTrue(CompressPlan.canShrink(CompressKind.RESIZE_ONLY, 4000, 3000))
        assertTrue(CompressPlan.canShrink(CompressKind.JPEG, 1000, 800))
    }

    @Test
    fun warningsForWhatACopyDrops() {
        assertEquals(emptyList<String>(), CompressPlan.warnings(ultraHdr = false, motion = false))
        assertEquals(listOf(CompressPlan.HDR_DROPPED), CompressPlan.warnings(ultraHdr = true, motion = false))
        assertEquals(listOf(CompressPlan.MOTION_DROPPED), CompressPlan.warnings(ultraHdr = false, motion = true))
        assertEquals(2, CompressPlan.warnings(ultraHdr = true, motion = true).size)
        assertTrue(CompressPlan.HDR_DROPPED.contains("HDR"))
        assertTrue(CompressPlan.MOTION_DROPPED.contains("moving part"))
    }

    @Test
    fun theFileNameKeepsTheFormatAndNumbersCollisions() {
        assertEquals("IMG_1_compressed.jpg", SingleNames.compressed("IMG_1.jpg", CompressKind.JPEG, emptyList()))
        assertEquals("IMG_1_compressed.jpg", SingleNames.compressed("IMG_1.JPEG", CompressKind.JPEG, emptyList()))
        assertEquals("IMG_1_compressed2.jpg", SingleNames.compressed("IMG_1.jpg", CompressKind.JPEG, listOf("IMG_1_compressed.jpg")))
        assertEquals("IMG_1_compressed3.jpg", SingleNames.compressed("IMG_1.jpg", CompressKind.JPEG, listOf("img_1_COMPRESSED.jpg", "IMG_1_compressed2.jpg")))
        // Compressing a compressed copy continues the number instead of stacking suffixes.
        assertEquals("IMG_1_compressed2.jpg", SingleNames.compressed("IMG_1_compressed.jpg", CompressKind.JPEG, listOf("IMG_1_compressed.jpg")))
        assertEquals("shot_compressed.png", SingleNames.compressed("shot.png", CompressKind.RESIZE_ONLY, emptyList()))
        assertEquals("pic_compressed.webp", SingleNames.compressed("pic.webp", CompressKind.WEBP_LOSSY, emptyList()))
        assertEquals("photo_compressed.jpg", SingleNames.compressed(".jpg", CompressKind.JPEG, emptyList()))
        assertEquals("noext_compressed.jpg", SingleNames.compressed("noext", CompressKind.JPEG, emptyList()))
        // A lossless WebP stays a WebP (the extension follows the file, not the kind).
        assertEquals("pic_compressed.webp", SingleNames.compressed("pic.webp", CompressKind.RESIZE_ONLY, emptyList(), ext = "webp"))
    }

    @Test
    fun theLikeNameOfAHeicIsTheJpgNameWithTheNewExtension() {
        assertEquals("IMG_1.heic", SingleNames.heic("IMG_1.jpg"))
        assertEquals("IMG_1.heic", SingleNames.heic("IMG_1.JPEG"))
        assertEquals("my.photo.heic", SingleNames.heic("my.photo.jpg"))
        assertEquals("noext.heic", SingleNames.heic("noext"))
        assertTrue(SingleNames.heicTaken("DCIM/Camera/", "IMG_1.jpg", setOf(SkipRules.heicKey("dcim/camera/", "IMG_1.HEIC"))))
        assertFalse(SingleNames.heicTaken("DCIM/Camera/", "IMG_1.jpg", setOf(SkipRules.heicKey("Pictures/", "IMG_1.heic"))))
    }
}

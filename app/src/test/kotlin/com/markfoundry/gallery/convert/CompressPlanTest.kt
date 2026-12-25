package com.markfoundry.gallery.convert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompressPlanTest {
    @Test
    fun theThreePresetsAreMediumSmallAndTiny() {
        assertEquals(listOf(80, 65, 50), CompressPreset.entries.map { it.quality })
        assertEquals(listOf("Medium", "Small", "Tiny"), CompressPreset.entries.map { it.label })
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

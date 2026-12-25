package com.markfoundry.gallery.ui.drives

import com.markfoundry.gallery.ui.thumbs.ThumbBlur
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveThumbTest {
    @Test
    fun theSizeIsTheTileWidthRoundedUpToAStep() {
        // 1,080 px across 4 columns is 270 px a tile: a 320 px bucket.
        assertEquals(320, DriveThumbs.bucket(widthPx = 1_080, columns = 4))
        assertEquals(384, DriveThumbs.bucket(widthPx = 1_080, columns = 3))
    }

    @Test
    fun theSizeStaysBetweenTheLimits() {
        assertEquals(DriveThumbs.MIN_PX, DriveThumbs.bucket(widthPx = 300, columns = 8))
        assertEquals(DriveThumbs.MAX_PX, DriveThumbs.bucket(widthPx = 3_000, columns = 2))
    }

    @Test
    fun noColumnsOrWidthStillGivesASize() {
        assertTrue(DriveThumbs.bucket(0, 0) in DriveThumbs.MIN_PX..DriveThumbs.MAX_PX)
    }

    @Test
    fun theDownscaleNeverEnlarges() {
        assertEquals(1f, DriveThumbs.scale(longSide = 200, target = 320), 0f)
        assertEquals(0.1f, DriveThumbs.scale(longSide = 3_200, target = 320), 0.0001f)
    }

    @Test
    fun theCacheKeyChangesWhenTheFileDoes() {
        val a = DriveThumb("content://x/doc/1", video = false, sizePx = 320, stamp = 10)
        val b = a.copy(stamp = 11)
        assertTrue(a.cacheKey != b.cacheKey)
        assertTrue(a.cacheKey != a.copy(sizePx = 384).cacheKey)
        assertEquals(a.cacheKey, a.copy().cacheKey)
    }

    @Test
    fun aPhoneShortOfMemoryDecodesTwoAtATimeNotThree() {
        val gb = 1024L * 1024 * 1024
        assertEquals(3, DriveThumbs.lanes(lowRam = false, totalRamBytes = 8 * gb))
        assertEquals(2, DriveThumbs.lanes(lowRam = true, totalRamBytes = 8 * gb))
        assertEquals("under 6 GB of RAM", 2, DriveThumbs.lanes(lowRam = false, totalRamBytes = 4 * gb))
        assertEquals(3, DriveThumbs.lanes(lowRam = false, totalRamBytes = 6 * gb))
        assertEquals("unknown RAM is the careful answer", 2, DriveThumbs.lanes(lowRam = false, totalRamBytes = 0))
    }

    @Test
    fun theProvidersPictureIsUsedWhenItIsAtLeastThreeQuartersOfTheTile() {
        // The picture a provider makes is often 160 x 120 with bars: fine up to a tile of about 213 px, soft and barred above it.
        assertTrue(DriveThumbs.providedIsEnough(160, 160))
        assertTrue(DriveThumbs.providedIsEnough(160, 96))
        assertTrue(DriveThumbs.providedIsEnough(160, 213))
        assertFalse(DriveThumbs.providedIsEnough(160, 214))
        assertFalse(DriveThumbs.providedIsEnough(160, 320))
        assertTrue("a provider that makes a big picture is used for a big tile", DriveThumbs.providedIsEnough(512, 384))
        assertFalse(DriveThumbs.providedIsEnough(0, 160))
    }

    @Test
    fun aSharpRequestGetsThePictureAsItIsAndNeverCallsTheBlur() {
        var blurs = 0
        assertEquals("sharp", DriveThumbs.finished(false, "sharp") { blurs++; "blur" })
        assertNull(DriveThumbs.finished(false, null as String?) { blurs++; "blur" })
        assertEquals(0, blurs)
    }

    @Test
    fun aBlurredRequestGetsOnlyWhatTheBlurMakes() {
        assertEquals("blur(sharp)", DriveThumbs.finished(true, "sharp") { "blur($it)" })
    }

    @Test
    fun aBlurredRequestWhoseBlurFailsGetsNothingNotTheSharpPicture() {
        assertNull(DriveThumbs.finished(true, "sharp") { null })
        assertNull("no picture, no blur", DriveThumbs.finished(true, null as String?) { "blur" })
        // A blur that throws leaves before anything is returned: the fetcher turns it into no image.
        assertThrows(IllegalStateException::class.java) { DriveThumbs.finished(true, "sharp") { error("out of memory") } }
    }

    @Test
    fun aBlurredTileTakesTheProvidersSmallPictureAtAnySize() {
        // The tile is made at the blur's few pixels, not at its size on screen, so the small picture is enough for a 320 px tile.
        val px = DriveThumbs.decodePx(320, blurred = true)
        assertTrue(DriveThumbs.providedIsEnough(160, px))
        assertFalse("the same picture is not enough for a sharp 320 px tile", DriveThumbs.providedIsEnough(160, DriveThumbs.decodePx(320, blurred = false)))
    }

    @Test
    fun aBlurredPictureHasItsOwnKeySoTheSharpOneIsNeverServedForIt() {
        val sharp = DriveThumb("content://x/doc/1", video = false, sizePx = 320, stamp = 10)
        val blurred = sharp.copy(blurred = true)
        assertTrue(sharp.cacheKey != blurred.cacheKey)
        assertTrue(blurred.cacheKey.endsWith("~blur"))
        assertEquals(blurred.cacheKey, blurred.copy(provided = true).cacheKey)
    }

    @Test
    fun aBlurredPictureIsDecodedNoLargerThanTheBlurNeeds() {
        assertEquals(ThumbBlur.DECODE_PX, DriveThumbs.decodePx(512, blurred = true))
        assertEquals(64, DriveThumbs.decodePx(64, blurred = true))
        assertEquals(512, DriveThumbs.decodePx(512, blurred = false))
    }

    @Test
    fun aProvidersOwnThumbnailDoesNotChangeTheCacheKey() {
        val a = DriveThumb("content://x/doc/1", video = false, sizePx = 320, stamp = 10)
        assertEquals(a.cacheKey, a.copy(provided = true).cacheKey)
    }
}

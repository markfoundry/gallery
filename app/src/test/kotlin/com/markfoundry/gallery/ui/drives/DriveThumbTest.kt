package com.markfoundry.gallery.ui.drives

import org.junit.Assert.assertEquals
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
        assertEquals(3, DriveThumbs.lanes(lowRam = false))
        assertEquals(2, DriveThumbs.lanes(lowRam = true))
    }

    @Test
    fun aProvidersOwnThumbnailDoesNotChangeTheCacheKey() {
        val a = DriveThumb("content://x/doc/1", video = false, sizePx = 320, stamp = 10)
        assertEquals(a.cacheKey, a.copy(provided = true).cacheKey)
    }
}

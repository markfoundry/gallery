package com.markfoundry.gallery.ml.cutout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Size caps: the decoded working copy stays within about 12 MP, previews and stickers within their long side. */
class CutoutSizingTest {
    @Test
    fun aPhotoWithinTheCapIsLeftAlone() {
        assertEquals(PixelSize(4000, 3000), CutoutSizing.fit(4000, 3000))
        assertEquals(PixelSize(100, 50), CutoutSizing.fit(100, 50))
    }

    @Test
    fun aLargerPhotoIsScaledDownKeepingItsShape() {
        // 48 MP at 4:3: half of each side gives exactly 12 MP.
        assertEquals(PixelSize(4000, 3000), CutoutSizing.fit(8000, 6000))
        val tall = CutoutSizing.fit(6000, 12000)
        assertEquals(2.0, tall.height.toDouble() / tall.width, 0.01)
    }

    @Test
    fun theCapHoldsForOddSizesAndNeitherSideReachesZero() {
        for ((w, h) in listOf(12001 to 1000, 9999 to 7777, 50000 to 3, 3 to 50000, 4032 to 3024, 1 to 1, 20000 to 20000)) {
            val s = CutoutSizing.fit(w, h)
            assertTrue("$w x $h -> ${s.width} x ${s.height}", s.width.toLong() * s.height <= CutoutSizing.MAX_OUTPUT_PIXELS)
            assertTrue(s.width >= 1 && s.height >= 1)
        }
        assertEquals(PixelSize(1, 1), CutoutSizing.fit(0, -5))
    }

    @Test
    fun theLongSideCapScalesDownOnly() {
        assertEquals(PixelSize(1024, 768), CutoutSizing.fitLongSide(4000, 3000, 1024))
        assertEquals(PixelSize(768, 1024), CutoutSizing.fitLongSide(3000, 4000, 1024))
        assertEquals(PixelSize(500, 300), CutoutSizing.fitLongSide(500, 300, 1024))
    }

    @Test
    fun aMatteBelongsToAPhotoOfTheSameShapeEitherWayUp() {
        // 4000 x 3000 is previewed at 1600 x 1200.
        assertTrue(CutoutSizing.previewMatches(1600, 1200, 4000, 3000))
        assertTrue("the library may report it the other way up", CutoutSizing.previewMatches(1200, 1600, 4000, 3000))
        assertTrue("a pixel of rounding", CutoutSizing.previewMatches(1600, 1201, 4000, 3000))
        assertTrue("a crop box of a few pixels in the library's figures", CutoutSizing.previewMatches(1600, 1200, 4032, 3016))
        assertFalse("a crop of another shape", CutoutSizing.previewMatches(1600, 1200, 3000, 3000))
        assertFalse("16:9 is not 4:3", CutoutSizing.previewMatches(1600, 1200, 4000, 2250))
    }

    @Test
    fun aPhotoWithNoKnownSizeMatchesAnyMatte() {
        assertTrue(CutoutSizing.previewMatches(1600, 1200, 0, 0))
        assertTrue(CutoutSizing.previewMatches(10, 10, 0, 3000))
    }
}

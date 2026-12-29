package com.markfoundry.gallery.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GridMathTest {
    @Test
    fun thumbnailBucketsCoverEveryColumnCountWithFewSizes() {
        // 1080 px wide phone, 2 to 8 columns.
        val buckets = (2..8).map { GridMath.thumbBucket(1080 / it) }
        assertEquals(listOf(512, 320, 320, 192, 192, 192, 192), buckets)
        assertTrue(buckets.toSet().size <= 3)
        assertEquals(192, GridMath.thumbBucket(1))
        assertEquals(1024, GridMath.thumbBucket(5000))
        // Never more than 15% too small.
        for (px in 50..1200) assertTrue(GridMath.thumbBucket(px) >= px * 0.85f)
    }

    @Test
    fun autoScrollOnlyNearTheEdgesAndRisesLinearly() {
        // Design 7.5: 0 at the zone's inner edge, the maximum at the bar, linear in between.
        val top = 100f
        val bottom = 1100f
        assertEquals(0f, GridMath.autoScrollSpeed(600f, top, bottom, 100f, 1600f))
        assertEquals(0f, GridMath.autoScrollSpeed(200f, top, bottom, 100f, 1600f))
        assertEquals(-800f, GridMath.autoScrollSpeed(150f, top, bottom, 100f, 1600f), 0.01f)
        assertEquals(800f, GridMath.autoScrollSpeed(1050f, top, bottom, 100f, 1600f), 0.01f)
        assertEquals(-1600f, GridMath.autoScrollSpeed(100f, top, bottom, 100f, 1600f))
        // Over the bars themselves it stays at the maximum.
        assertEquals(-1600f, GridMath.autoScrollSpeed(0f, top, bottom, 100f, 1600f))
        assertEquals(1600f, GridMath.autoScrollSpeed(2000f, top, bottom, 100f, 1600f))
        assertEquals(0f, GridMath.autoScrollSpeed(10f, 0f, 0f, 100f, 1600f))
    }

    @Test
    fun aFingerHeldStillIsNotADrag() {
        // Review 30 Dec: a long press wavers a pixel or two; only a move past the touch slop arms auto-scroll.
        assertFalse(GridMath.pastSlop(2f, 3f, slop = 21f))
        assertFalse(GridMath.pastSlop(0f, 21f, slop = 21f))
        assertTrue(GridMath.pastSlop(0f, 22f, slop = 21f))
        assertTrue(GridMath.pastSlop(-16f, -16f, slop = 21f))
    }

    @Test
    fun autoScrollNeverRunsForwardPastItsEnd() {
        assertEquals(30f, GridMath.autoScrollStep(30f, scrollPx = 0, endPx = 100))
        // The last step takes only the room left, then nothing more while the finger stays at the edge.
        assertEquals(10f, GridMath.autoScrollStep(30f, scrollPx = 90, endPx = 100))
        assertEquals(0f, GridMath.autoScrollStep(30f, scrollPx = 100, endPx = 100))
        // Already past it (scrolled into the Albums by hand): no forward step, and no pull back either.
        assertEquals(0f, GridMath.autoScrollStep(30f, scrollPx = 150, endPx = 100))
        // Backward is not limited here (the grid's own top stops it).
        assertEquals(-30f, GridMath.autoScrollStep(-30f, scrollPx = 100, endPx = 100))
    }

    @Test
    fun rangeSelectAddsBothDirections() {
        val ids = listOf(10L, 11L, 12L, 13L, 14L)
        assertEquals(setOf(11L, 12L, 13L), GridMath.selectRange(emptySet(), ids::get, 1, 3, select = true))
        assertEquals(setOf(11L, 12L, 13L), GridMath.selectRange(emptySet(), ids::get, 3, 1, select = true))
        assertEquals(setOf(12L), GridMath.selectRange(emptySet(), ids::get, 2, 2, select = true))
    }

    @Test
    fun rangeSelectKeepsTheEarlierSelectionAndShrinksBack() {
        val ids = listOf(10L, 11L, 12L, 13L, 14L)
        val base = setOf(14L)
        assertEquals(setOf(10L, 11L, 12L, 14L), GridMath.selectRange(base, ids::get, 0, 2, true))
        // The finger came back to the anchor: only the anchor stays added.
        assertEquals(setOf(10L, 14L), GridMath.selectRange(base, ids::get, 0, 0, true))
    }

    @Test
    fun rangeDeselectRemovesOnlyTheRange() {
        val ids = listOf(10L, 11L, 12L, 13L, 14L)
        val base = ids.toSet()
        assertEquals(setOf(10L, 14L), GridMath.selectRange(base, ids::get, 3, 1, select = false))
    }

    @Test
    fun aFavouriteHeartPopsPastFullSizeAndSettles() {
        assertEquals(0.5f, heartPop(0f), 1e-5f)
        assertEquals(1.3f, heartPop(0.6f), 1e-5f)
        assertEquals(1f, heartPop(1f), 1e-5f)
        assertEquals(0.9f, heartPop(0.3f), 1e-5f)
        assertEquals(1f, heartPop(2f), 1e-5f)
        // Reduced motion only fades.
        assertEquals(1f, heartPop(0.3f, reduced = true), 0f)
    }
}

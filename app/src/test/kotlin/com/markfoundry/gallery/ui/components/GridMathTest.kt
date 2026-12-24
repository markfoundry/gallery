package com.markfoundry.gallery.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GridMathTest {
    @Test
    fun pinchOutPastTheMidpointDropsAColumnAndKeepsTileSize() {
        val s = GridMath.pinch(columns = 4, scale = 1.2f)
        assertEquals(3, s.columns)
        // 4 columns at 1.2x look like 3 columns at 0.9x.
        assertEquals(0.9f, s.scale, 0.001f)
    }

    @Test
    fun pinchInAddsColumns() {
        val s = GridMath.pinch(columns = 4, scale = 0.75f)
        assertEquals(5, s.columns)
        assertEquals(0.9375f, s.scale, 0.001f)
    }

    @Test
    fun smallMovesStayOnTheSameColumnCount() {
        assertEquals(PinchStep(4, 1.1f), GridMath.pinch(4, 1.1f))
        assertEquals(PinchStep(4, 0.9f), GridMath.pinch(4, 0.9f))
    }

    @Test
    fun hysteresisStopsFlickerAtTheBoundary() {
        // Just past the switch to 3 columns, a tiny move back must not return to 4.
        val switched = GridMath.pinch(4, 1.2f)
        assertEquals(3, switched.columns)
        val back = GridMath.pinch(switched.columns, switched.scale * 0.95f)
        assertEquals(3, back.columns)
    }

    @Test
    fun aBigJumpCanSkipSeveralColumns() {
        // One event is capped at 2x either way.
        assertEquals(3, GridMath.pinch(6, 3f).columns)
        assertEquals(6, GridMath.pinch(3, 0.3f).columns)
    }

    @Test
    fun limitsGiveOnlyALittle() {
        val tight = GridMath.pinch(2, 1.6f)
        assertEquals(2, tight.columns)
        assertEquals(1.12f, tight.scale, 0.001f)
        val loose = GridMath.pinch(8, 0.5f)
        assertEquals(8, loose.columns)
        assertEquals(0.9f, loose.scale, 0.001f)
        assertEquals(2, GridMath.pinch(1, 1f).columns)
        assertEquals(8, GridMath.pinch(12, 1f).columns)
    }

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
    fun autoScrollOnlyNearTheEdges() {
        val top = 100f
        val bottom = 1100f
        assertEquals(0f, GridMath.autoScrollSpeed(600f, top, bottom, 100f, 20f))
        assertTrue(GridMath.autoScrollSpeed(120f, top, bottom, 100f, 20f) < 0f)
        assertTrue(GridMath.autoScrollSpeed(1090f, top, bottom, 100f, 20f) > 0f)
        assertEquals(-20f, GridMath.autoScrollSpeed(0f, top, bottom, 100f, 20f))
        assertEquals(20f, GridMath.autoScrollSpeed(2000f, top, bottom, 100f, 20f))
        // Faster the closer to the edge.
        assertTrue(GridMath.autoScrollSpeed(1095f, top, bottom, 100f, 20f) > GridMath.autoScrollSpeed(1020f, top, bottom, 100f, 20f))
        assertEquals(0f, GridMath.autoScrollSpeed(10f, 0f, 0f, 100f, 20f))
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
}

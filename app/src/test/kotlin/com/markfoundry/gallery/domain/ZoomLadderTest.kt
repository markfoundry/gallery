package com.markfoundry.gallery.domain

import com.markfoundry.gallery.settings.Granularity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ZoomLadderTest {
    private val up = ZoomLadder.PORTRAIT
    private val wide = ZoomLadder.LANDSCAPE

    @Test
    fun laddersMatchTheDesign() {
        assertEquals(listOf(2, 3, 4, 5, 6, 8), ZoomLadder.of(landscape = false))
        assertEquals(listOf(4, 5, 7, 8, 10, 12), ZoomLadder.of(landscape = true))
    }

    @Test
    fun aSmallPinchOnlyScales() {
        assertEquals(PinchStep(4, 1.1f), ZoomLadder.pinch(up, 4, 1.1f))
        assertEquals(PinchStep(4, 0.9f), ZoomLadder.pinch(up, 4, 0.9f))
    }

    @Test
    fun crossingABoundCommitsOneStepAndKeepsTheTileSize() {
        val apart = ZoomLadder.pinch(up, 4, 1.25f)
        assertEquals(3, apart.columns)
        // A tile is (scale / columns) of the width on screen: the same before and after the commit.
        assertEquals(1.25f / 4, apart.scale / apart.columns, 1e-5f)
        val together = ZoomLadder.pinch(up, 4, 0.8f)
        assertEquals(5, together.columns)
        assertEquals(1f, together.scale, 1e-5f)
    }

    @Test
    fun aFastPinchCrossesSeveralSteps() {
        val p = ZoomLadder.pinch(up, 4, 2f)
        assertEquals(2, p.columns)
        assertEquals(1f, p.scale, 1e-5f)
        assertEquals(12, ZoomLadder.pinch(wide, 4, 0.2f).columns)
    }

    @Test
    fun theEndsOfTheLadderStopTheScale() {
        assertEquals(PinchStep(2, ZoomLadder.MAX_SCALE), ZoomLadder.pinch(up, 2, 1.6f))
        assertEquals(PinchStep(8, ZoomLadder.MIN_SCALE), ZoomLadder.pinch(up, 8, 0.5f))
        assertEquals(PinchStep(12, ZoomLadder.MIN_SCALE), ZoomLadder.pinch(wide, 12, 0.5f))
    }

    @Test
    fun aCountOffTheLadderMovesToItsNeighbour() {
        // 7 columns (a custom setting) is between 6 and 8 upright.
        assertEquals(6, ZoomLadder.pinch(up, 7, 1.3f).columns)
        assertEquals(8, ZoomLadder.pinch(up, 7, 0.7f).columns)
    }

    @Test
    fun stepsForTheAccessibilityActions() {
        assertEquals(3, ZoomLadder.step(up, 4, zoomIn = true))
        assertEquals(5, ZoomLadder.step(up, 4, zoomIn = false))
        assertNull(ZoomLadder.step(up, 2, zoomIn = true))
        assertNull(ZoomLadder.step(wide, 12, zoomIn = false))
    }

    @Test
    fun headersCoarsenAsTheGridZoomsOutButNeverFinerThanChosen() {
        assertEquals(Granularity.DAY, ZoomLadder.grouping(Granularity.DAY, 5, up, auto = true))
        assertEquals(Granularity.MONTH, ZoomLadder.grouping(Granularity.DAY, 6, up, auto = true))
        assertEquals(Granularity.YEAR, ZoomLadder.grouping(Granularity.DAY, 8, up, auto = true))
        assertEquals(Granularity.MONTH, ZoomLadder.grouping(Granularity.DAY, 10, wide, auto = true))
        assertEquals(Granularity.YEAR, ZoomLadder.grouping(Granularity.MONTH, 12, wide, auto = true))
        assertEquals(Granularity.YEAR, ZoomLadder.grouping(Granularity.YEAR, 2, up, auto = true))
        assertEquals(Granularity.MONTH, ZoomLadder.grouping(Granularity.MONTH, 3, up, auto = true))
        assertEquals(Granularity.DAY, ZoomLadder.grouping(Granularity.DAY, 8, up, auto = false))
    }
}

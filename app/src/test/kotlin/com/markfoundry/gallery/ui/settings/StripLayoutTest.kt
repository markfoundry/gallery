package com.markfoundry.gallery.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StripLayoutTest {
    @Test
    fun aSegmentThatIsInViewLeavesTheScrollAlone() {
        assertEquals(100, StripLayout.scrollTarget(scroll = 100, viewport = 400, start = 150, size = 100, max = 600))
        // Flush with either edge still counts as in view.
        assertEquals(100, StripLayout.scrollTarget(100, 400, 100, 100, 600))
        assertEquals(100, StripLayout.scrollTarget(100, 400, 400, 100, 600))
    }

    @Test
    fun aSegmentCutOnTheRightScrollsJustFarEnoughToShowItWhole() {
        // The Dot "Headers" control: the selected pill sits at the far end and starts hidden (scroll 0).
        assertEquals(380, StripLayout.scrollTarget(scroll = 0, viewport = 400, start = 700, size = 80, max = 380))
        assertEquals(120, StripLayout.scrollTarget(0, 400, 440, 80, 600))
    }

    @Test
    fun aSegmentCutOnTheLeftScrollsBackToItsStart() {
        assertEquals(200, StripLayout.scrollTarget(scroll = 300, viewport = 400, start = 200, size = 80, max = 600))
    }

    @Test
    fun theResultNeverLeavesTheStrip() {
        assertEquals(380, StripLayout.scrollTarget(0, 400, 900, 80, 380))
        assertEquals(0, StripLayout.scrollTarget(50, 400, -10, 80, 600))
        // Nothing to scroll: stay at zero whatever the bounds say.
        assertEquals(0, StripLayout.scrollTarget(0, 400, 700, 80, 0))
    }

    @Test
    fun aSegmentWiderThanTheWindowLinesUpItsStart() {
        assertEquals(50, StripLayout.scrollTarget(0, 300, 50, 300, 600))
        assertEquals(50, StripLayout.scrollTarget(0, 300, 50, 400, 800))
    }

    @Test
    fun lookPreviewsKeepTheirEqualSharesWhileTheLongestNameFits() {
        // 5 previews, 8 px apart, on 1000 px: 193 px each (whole pixels). "Magazine" at 150 px fits.
        assertNull(StripLayout.lookTileWidth(availablePx = 1000, gapPx = 8, count = 5, widestLabelPx = 150))
        assertNull(StripLayout.lookTileWidth(1000, 8, 5, 193))
    }

    @Test
    fun lookPreviewsGrowToTheLongestNameAndScrollWhenItDoesNotFit() {
        // Large text: "Magazine" needs 230 px, more than the 193 px share, so every preview is 230 px wide.
        assertEquals(230, StripLayout.lookTileWidth(1000, 8, 5, 230))
        assertEquals(194, StripLayout.lookTileWidth(1000, 8, 5, 194))
    }

    @Test
    fun noPreviewsMeansNoPlan() {
        assertNull(StripLayout.lookTileWidth(1000, 8, 0, 230))
    }

    @Test
    fun aSegmentIsCountedFromTheStartEdgeAndMirroredInRightToLeftText() {
        // A 300 px strip of three 100 px segments, laid out at 0, 100 and 200 from the left.
        assertEquals(0, StripLayout.fromStart(0, 100, 300, rtl = false))
        assertEquals(200, StripLayout.fromStart(200, 100, 300, rtl = false))
        // In RTL the segment at the right end is the first one: it starts 0 from the start edge (the right), the leftmost starts 200 from it.
        assertEquals(0, StripLayout.fromStart(200, 100, 300, rtl = true))
        assertEquals(200, StripLayout.fromStart(0, 100, 300, rtl = true))
        assertEquals(100, StripLayout.fromStart(100, 100, 300, rtl = true))
    }
}

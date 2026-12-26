package com.markfoundry.gallery.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentWidthsTest {
    @Test
    fun labelsThatFitTheirEqualShareKeepTheEqualShares() {
        // "System | Light | Dark" on a 300 wide track: each needs less than 100.
        assertNull(SegmentWidths.fixed(listOf(80f, 60f, 54f), 300f))
        assertNull(SegmentWidths.fixed(listOf(100f, 100f, 100f), 300f))
    }

    @Test
    fun oneLongLabelNextToShortOnesTakesTheSpareWidthAndFillsTheTrack() {
        // "Dark | Light | Match phone theme": 54, 60 and 152 need 266 of 296; the long one does not fit 296 / 3 = 98.7.
        val w = SegmentWidths.fixed(listOf(54f, 60f, 152f), 296f)
        assertNotNull(w)
        assertEquals(296f, w!!.sum(), 0.001f)
        listOf(54f, 60f, 152f).forEachIndexed { i, natural -> assertTrue("segment $i keeps at least its label", w[i] >= natural) }
        // Equal extra for each.
        assertEquals(w[0] - 54f, w[2] - 152f, 0.001f)
    }

    @Test
    fun labelsThatDoNotFitSideBySideScrollAsBefore() {
        assertNull(SegmentWidths.fixed(listOf(120f, 130f, 150f, 90f), 300f))
        assertNull(SegmentWidths.fixed(listOf(60f, 60f, 200f), 300f))
    }

    @Test
    fun noLabelsMeansNoPlan() {
        assertNull(SegmentWidths.fixed(emptyList(), 300f))
    }
}

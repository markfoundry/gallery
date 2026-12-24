package com.markfoundry.gallery.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import com.markfoundry.gallery.ui.components.dot.DotContainerShape
import com.markfoundry.gallery.ui.components.dot.bubbleDots
import com.markfoundry.gallery.ui.components.dot.dotCheckStep
import com.markfoundry.gallery.ui.components.dot.dotInsetStep
import com.markfoundry.gallery.ui.components.dot.rollRows
import com.markfoundry.gallery.ui.components.dot.shutterApplies
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** DESIGN-DOT 5: the pure parts of the Dot component variants (group position, tool values). */
class DotVariantsTest {
    @Test
    fun segmentShapeKnowsItsPlaceInTheGroup() {
        val shapes = (0 until 3).map { segmentShape(it, 3) as SegmentShape }
        assertEquals(listOf(true, false, false), shapes.map { it.first })
        assertEquals(listOf(false, false, true), shapes.map { it.last })
        val only = segmentShape(0, 1) as SegmentShape
        assertTrue(only.first && only.last)
        assertEquals(segmentShape(1, 3), segmentShape(1, 3))
        assertFalse(segmentShape(1, 3) == segmentShape(1, 4))
    }

    @Test
    fun dotFormIsSquareWhereRowsMeetAndRoundAtTheEnds() {
        val middle = segmentShape(1, 3).forDot() as RoundedCornerShape
        val top = segmentShape(0, 3).forDot() as RoundedCornerShape
        assertFalse(middle == top)
        assertEquals(DotContainerShape, RoundedCornerShape(com.markfoundry.gallery.ui.theme.DotCorners.large).forDot())
    }

    @Test
    fun toolValueIsTheLeadingCountOrNothing() {
        assertEquals("3", toolCount("3 items"))
        assertEquals("1,204", toolCount("1,204 people"))
        assertNull(toolCount("Locked"))
        assertNull(toolCount("Empty"))
        assertNull(toolCount("Not set up"))
        assertNull(toolCount(""))
        // Too long for the dot sheet at the end of a row: the mono status shows instead.
        assertNull(toolCount("1234567 items"))
    }

    @Test
    fun tileSelectionStepsInsetFirstThenTheCheck() {
        // 7.D4: inset in 2 steps over the first 50 of 95 ms, then the check in 3 steps; the first step lands at once.
        assertEquals(0f, dotInsetStep(0f))
        assertEquals(0.5f, dotInsetStep(0.01f))
        assertEquals(1f, dotInsetStep(50f / 95f))
        assertEquals(0, dotCheckStep(50f / 95f))
        assertEquals(1, dotCheckStep(51f / 95f))
        assertEquals(3, dotCheckStep(1f))
        // Monotonic, so deselecting runs the same steps backwards.
        val steps = (0..95).map { dotCheckStep(it / 95f) }
        assertEquals(steps.sorted(), steps)
    }

    @Test
    fun bubbleRollsByDotRowsAndShortensTheYear() {
        assertEquals(0, rollRows(0f))
        assertEquals(1, rollRows(0.1f))
        assertEquals(7, rollRows(1f))
        assertEquals("DEC 26", bubbleDots("Dec 2026"))
        assertEquals("2026", bubbleDots("2026"))
        assertEquals("A", bubbleDots("a"))
        assertEquals("4.2 MB", bubbleDots("4.2 MB"))
    }

    @Test
    fun theShutterIsForPushesAndPopsOnly() {
        assertTrue(shutterApplies("albums", "albums/hidden"))
        assertTrue(shutterApplies("settings", "photos"))
        assertFalse(shutterApplies("photos", "viewer"))
        assertFalse(shutterApplies("viewer", "photos"))
        assertFalse(shutterApplies("photos", "albums"))
        assertFalse(shutterApplies(null, "photos"))
        assertFalse(shutterApplies("photos", "photos"))
    }
}

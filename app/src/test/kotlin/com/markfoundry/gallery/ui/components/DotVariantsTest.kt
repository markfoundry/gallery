package com.markfoundry.gallery.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import com.markfoundry.gallery.ui.components.dot.DotContainerShape
import com.markfoundry.gallery.ui.components.dot.ShutterRoutes
import com.markfoundry.gallery.ui.components.dot.bubbleDots
import com.markfoundry.gallery.ui.components.dot.dotCheckStep
import com.markfoundry.gallery.ui.components.dot.dotInsetStep
import com.markfoundry.gallery.ui.components.dot.dotsFit
import com.markfoundry.gallery.ui.components.dot.dotsNeedPx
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
    fun theSidesOfJoinedRowsMeetAtTheDividerWithNoNotchInTheOutline() {
        // Rows of 100 px with a 3 px gap, as the Dot group lays them out; each row draws its sides from 'gap above its top' to segmentBottom.
        val gap = 3f
        val half = 0.5f
        val heights = listOf(100f, 140f, 100f)
        var top = 0f
        var previousBottom: Float? = null
        for ((i, h) in heights.withIndex()) {
            val last = i == heights.lastIndex
            val sideFrom = if (i == 0) top + half else top - gap
            previousBottom?.let { assertEquals("row $i starts where row ${i - 1} ended", it, sideFrom, 0f) }
            previousBottom = top + segmentBottom(h, half, last)
            top += h + gap
        }
        assertEquals("the last row closes at its own outline", heights.last() - half, segmentBottom(heights.last(), half, last = true), 0f)
        assertEquals("a row that is not last runs to the row below", 100f, segmentBottom(100f, half, last = false), 0f)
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
        // cloudlib: the cloud viewer closes with a swipe down too, so no blades over it either way.
        assertFalse(shutterApplies("cloud-library", "cloud-viewer"))
        assertFalse(shutterApplies("cloud-viewer", "cloud-library"))
        assertTrue(shutterApplies("backup", "cloud-library"))
        assertFalse(shutterApplies("photos", "albums"))
        assertFalse(shutterApplies(null, "photos"))
        assertFalse(shutterApplies("photos", "photos"))
    }

    @Test
    fun dotTextThatFellBackToMonoComesBackWhenTheWidthIsThereAgain() {
        // 30 pitches at a smallest pitch of 3.35 px need 100.5 px: 101.
        val need = dotsNeedPx(30, 3.35f)
        assertEquals(101, need)
        assertFalse("portrait at 150%: too narrow, mono", dotsFit(bounded = true, maxWidth = 100, needPx = need))
        assertTrue("landscape: room again, dots", dotsFit(bounded = true, maxWidth = 640, needPx = need))
        assertTrue("the same line both ways", dotsFit(bounded = true, maxWidth = 101, needPx = need))
        assertTrue(dotsFit(bounded = false, maxWidth = 0, needPx = need))
        assertEquals(dotsNeedPx(1, 3f), dotsNeedPx(0, 3f))
    }

    @Test
    fun aPredictiveBackGesturePlaysNoShutterAfterItsPop() {
        val routes = ShutterRoutes()
        assertTrue(routes.changed("albums", "albums/hidden"))
        // The gesture pops back to albums with the normal pop animation: no blades over the screen it already shows.
        routes.gesturePop("albums")
        assertFalse(routes.changed("albums/hidden", "albums"))
        // The note is used once: a later push and pop play the shutter again.
        assertTrue(routes.changed("albums", "albums/hidden"))
        assertTrue(routes.changed("albums/hidden", "albums"))
        // A cancelled gesture, then a push elsewhere: the push still plays.
        routes.gesturePop("settings")
        assertTrue(routes.changed("settings/look", "settings/privacy"))
    }
}

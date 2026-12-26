package com.markfoundry.gallery.ui.tour

import com.markfoundry.gallery.ui.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TourTimelineTest {
    private fun lift(t: Float) = LiftTimeline.at(t)

    @Test
    fun theLiftLoopStartsAndEndsAtRest() {
        for (t in listOf(0f, 0.3f, 6.8f, 6.99f)) {
            val f = lift(t)
            assertEquals("t=$t", 0f, f.dim, 0f)
            assertEquals(0f, f.lift, 0f)
            assertEquals(0f, f.actions, 0f)
            assertEquals(0f, f.ring, 0f)
            assertNull(f.sheen)
        }
        assertEquals("the loop wraps", lift(0.2f), lift(LiftTimeline.LOOP + 0.2f))
    }

    @Test
    fun thePressRingGrowsForAboutTheLongPressTimeThenTheSubjectLifts() {
        assertEquals(0f, lift(LiftTimeline.PRESS_START).ring, 0f)
        assertEquals(0.5f, lift(LiftTimeline.PRESS_START + 0.5f).ring, 0.001f)
        assertTrue("the ring is the long press: about a second", LiftTimeline.PRESS_END - LiftTimeline.PRESS_START in 0.8f..1.2f)
        var last = -1f
        var t = LiftTimeline.PRESS_START
        while (t < LiftTimeline.PRESS_END) {
            val ring = lift(t).ring
            assertTrue("the ring only grows: t=$t", ring >= last)
            last = ring
            t += 0.05f
        }
        assertEquals("no lift before the press is done", 0f, lift(LiftTimeline.PRESS_END - 0.01f).lift, 0f)
        assertEquals("the ring is gone once it lifts", 0f, lift(LiftTimeline.PRESS_END).ring, 0f)
    }

    @Test
    fun theBackgroundDimsToSixtyPercentAndTheSubjectLifts() {
        val up = lift(LiftTimeline.LIFT_AT + LiftTimeline.MOVE + 0.01f)
        assertEquals(LiftTimeline.DIM, up.dim, 0.001f)
        assertEquals(0.6f, up.dim, 0.001f)
        assertEquals(1f, up.lift, 0.001f)
        assertTrue(up.lifted)
        assertTrue("half way: half the dim", lift(LiftTimeline.LIFT_AT + LiftTimeline.MOVE / 2).dim in 0.25f..0.35f)
    }

    @Test
    fun theSheenCrossesTheSubjectTwiceEachTakingOnePointThreeSeconds() {
        assertNull(lift(LiftTimeline.SHEEN_FIRST - 0.01f).sheen)
        assertEquals(0f, lift(LiftTimeline.SHEEN_FIRST).sheen!!, 0.001f)
        assertEquals(0.5f, lift(LiftTimeline.SHEEN_FIRST + LiftTimeline.SHEEN / 2).sheen!!, 0.001f)
        // The second pass starts at the first one's end.
        assertEquals(0f, lift(LiftTimeline.SHEEN_SECOND).sheen!!, 0.001f)
        assertEquals(0.5f, lift(LiftTimeline.SHEEN_SECOND + LiftTimeline.SHEEN / 2).sheen!!, 0.001f)
        assertNull(lift(LiftTimeline.SHEEN_SECOND + LiftTimeline.SHEEN).sheen)
        var passes = 0
        var was: Float? = null
        var t = 0f
        while (t < LiftTimeline.LOOP) {
            val s = lift(t).sheen
            if (s != null && (was == null || s < was!!)) passes++
            was = s
            t += 0.02f
        }
        assertEquals(2, passes)
        assertEquals(1.3f, LiftTimeline.SHEEN, 0f)
    }

    @Test
    fun theActionsFadeInAfterTheLiftAndAllLetGoTogether() {
        assertEquals(0f, lift(LiftTimeline.ACTIONS_AT - 0.01f).actions, 0f)
        assertEquals(1f, lift(LiftTimeline.ACTIONS_AT + LiftTimeline.MOVE).actions, 0.001f)
        assertTrue("they come after the lift has started", LiftTimeline.ACTIONS_AT > LiftTimeline.LIFT_AT)
        val mid = lift(LiftTimeline.RELEASE_AT + LiftTimeline.MOVE / 2)
        assertTrue(mid.actions in 0.3f..0.7f && mid.dim in 0.15f..0.45f && mid.lift in 0.3f..0.7f)
        val gone = lift(LiftTimeline.RELEASE_AT + LiftTimeline.MOVE + 0.01f)
        assertEquals(0f, gone.actions, 0.001f)
        assertEquals(0f, gone.dim, 0.001f)
    }

    @Test
    fun nothingMovesLongerThanFourHundredMillisecondsExceptThePressAndTheSheen() {
        // design onboarding-v2: "Nothing here is longer than 400 ms per move" (the long press and the linear sheen are the loop's pace).
        assertTrue(LiftTimeline.MOVE <= 0.4f)
        assertTrue(ZoomTimeline.ZOOM_MOVE <= 0.4f)
        assertTrue(ZoomTimeline.TAP <= 0.4f)
        assertTrue(ZoomTimeline.DRAG <= 0.8f)
        assertTrue("the loop fits in 7 s", LiftTimeline.LOOP <= 7f && LiftTimeline.RELEASE_AT + LiftTimeline.MOVE < LiftTimeline.LOOP)
    }

    @Test
    fun everyValueStaysInRangeAndReducedMotionShowsTheEndState() {
        var t = 0f
        while (t < LiftTimeline.LOOP * 2) {
            val f = lift(t)
            for (v in listOf(f.ring, f.dim, f.lift, f.actions)) assertTrue("t=$t", v in 0f..1f)
            f.sheen?.let { assertTrue(it in 0f..1f) }
            t += 0.01f
        }
        val end = LiftTimeline.END
        assertEquals(0.6f, end.dim, 0f)
        assertEquals(1f, end.lift, 0f)
        assertEquals(1f, end.actions, 0f)
        assertEquals(0f, end.ring, 0f)
        assertNull("no sheen, no loop", end.sheen)
    }

    // The zoom demo

    @Test
    fun theZoomDemoDoubleTapsInAndOutThenSwipesTheFirstPhotoAway() {
        val z = ZoomTimeline
        assertEquals(1f, ZoomTimeline.at(0f).zoom, 0f)
        assertEquals(z.ZOOMED, ZoomTimeline.at(1.5f).zoom, 0.001f)
        assertEquals(1f, ZoomTimeline.at(3.2f).zoom, 0.001f)
        assertTrue("a tap ring shows for each double-tap", ZoomTimeline.at(z.TAP_IN + 0.15f).tap > 0f && ZoomTimeline.at(z.TAP_OUT + 0.15f).tap > 0f)
        assertEquals(0f, ZoomTimeline.at(1.5f).tap, 0f)
        assertEquals(1f, ZoomTimeline.at(z.DRAG_AT + z.DRAG + 0.1f).drag, 0.001f)
        assertEquals(0f, ZoomTimeline.at(0f).drag, 0f)
        assertEquals("it comes back for the next loop", 0f, ZoomTimeline.at(z.RESET_AT + z.RESET + 0.01f).drag, 0.001f)
    }

    @Test
    fun theSwipeLeavesTheLoopWhenTheSettingIsOff() {
        for (t in listOf(4f, 4.5f, 5f)) {
            assertEquals(0f, ZoomTimeline.at(t, includeSwipe = false).drag, 0f)
            assertTrue(ZoomTimeline.at(t, includeSwipe = true).drag > 0f)
        }
        assertEquals(ZoomTimeline.Frame(1f, 0f, 0f), ZoomTimeline.STILL)
    }

    @Test
    fun theSearchTabKeyIsTheRoute() {
        assertEquals(Route.SEARCH, SEARCH_TAB_KEY)
        assertEquals(TourTarget.SEARCH_TAB, tourTargetForTab(Route.SEARCH))
        assertNull(tourTargetForTab(Route.PHOTOS))
        assertNull(tourTargetForTab(Route.ALBUMS))
    }

    @Test
    fun aFrozenClockRestsOnTheEndFrameOfEachDemo() {
        assertEquals(LiftTimeline.END, LiftTimeline.at(LiftTimeline.REST_AT))
        assertEquals(ZoomTimeline.STILL, ZoomTimeline.at(0f))
    }
}

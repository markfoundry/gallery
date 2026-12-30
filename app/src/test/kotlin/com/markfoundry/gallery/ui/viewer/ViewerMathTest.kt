package com.markfoundry.gallery.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerMathTest {
    private val h = 2000f
    private val dismissPx = 300f
    private val flingPx = 2500f

    @Test
    fun detailsComesBackAtTheHeightItHadAndNotAtAllWhenItWasClosed() {
        // A page opened over the viewer saves the detent as its ordinal; Back restores it (a person's page, U07).
        assertEquals(SheetMath.Detent.HALF, SheetMath.comeBackTo(SheetMath.Detent.HALF.ordinal))
        assertEquals(SheetMath.Detent.FULL, SheetMath.comeBackTo(SheetMath.Detent.FULL.ordinal))
        assertNull(SheetMath.comeBackTo(SheetMath.Detent.CLOSED.ordinal))
        assertNull(SheetMath.comeBackTo(-1))
        assertNull(SheetMath.comeBackTo(99))
    }

    @Test
    fun onlyDragsSteeperThanSixtyDegreesDismiss() {
        assertTrue(DismissMath.isSteep(0f, 20f))
        assertTrue(DismissMath.isSteep(10f, 20f)) // about 63 degrees
        assertFalse(DismissMath.isSteep(15f, 20f)) // about 53 degrees: a page swipe
        assertFalse(DismissMath.isSteep(20f, 0f))
        assertTrue(DismissMath.isSteep(-5f, -30f))
    }

    @Test
    fun scaleFallsToSixtyPercentAtHalfTheScreenAndNoFurther() {
        assertEquals(1f, DismissMath.scale(0f, h), 1e-4f)
        assertEquals(0.8f, DismissMath.scale(h * 0.25f, h), 1e-4f)
        assertEquals(0.6f, DismissMath.scale(h * 0.5f, h), 1e-4f)
        assertEquals(0.6f, DismissMath.scale(h * 2f, h), 1e-4f)
        // Up drags are the info sheet's: no shrink.
        assertEquals(1f, DismissMath.scale(-400f, h), 1e-4f)
    }

    @Test
    fun backgroundIsGoneAfterThirtyFivePercentOfTheHeight() {
        assertEquals(1f, DismissMath.backgroundAlpha(0f, h), 1e-4f)
        assertEquals(0.5f, DismissMath.backgroundAlpha(h * 0.175f, h), 1e-4f)
        assertEquals(0f, DismissMath.backgroundAlpha(h * 0.35f, h), 1e-4f)
        assertEquals(0f, DismissMath.backgroundAlpha(h, h), 1e-4f)
    }

    @Test
    fun chromeIsGoneAfterFortyEightDp() {
        val fade = 48f * 3 // 48 dp at density 3
        assertEquals(1f, DismissMath.chromeAlpha(0f, fade), 1e-4f)
        assertEquals(0.5f, DismissMath.chromeAlpha(72f, fade), 1e-4f)
        assertEquals(0f, DismissMath.chromeAlpha(200f, fade), 1e-4f)
    }

    @Test
    fun cornerGrowsWithTheDragAndStopsAtTheTileCorner() {
        assertEquals(0f, DismissMath.cornerFraction(0f, h), 1e-4f)
        assertEquals(0.5f, DismissMath.cornerFraction(h * 0.25f, h), 1e-4f)
        assertEquals(1f, DismissMath.cornerFraction(h, h), 1e-4f)
    }

    @Test
    fun releaseClosesPastTheDistanceOrOnAFastDownwardFling() {
        assertTrue(DismissMath.shouldDismiss(dismissPx + 1f, 0f, dismissPx, flingPx))
        assertFalse(DismissMath.shouldDismiss(dismissPx - 1f, 0f, dismissPx, flingPx))
        assertTrue(DismissMath.shouldDismiss(40f, flingPx + 1f, dismissPx, flingPx))
        // Far, then flicked back up: a change of mind.
        assertFalse(DismissMath.shouldDismiss(dismissPx * 2, -flingPx - 1f, dismissPx, flingPx))
        // Never on an upward drag.
        assertFalse(DismissMath.shouldDismiss(-500f, flingPx * 2, dismissPx, flingPx))
        assertTrue(DismissMath.pastThreshold(dismissPx + 0.5f, dismissPx))
        assertFalse(DismissMath.pastThreshold(dismissPx, dismissPx))
    }

    @Test
    fun predictiveBackUsesTheDismissPose() {
        assertEquals(0f, DismissMath.backPreviewDy(0f, h), 1e-4f)
        assertEquals(h * 0.3f, DismissMath.backPreviewDy(1f, h), 1e-3f)
        assertEquals(h * 0.3f, DismissMath.backPreviewDy(5f, h), 1e-3f)
        assertTrue(DismissMath.scale(DismissMath.backPreviewDy(1f, h), h) < 1f)
    }

    @Test
    fun zoomGoesFromFitToEightTimesAndDoubleTapFollowsTheSetting() {
        assertEquals(8f, ZoomLimits.maxScale(250), 1e-4f)
        assertEquals(8f, ZoomLimits.maxScale(500), 1e-4f)
        assertEquals(2.5f, ZoomLimits.doubleTapScale(250), 1e-4f)
        assertEquals(1.5f, ZoomLimits.doubleTapScale(150), 1e-4f)
        assertEquals(5f, ZoomLimits.doubleTapScale(500), 1e-4f)
        val range = ZoomLimits.pinchRange(8f)
        assertTrue(range.start < 1f) // rubber band below fit
        assertTrue(range.endInclusive > 8f) // and past the ceiling
        assertFalse(ZoomLimits.isZoomed(1f))
        assertTrue(ZoomLimits.isZoomed(1.2f))
    }

    @Test
    fun sheetHasAHalfDetentAtFiftySixPercentUnlessTheContentIsShorter() {
        val tall = SheetMath.anchors(height = 1000f, contentHeight = 1200f, maxHeight = 900f)
        assertEquals(560f, tall.half, 1e-3f)
        assertEquals(900f, tall.full, 1e-3f)
        val short = SheetMath.anchors(height = 1000f, contentHeight = 400f, maxHeight = 900f)
        assertEquals(400f, short.half, 1e-3f)
        assertEquals(400f, short.full, 1e-3f)
    }

    @Test
    fun sheetSettlesToTheNearestDetentOrOneStepInTheFlickDirection() {
        val a = SheetMath.Anchors(half = 560f, full = 900f)
        assertEquals(SheetMath.Detent.HALF, SheetMath.settle(500f, 0f, a))
        assertEquals(SheetMath.Detent.CLOSED, SheetMath.settle(150f, 0f, a))
        assertEquals(SheetMath.Detent.FULL, SheetMath.settle(800f, 0f, a))
        // A flick up from half goes to full; a flick down from full goes to half, not straight to closed.
        assertEquals(SheetMath.Detent.FULL, SheetMath.settle(580f, 3000f, a))
        assertEquals(SheetMath.Detent.HALF, SheetMath.settle(880f, -3000f, a))
        assertEquals(SheetMath.Detent.CLOSED, SheetMath.settle(540f, -3000f, a))
        assertEquals(SheetMath.Detent.HALF, SheetMath.settle(100f, 3000f, a))
    }

    @Test
    fun aShortSheetHasOnlyOneOpenDetent() {
        val a = SheetMath.Anchors(half = 400f, full = 400f)
        assertEquals(SheetMath.Detent.HALF, SheetMath.settle(390f, 3000f, a))
        assertEquals(SheetMath.Detent.HALF, SheetMath.settle(400f, 3000f, a))
        assertEquals(SheetMath.Detent.CLOSED, SheetMath.settle(390f, -3000f, a))
    }

    @Test
    fun thePhotoStaysWholeAboveTheSheet() {
        val height = 2000f
        val top = 200f
        // Closed: untouched.
        assertEquals(1f, SheetMath.photoScale(0f, height, 2000f, 1120f, top), 0f)
        assertEquals(0f, SheetMath.photoShift(0f, height, 1120f, top), 0f)
        // A full-height portrait photo at half: shrunk to the space between the top bar and the sheet, and lifted.
        val available = height - 1120f - top
        assertEquals(available / 2000f, SheetMath.photoScale(1120f, height, 2000f, 1120f, top), 1e-4f)
        val centre = height / 2f + SheetMath.photoShift(1120f, height, 1120f, top)
        assertEquals(top + available / 2f, centre, 1e-3f)
        // A wide photo that already fits above the sheet is only moved, not shrunk.
        assertEquals(1f, SheetMath.photoScale(1120f, height, 500f, 1120f, top), 1e-4f)
        // The transform changes smoothly from closed.
        assertTrue(SheetMath.photoScale(1f, height, 2000f, 1120f, top) > 0.99f)
        assertTrue(kotlin.math.abs(SheetMath.photoShift(1f, height, 1120f, top)) < 1f)
    }

    @Test
    fun theTitleRollsTheWayThePagerMoved() {
        assertEquals(1, ViewerMotion.rollDirection(3, 4))
        assertEquals(-1, ViewerMotion.rollDirection(4, 3))
        // A jump of several pages still rolls one line, and no move means a plain fade.
        assertEquals(1, ViewerMotion.rollDirection(0, 9))
        assertEquals(0, ViewerMotion.rollDirection(5, 5))
    }
}

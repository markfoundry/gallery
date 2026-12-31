package com.markfoundry.gallery.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomMathTest {
    @Test
    fun fitKeepsAspectRatio() {
        assertEquals(1000f to 750f, ZoomMath.fit(4000f, 3000f, 1000f, 2000f))
        assertEquals(500f to 2000f, ZoomMath.fit(1000f, 4000f, 1000f, 2000f))
        assertEquals(1000f to 2000f, ZoomMath.fit(0f, 0f, 1000f, 2000f))
    }

    @Test
    fun panIsBoundedByTheZoomedPicture() {
        // 1000 wide picture at 2x in a 1000 wide container: 500 px of slack on each side.
        assertEquals(500f, ZoomMath.maxOffset(1000f, 2f, 1000f))
        assertEquals(500f, ZoomMath.clamp(900f, 1000f, 2f, 1000f))
        assertEquals(-500f, ZoomMath.clamp(-900f, 1000f, 2f, 1000f))
        // Smaller than the container: stays centred.
        assertEquals(0f, ZoomMath.clamp(300f, 750f, 1f, 2000f))
    }

    @Test
    fun zoomKeepsTheFocalPointStill() {
        // Point 200 px right of centre, no pan, zoom 1x to 2x: the picture must move left by 200 px.
        assertEquals(-200f, ZoomMath.zoomAround(200f, 0f, 1f, 2f))
        // Zooming back to 1x about the same point returns to the start.
        assertEquals(0f, ZoomMath.zoomAround(200f, -200f, 2f, 1f), 1e-4f)
    }

    @Test
    fun doubleTapTogglesBetweenFitAndZoom() {
        assertEquals(2.5f, ZoomMath.doubleTapTarget(1f, 2.5f))
        assertEquals(1f, ZoomMath.doubleTapTarget(2.5f, 2.5f))
        assertEquals(1f, ZoomMath.doubleTapTarget(1.6f, 2.5f))
    }

    @Test
    fun visibleFractionOfAZoomedPicture() {
        // 1000x500 picture in a 1000x1000 container, 2x, centred: the middle half is visible.
        val v = ZoomMath.visibleFraction(1000f, 500f, 2f, 0f, 0f, 1000f, 1000f)
        assertEquals(FRect(0.25f, 0f, 0.75f, 1f), v)
        // Panned fully right (offset +500): the left half.
        val left = ZoomMath.visibleFraction(1000f, 500f, 2f, 500f, 0f, 1000f, 1000f)
        assertEquals(FRect(0f, 0f, 0.5f, 1f), left)
    }

    @Test
    fun edgeHandOffToThePager() {
        // At the left edge (offset = +max) dragging right goes to the pager; dragging left pans.
        assertTrue(ZoomMath.atHorizontalEdge(500f, 10f, 1000f, 2f, 1000f))
        assertFalse(ZoomMath.atHorizontalEdge(500f, -10f, 1000f, 2f, 1000f))
        assertFalse(ZoomMath.atHorizontalEdge(0f, 10f, 1000f, 2f, 1000f))
        assertTrue(ZoomMath.atHorizontalEdge(-500f, -10f, 1000f, 2f, 1000f))
    }
}

class DetailPlanTest {
    private val all = FRect(0f, 0f, 1f, 1f)

    @Test
    fun sampleSizeIsAPowerOfTwoNeverSofterThanTheScreen() {
        assertEquals(1, DetailPlan.sampleSize(0.5f))
        assertEquals(1, DetailPlan.sampleSize(1.9f))
        assertEquals(2, DetailPlan.sampleSize(2f))
        assertEquals(4, DetailPlan.sampleSize(7.5f))
        assertEquals(8, DetailPlan.sampleSize(8f))
    }

    @Test
    fun fiftyMegapixelPhotoDecodesAboutAScreenOfPixels() {
        // 8160x6120 photo, the left half visible across 1080 screen pixels: 4080 / 1080 = 3.8 -> sample 2.
        val p = DetailPlan.plan(FRect(0f, 0f, 0.5f, 0.5f), 8160, 6120, 0, 1080f)!!
        assertEquals(DetailPlan.Plan(0, 0, 4080, 3060, 2), p)
        val decodedW = (p.right - p.left) / p.sampleSize
        assertTrue(decodedW in 1080 until 2160)
    }

    @Test
    fun unrotatedRegionIsTheSame() {
        val p = DetailPlan.plan(FRect(0.25f, 0.5f, 0.75f, 1f), 400, 200, 0, 1000f)!!
        assertEquals(DetailPlan.Plan(100, 100, 300, 200, 1), p)
        assertEquals(FRect(0.25f, 0.5f, 0.75f, 1f), DetailPlan.displayFraction(p, 400, 200, 0))
    }

    @Test
    fun rotatedRegionsMapToTheFileAndBack() {
        // File 400x200 shown rotated 90 degrees clockwise (200x400 on screen): the displayed top-left
        // quarter is the file's bottom-left quarter.
        val topLeft = FRect(0f, 0f, 0.5f, 0.5f)
        val p90 = DetailPlan.plan(topLeft, 400, 200, 90, 1000f)!!
        assertEquals(DetailPlan.Plan(0, 100, 200, 200, 1), p90)
        assertEquals(topLeft, DetailPlan.displayFraction(p90, 400, 200, 90))

        val p180 = DetailPlan.plan(topLeft, 400, 200, 180, 1000f)!!
        assertEquals(DetailPlan.Plan(200, 100, 400, 200, 1), p180)
        assertEquals(topLeft, DetailPlan.displayFraction(p180, 400, 200, 180))

        val p270 = DetailPlan.plan(topLeft, 400, 200, 270, 1000f)!!
        assertEquals(DetailPlan.Plan(200, 0, 400, 100, 1), p270)
        assertEquals(topLeft, DetailPlan.displayFraction(p270, 400, 200, 270))
    }

    @Test
    fun wholePictureRoundTripsForEveryRotation() {
        for (r in listOf(0, 90, 180, 270)) {
            val p = DetailPlan.plan(all, 300, 100, r, 50f)!!
            assertEquals(DetailPlan.Plan(0, 0, 300, 100, if (r % 180 == 0) 4 else 2), p)
            assertEquals(all, DetailPlan.displayFraction(p, 300, 100, r))
        }
    }

    @Test
    fun nothingToPlanForEmptyInput() {
        assertNull(DetailPlan.plan(FRect(0.5f, 0.5f, 0.5f, 0.9f), 400, 200, 0, 1000f))
        assertNull(DetailPlan.plan(all, 0, 200, 0, 1000f))
    }
}

class ViewerPagingTest {
    private val abcd = listOf(1L, 2L, 3L, 4L)

    @Test
    fun aRestoredViewerStartsOnThePhotoNotOnTheSavedPageNumber() {
        // Opened from an album on photo 3 (page 2 of three); after the kill the list is the whole grid, where 3 is page 4.
        val grid = listOf(8L, 9L, 1L, 2L, 3L)
        assertEquals(4, ViewerPaging.startPage(grid, shownId = 3L, startId = 3L))
        // The photo swiped to is the one that comes back, not the one the viewer was opened on.
        assertEquals(3, ViewerPaging.startPage(grid, shownId = 2L, startId = 3L))
        // What was on screen is gone: the one the session opens on; neither: the first.
        assertEquals(4, ViewerPaging.startPage(grid, shownId = 7L, startId = 3L))
        assertEquals(4, ViewerPaging.startPage(grid, shownId = null, startId = 3L))
        assertEquals(0, ViewerPaging.startPage(grid, shownId = 7L, startId = null))
        assertEquals(0, ViewerPaging.startPage(emptyList(), shownId = 1L, startId = 1L))
    }

    @Test
    fun staysOnTheSamePhotoWhenOthersChange() {
        // Photo 3 is shown; photo 1 was deleted elsewhere: 3 is now at index 1.
        assertEquals(1, ViewerPaging.reconcile(abcd, 2, listOf(2L, 3L, 4L)))
        // A new photo arrived at the front.
        assertEquals(3, ViewerPaging.reconcile(abcd, 2, listOf(9L, 1L, 2L, 3L, 4L)))
    }

    @Test
    fun movesToTheNextPhotoWhenTheShownOneGoes() {
        assertEquals(1, ViewerPaging.reconcile(abcd, 1, listOf(1L, 3L, 4L)))
        // The last one went: the one before it.
        assertEquals(2, ViewerPaging.reconcile(abcd, 3, listOf(1L, 2L, 3L)))
        // Several around it went too.
        assertEquals(0, ViewerPaging.reconcile(abcd, 1, listOf(4L)))
        assertEquals(0, ViewerPaging.reconcile(abcd, 3, listOf(1L)))
    }

    @Test
    fun emptyListAndBadIndex() {
        assertEquals(-1, ViewerPaging.reconcile(abcd, 1, emptyList()))
        assertEquals(1, ViewerPaging.reconcile(emptyList(), 5, listOf(7L, 8L)))
    }

    @Test
    fun reinsertPutsAnUndoneDeleteBack() {
        assertEquals(listOf(1L, 2L, 3L), ViewerPaging.reinsert(listOf(1L, 3L), 2L, 1) { a, b -> a == b })
        assertEquals(listOf(1L, 3L, 2L), ViewerPaging.reinsert(listOf(1L, 3L), 2L, 9) { a, b -> a == b })
        assertEquals(listOf(1L, 2L), ViewerPaging.reinsert(listOf(1L, 2L), 2L, 0) { a, b -> a == b })
    }
}

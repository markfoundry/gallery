package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.ui.components.GridMath
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewStripTest {
    // A 147 px item (56 dp at 2.625) with a 10 px gap on a 1080 px strip.
    private val item = 147
    private val pitch = StripMath.pitch(item, 10)
    private val width = 1080

    @Test
    fun theSidesLetTheFirstAndLastItemSitInTheMiddle() {
        assertEquals(157, pitch)
        assertEquals(466, StripMath.sidePadding(width, item))
        assertEquals(0, StripMath.sidePadding(100, item))
    }

    @Test
    fun theCentredItemFollowsTheScroll() {
        assertEquals(0, StripMath.centred(0, 0, pitch, count = 340))
        assertEquals(12, StripMath.centred(12, 0, pitch, 340))
        // Past half a pitch the next one is under the ring.
        assertEquals(12, StripMath.centred(12, 78, pitch, 340))
        assertEquals(13, StripMath.centred(12, 79, pitch, 340))
        // Never outside the list, whatever the list state says while the list changes.
        assertEquals(339, StripMath.centred(400, 0, pitch, 340))
        assertEquals(0, StripMath.centred(-3, 0, pitch, 340))
        assertEquals(0, StripMath.centred(5, 0, pitch, 0))
    }

    @Test
    fun thePagerPositionMapsToAScrollAndBack() {
        // Settled on page 12, then a third of the way to 13, then a third of the way back to 11.
        assertEquals(StripMath.Scroll(12, 0), StripMath.scrollFor(12f, pitch, 340))
        assertEquals(StripMath.Scroll(12, 52), StripMath.scrollFor(12f + 1f / 3, pitch, 340))
        assertEquals(StripMath.Scroll(11, 105), StripMath.scrollFor(12f - 1f / 3, pitch, 340))
        // Halfway the pager's current page flips (12 + 0.5 = 13 - 0.5): the strip does not jump.
        assertEquals(StripMath.scrollFor(12f + 0.5f, pitch, 340), StripMath.scrollFor(13f - 0.5f, pitch, 340))
        // Overscroll at the ends stays in the list.
        assertEquals(StripMath.Scroll(0, 0), StripMath.scrollFor(-0.2f, pitch, 340))
        assertEquals(StripMath.Scroll(339, 0), StripMath.scrollFor(339.3f, pitch, 340))
        for (page in listOf(0, 1, 12, 339)) {
            val s = StripMath.scrollFor(page.toFloat(), pitch, 340)
            assertEquals(page, StripMath.centred(s.index, s.offset, pitch, 340))
        }
    }

    @Test
    fun aSwipeMovesTheStripByLessThanAnItemAndAJumpAsksForANewScroll() {
        // One frame of a swipe: from 12 + 52 px to 12 + 70 px, then across into item 13.
        assertEquals(18, StripMath.followStep(StripMath.Scroll(12, 70), 12, 52, pitch))
        assertEquals(30, StripMath.followStep(StripMath.Scroll(13, 10), 12, 137, pitch))
        assertEquals(-30, StripMath.followStep(StripMath.Scroll(12, 137), 13, 10, pitch))
        assertEquals(0, StripMath.followStep(StripMath.Scroll(12, 0), 12, 0, pitch))
        // A pitch or more (a tap far away, a list just shown): no step, the list is told where to be.
        assertNull(StripMath.followStep(StripMath.Scroll(13, 0), 12, 0, pitch))
        assertNull(StripMath.followStep(StripMath.Scroll(300, 0), 12, 0, pitch))
    }

    @Test
    fun aTapPicksTheItemUnderTheFinger() {
        // Scrolled to item 12: the middle is 12, one pitch right is 13, two left is 10.
        assertEquals(12, StripMath.tapped(540f, width, item, 12, 0, pitch, 340))
        assertEquals(13, StripMath.tapped(540f + pitch, width, item, 12, 0, pitch, 340))
        assertEquals(10, StripMath.tapped(540f - 2 * pitch, width, item, 12, 0, pitch, 340))
        // In the gap between two items the nearer one wins; mid-scroll the offset counts.
        assertEquals(13, StripMath.tapped(540f + pitch * 0.6f, width, item, 12, 0, pitch, 340))
        assertEquals(13, StripMath.tapped(540f, width, item, 12, 100, pitch, 340))
        // The empty space before the first item or after the last is not a photo.
        assertNull(StripMath.tapped(10f, width, item, 0, 0, pitch, 340))
        assertNull(StripMath.tapped(1070f, width, item, 339, 0, pitch, 340))
    }

    @Test
    fun nearJumpsAnimateAndFarOnesSnap() {
        assertTrue(StripMath.animatesJump(12, 13, reduced = false))
        assertTrue(StripMath.animatesJump(12, 9, reduced = false))
        assertFalse(StripMath.animatesJump(12, 16, reduced = false))
        assertFalse(StripMath.animatesJump(12, 300, reduced = false))
        // Reduced motion: every jump snaps; the same page is no jump at all.
        assertFalse(StripMath.animatesJump(12, 13, reduced = true))
        assertFalse(StripMath.animatesJump(12, 12, reduced = false))
    }

    @Test
    fun itemsAskForTheGridsThumbnailSoTheyAreCacheHits() {
        // Classic on a 1080 px phone: 4 columns, 8 px gaps, 11 px edges: 258 px tiles, the 320 bucket.
        assertEquals(320, StripMath.gridBucket(1080, columns = 4, gapPx = 8, edgePx = 11, aspect = 1f))
        assertEquals(GridMath.thumbBucket(258), StripMath.gridBucket(1080, 4, 8, 11, 1f))
        // Tall tiles are taller than wide: the height decides, as in the grid.
        assertEquals(GridMath.thumbBucket(344), StripMath.gridBucket(1080, 4, 8, 11, 0.75f))
        assertEquals(512, StripMath.gridBucket(1080, 2, 8, 11, 1f))
        assertEquals(192, StripMath.gridBucket(1080, 7, 8, 11, 1f))
        // A strip's own 147 px would be the 192 bucket and miss the grid's 320 entries.
        assertEquals(192, GridMath.thumbBucket(item))
    }

    @Test
    fun onlyAFlingFastEnoughToBlurPausesTheStripsLoads() {
        assertFalse(StripMath.flinging(0))
        assertFalse(StripMath.flinging(2))
        assertTrue(StripMath.flinging(StripMath.FAST_ITEMS_PER_FRAME))
        assertTrue(StripMath.flinging(-StripMath.FAST_ITEMS_PER_FRAME))
    }

    @Test
    fun talkBackHearsOnePlaceInTheList() {
        assertEquals("Photo 12 of 340", StripText.position(11, 340, isVideo = false, Locale.US))
        assertEquals("Video 1 of 1", StripText.position(0, 1, isVideo = true, Locale.US))
        assertEquals("Photo 1,204 of 60,000", StripText.position(1203, 60_000, isVideo = false, Locale.US))
    }

    @Test
    fun aDragPreviewsAndLandsAfterARestOrOnRelease() {
        val s = StripScrub(restMs = 150)
        assertFalse(s.driving)
        assertNull(s.preview(page = 12))
        s.begin(page = 12, nowMs = 0)
        assertTrue(s.driving)
        // On the starting page nothing is previewed or loaded.
        assertNull(s.preview(12))
        assertNull(s.rested(12, nowMs = 500))
        // Moving: the big area previews the centred item, the pager holds (no full-size loads while the finger moves).
        s.move(13, nowMs = 520)
        s.move(15, nowMs = 540)
        assertEquals(15, s.preview(12))
        assertNull(s.rested(12, nowMs = 600))
        // A rest of 150 ms on one item lands the pager there; the drag goes on from it.
        assertEquals(15, s.rested(12, nowMs = 690))
        assertNull(s.preview(15))
        assertNull(s.rested(15, nowMs = 900))
        // The same index again is no move: the rest clock keeps running.
        s.move(20, nowMs = 1_000)
        s.move(20, nowMs = 1_100)
        assertEquals(20, s.rested(15, nowMs = 1_150))
        // Let go elsewhere: it lands where the strip stopped, at once.
        s.move(30, nowMs = 1_200)
        assertEquals(30, s.end(page = 20))
        assertFalse(s.driving)
        assertNull(s.preview(20))
        assertNull(s.rested(20, nowMs = 5_000))
    }

    @Test
    fun aReleaseOnThePagerPageLandsNowhere() {
        val s = StripScrub(restMs = 150)
        s.begin(page = 4, nowMs = 0)
        s.move(5, nowMs = 10)
        s.move(4, nowMs = 20)
        assertNull(s.end(page = 4))
        // A drive that never moved lands nowhere either.
        s.begin(page = 4, nowMs = 100)
        assertNull(s.end(page = 4))
    }
}

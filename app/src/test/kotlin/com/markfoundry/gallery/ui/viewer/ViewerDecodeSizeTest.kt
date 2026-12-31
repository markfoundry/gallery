package com.markfoundry.gallery.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The full-size request of the viewer (and the editor's first frames) is made through [ViewerDecodeSize.request]. A request that went
 * out before the page was measured was 1 x 1, Coil turned that into a 0 px side on a photo wider than 2:1, and good PNGs were called damaged.
 */
class ViewerDecodeSizeTest {
    @Test
    fun noRequestIsBuiltUntilThePageIsMeasured() {
        var built = 0
        for ((w, h) in listOf(0 to 0, 1 to 1, 1080 to 0, 0 to 2400, 15 to 2400, 1080 to 15)) {
            assertNull("$w x $h", ViewerDecodeSize.request(w, h) { _, _ -> built++ })
        }
        assertEquals("the builder is never called for a page with no size", 0, built)
    }

    @Test
    fun aMeasuredPageIsBuiltAtItsOwnSize() {
        var built = 0
        val request = ViewerDecodeSize.request(1080, 2400) { w, h ->
            built++
            w to h
        }
        assertEquals(1080 to 2400, request)
        assertEquals(1, built)
        assertEquals(ViewerDecodeSize.MIN_SIDE_PX to ViewerDecodeSize.MIN_SIDE_PX, ViewerDecodeSize.request(16, 16) { w, h -> w to h })
    }

    /** Three screen-sized photos used to stay in a stopped app: only the one on screen does. */
    @Test
    fun onlyThePageOnScreenKeepsItsPhotoWhenTheAppIsLeft() {
        assertTrue(ViewerDecodeSize.keepsFull(isCurrent = true, appInFront = false))
        assertFalse(ViewerDecodeSize.keepsFull(isCurrent = false, appInFront = false))
        // In front, the neighbours are decoded ahead for the swipe, as before.
        assertTrue(ViewerDecodeSize.keepsFull(isCurrent = false, appInFront = true))
        assertTrue(ViewerDecodeSize.keepsFull(isCurrent = true, appInFront = true))
    }
}

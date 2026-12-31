package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.vault.sampleSizeFor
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

    private fun pixels(width: Int, height: Int, sample: Int): Long = (width / sample).toLong() * (height / sample)

    /** A panorama was decoded whole (156 MB) and a 108 MP photo at half size (108 MB): over 100 MB the draw throws and the app ends. */
    @Test
    fun aVeryLargePhotoIsDecodedWithinTheCapAndNoSmallerThanTheCapAsksFor() {
        val s24 = 2340
        for ((w, h) in listOf(13000 to 3000, 3000 to 13000, 12000 to 9000, 9000 to 12000, 30000 to 2400, 20000 to 20000, 46000 to 46000)) {
            val sample = ViewerDecodeSize.sample(w, h, s24)
            assertTrue("$w x $h decodes to ${pixels(w, h, sample)} px", pixels(w, h, sample) <= ViewerDecodeSize.MAX_PIXELS)
            // The detail a zoom shows: the largest decode the two rules allow, so half this sample is over the cap or under the screen.
            val screenRule = sampleSizeFor(w, h, s24)
            assertTrue("$w x $h at $sample", sample == screenRule || (sample > screenRule && pixels(w, h, sample / 2) > ViewerDecodeSize.MAX_PIXELS))
        }
        assertEquals("the panorama: 6500 x 1500, six times the screen's width", 2, ViewerDecodeSize.sample(13000, 3000, s24))
        assertEquals("108 MP: 3000 x 2250", 4, ViewerDecodeSize.sample(12000, 9000, s24))
    }

    @Test
    fun aPhotoWithinTheCapIsDecodedAsBeforeWithItsShorterSideAtOrAboveTheScreen() {
        // 12 MP, 50 MP, a screenshot, a small picture: nothing is softer than it was.
        assertEquals(1, ViewerDecodeSize.sample(4000, 3000, 2340))
        assertEquals(2, ViewerDecodeSize.sample(8160, 6120, 2340))
        assertEquals(1, ViewerDecodeSize.sample(1080, 2340, 2340))
        assertEquals(4, ViewerDecodeSize.sample(4000, 3000, 512))
        assertEquals("a size the decoder could not read", 1, ViewerDecodeSize.sample(0, 0, 2340))
        assertEquals("exactly at the cap", 1, ViewerDecodeSize.sample(4000, 4000, 4000))
        assertEquals("one pixel row over it", 2, ViewerDecodeSize.sample(4000, 4001, 4000))
    }

    /** Text only (a Bitmap needs a phone): both decodes of the Cloud viewer take their size from the one rule, and a page off screen lets go. */
    @Test
    fun theCloudViewerDecodesThroughTheRuleAndAPageOffScreenLetsGoOfItsPhoto() {
        val viewer = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/cloudlib/CloudViewer.kt").readText()
        assertFalse("no decode sized by the screen alone", "sampleSizeFor" in viewer)
        assertEquals("the phone's file and the bucket's", 2, viewer.split("decoder.setTargetSampleSize(ViewerDecodeSize.sample(info.size.width, info.size.height, screenPx))").size - 1)
        assertEquals(2, viewer.split("ImageDecoder.decodeBitmap(").size - 1)
        assertFalse("setTargetSize" in viewer)
        // The pages hold a photo by the phone viewer's own rule; the Cloud viewer decodes none ahead, so only a page on screen holds one.
        assertTrue("val onScreen = page == pager.currentPage || page == pager.settledPage" in viewer)
        val page = viewer.substringAfter("private fun CloudPhotoPage(").substringBefore("\n}\n")
        assertTrue("val keeps = ViewerDecodeSize.keepsFull(onScreen, appInFront = false)" in page)
        assertTrue("LaunchedEffect(keeps) { if (!keeps) image = null }" in page)
    }
}

package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Cloud viewer's preview strip draws thumbnails only, and hides what the viewer hides. */
class CloudStripTest {
    private val shown = ViewerFacts(isVideo = true, sizeBytes = 9, width = 4, height = 3, takenMs = 1, isPrivate = false, hasThumb = true, lost = false, onPhone = true)

    private fun thumb(facts: ViewerFacts?, lost: Boolean = false) = stripThumb("ab", facts, lost, 192, 1, 2, 3)

    @Test
    fun anItemIsItsThumbnailAndNeverOverMobileData() {
        val t = thumb(shown)!!
        assertEquals("ab", t.id)
        assertEquals(192, t.sizePx)
        assertTrue(t.video && t.hasThumb && !t.isPrivate)
        assertEquals(true, t.phone)
        assertFalse(t.meteredOk)
    }

    @Test
    fun aPrivateItemIsTheBlurredOne() {
        assertTrue(thumb(shown.copy(isPrivate = true))!!.isPrivate)
    }

    @Test
    fun anItemNoListNamesIsBlurredAndALostOneAsksNothing() {
        assertTrue(thumb(null)!!.isPrivate)
        assertNull(thumb(shown.copy(lost = true)))
        assertNull("the opener knows it is gone", thumb(shown, lost = true))
        assertNull(thumb(null, lost = true))
    }

    @Test
    fun theStripAsksForNoOriginalAndTheViewerDrawsIt() {
        val strip = SourceScan.code(File("src/main/kotlin/com/markfoundry/gallery/ui/cloudlib/CloudStrip.kt"))
        assertEquals(emptyList<String>(), listOf("originals", "details(", "CloudPlayer", "meteredOk = true").filter { it in strip })
        val viewer = SourceScan.code(File("src/main/kotlin/com/markfoundry/gallery/ui/cloudlib/CloudViewer.kt"))
        assertTrue(viewer.contains("PreviewStripSlot(stripSlot, { chrome && currentId != null && !zoom.zoomed && drag == 0f }, stripItems, colors)"))
        assertTrue(viewer.contains("val strip = if (previewStrip) rememberPreviewStrip(pager) else null"))
        val route = SourceScan.code(File("src/main/kotlin/com/markfoundry/gallery/ui/cloudlib/CloudRoutes.kt"))
        assertTrue(route.contains("previewStrip = settings.previewStrip"))
    }
}

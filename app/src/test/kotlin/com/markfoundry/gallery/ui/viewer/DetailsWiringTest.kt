package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What no type can pin about the details sheet's taps: how the rows and the viewer are wired (reads the sources). */
class DetailsWiringTest {
    private val info = SourceScan.code(File(SourceScan.main, "ui/viewer/InfoSheet.kt"))
    private val clip = SourceScan.code(File(SourceScan.main, "ui/viewer/CopyClip.kt"))

    @Test
    fun everyCopyFromTheDetailsSheetGoesThroughTheSensitiveClip() {
        val copy = info.indexOf("fun copy(label: String, value: String)")
        assertTrue(copy >= 0)
        val body = info.substring(copy, SourceScan.close(info, info.indexOf('{', copy)))
        assertTrue(body.contains("detailsClip(label, value)"))
        // A plain clip anywhere in the sheet would put the place or the path in the copy preview.
        assertFalse(info.contains("newPlainText"))
        assertTrue(clip.contains("putBoolean(ShareClip.sensitiveKey(), true)"))
        assertEquals(1, SourceScan.calls(clip, "newPlainText").size)
    }
}

package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CopyClipTest {
    @Test
    fun onlyBeforeAndroid13DoesTheAppSayCopied() {
        assertTrue(copyNeedsOwnMessage(30))
        assertTrue(copyNeedsOwnMessage(32))
        assertFalse(copyNeedsOwnMessage(33))
        assertFalse(copyNeedsOwnMessage(36))
    }

    @Test
    fun theCopiedMessageIsAskedForThroughThatRuleAndNotQueuedBehindAnotherMessage() {
        val info = SourceScan.code(File(SourceScan.main, "ui/viewer/InfoSheet.kt"))
        val viewer = SourceScan.code(File(SourceScan.main, "ui/viewer/ViewerScreen.kt"))
        assertTrue(info.contains("if (copyNeedsOwnMessage(Build.VERSION.SDK_INT)) onMessage(\"Copied\")"))
        assertTrue(viewer.contains("onMessage = ::sayIfFree"))
        assertTrue(viewer.contains("if (snackbars.currentSnackbarData == null) say(message)"))
    }
}

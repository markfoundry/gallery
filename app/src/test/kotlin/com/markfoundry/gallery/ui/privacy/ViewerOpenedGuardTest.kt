package com.markfoundry.gallery.ui.privacy

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerOpenedGuardTest {
    /**
     * The photo "opened by tap" is the one the viewer started on. The session's own index moves (a trashed photo shifts the
     * next one into its place, Undo opens a new session on the restored photo), so the viewer pins the id once, when it
     * opens, and never derives it again: otherwise Trash then Undo would turn a covered page into an opened, sharp one.
     */
    @Test
    fun theViewerPinsTheOpenedPhotoOnceAndTheVeilReadsThePinnedId() {
        val text = SourceScan.code(SourceScan.files().first { it.first == "ui/viewer/ViewerScreen.kt" }.second)
        assertTrue("pin it", Regex("""val savedOpenedId\s*=\s*rememberSaveable\s*\{\s*startId\b""").containsMatchIn(text))
        // A viewer restored after the process was killed (core-29) has no opened photo, and `remember` without a key pins that for good.
        assertTrue("pin the restored rule once", Regex("""val openedId\s*=\s*remember\s*\{\s*ViewerRestore\.opened\(restored,\s*savedOpenedId""").containsMatchIn(text))
        val veil = SourceScan.calls(text, "rememberViewerVeil")
        assertTrue("exactly one veil, made from the pinned id: $veil", veil.size == 1 && veil.single().second.first() == "settings.blurInViewer" && veil.single().second[1].startsWith("openedId"))
    }
}

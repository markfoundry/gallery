package com.markfoundry.gallery.ui.drives

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A photo on a card or drive lives in a folder the user may have blurred (docs/PRIVATE-BLUR.md). The rule is by path, as in
 * the library: the same "DCIM/Camera/" is blurred on the phone and on a card. A request cannot be built here (Android's
 * `Uri` is a stub in unit tests), so these read the sources.
 */
class DriveBlurGuardTest {
    private fun text(path: String) = SourceScan.code(SourceScan.files().first { it.first == path }.second)

    @Test
    fun everyRequestForADrivePictureStatesWhetherItIsBlurred() {
        val offenders = SourceScan.files().flatMap { (rel, f) ->
            SourceScan.calls(SourceScan.code(f), "DriveThumb").filter { (_, a) -> a.none { it.startsWith("blurred") } }.map { "$rel:${it.first}" }
        }.filter { !it.startsWith("ui/drives/DriveThumb.kt") }
        assertTrue("Pass blurred = ... to DriveThumb(...):\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }

    @Test
    fun theBrowserAsksTheFoldersOnceInTheCompositionAndKeysItsRequestsByTheAnswer() {
        val browser = text("ui/drives/DriveBrowser.kt")
        assertTrue("the grid reads the private folders in the composition", browser.contains("PrivateBlur.current"))
        assertTrue("the answer is by the file's folder path", browser.contains("TreeIds.folderKeyOf("))
        val remembered = SourceScan.remembers(browser).filter { (_, _, body) -> body.contains("thumbRequest(") }
        assertTrue(remembered.isNotEmpty())
        for ((line, keys, _) in remembered) assertTrue("line $line: a request is keyed by the blur answer: $keys", keys.any { it == "blurred" })
    }

    @Test
    fun theFetcherNeverHandsBackTheSharpPictureOfABlurredRequest() {
        val thumb = text("ui/drives/DriveThumb.kt")
        // Whatever a blurred request decodes (the provider's picture, the file, a video frame) goes through the blur before it leaves fetch.
        assertTrue(thumb.contains("data.blurred"))
        assertTrue("the blur is the library's own", thumb.contains("import com.markfoundry.gallery.ui.thumbs.blurred"))
        val fetch = thumb.substringAfter("override suspend fun fetch()").substringBefore("/** The provider's own thumbnail")
        val blurAt = fetch.indexOf("blurred(")
        val resultAt = fetch.indexOf("ImageFetchResult(")
        assertTrue("blurred() is called before the result is built", blurAt in 0 until resultAt)
        assertTrue("a failed blur gives no image, never the sharp one", fetch.contains("return@withContext null"))
    }

    @Test
    fun theViewerCoversAPageOfABlurredFolderBeforeLoadingOrPlayingIt() {
        val entry = text("ui/drives/DrivesEntry.kt")
        assertTrue(entry.contains("rememberViewerVeil("))
        assertEquals("the viewer is handed the veil", 1, SourceScan.calls(entry, "ExternalViewer").size)
        assertTrue(SourceScan.calls(entry, "ExternalViewer").single().second.any { it.startsWith("veil") })
        val viewer = text("ui/open/OpenWithScreen.kt")
        assertTrue("a covered page shows the blurred page", viewer.contains("BlurredViewerPage("))
        assertTrue("a covered video is not bound to the player", viewer.contains("covered"))
    }
}

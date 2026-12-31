package com.markfoundry.gallery.ui.theme

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The window behind the screens. The resources give it the PHONE's light or dark colour, which showed behind an app set
 * to the other theme (or to pure black, or the Dot style) whenever the window was turned or resized. The theme sets it
 * to the background of the scheme it draws with, in every activity, since each one draws inside [GalleryTheme].
 */
class WindowBackgroundTest {
    private fun code(rel: String) = SourceScan.code(SourceScan.files().first { it.first == rel }.second)

    @Test
    fun theThemeSetsTheWindowToItsOwnBackground() {
        val theme = code("ui/theme/Theme.kt")
        val body = theme.substring(theme.indexOf("fun GalleryTheme("))
        // The scheme it is heading for, not a frame of the 300 ms cross-fade.
        assertTrue(body.contains("val behind = target.background.toArgb()"))
        assertTrue(body.contains("DisposableEffect(view, behind)"))
        assertTrue(body.contains("window?.setBackgroundDrawable(ColorDrawable(behind))"))
    }

    @Test
    fun everyActivityDrawsInsideTheTheme() {
        for (rel in listOf("MainActivity.kt", "ui/open/OpenWithActivity.kt", "ui/open/PickActivity.kt")) assertTrue(rel, code(rel).contains("GalleryTheme(settings)"))
    }
}

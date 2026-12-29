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
    private val chrome = SourceScan.code(File(SourceScan.main, "ui/viewer/ViewerChrome.kt"))
    private val viewer = SourceScan.code(File(SourceScan.main, "ui/viewer/ViewerScreen.kt"))

    private fun lineWith(code: String, needle: String): String = code.lines().single { needle in it }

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

    @Test
    fun theDateAndTitleTargetsAreNotClippedToACorner() {
        // A rounded clip on a tight text block cuts the first and last glyphs (the album subtitle had it, deb16984).
        val date = info.substringAfter("private fun Modifier.dateTap").lineSequence().drop(1).first()
        assertTrue(date.contains("clickable(role = Role.Button, onClickLabel = DateEditText.TITLE"))
        assertFalse(date.contains("clip("))
        val title = lineWith(chrome, "onClickLabel = \"Details\"")
        assertTrue(title.contains("clickable(role = Role.Button"))
        assertFalse(title.contains("clip("))
    }

    @Test
    fun aDetailsRowIsWiredThroughRowTapAndNothingElse() {
        val start = info.indexOf("private fun rowActions(")
        assertTrue(start >= 0)
        val body = info.substring(start, SourceScan.close(info, info.indexOf('{', start)))
        assertTrue(body.contains("rowTap(onClick, clickLabel, onCopy)") || body.contains("rowTap(onClick,"))
        val click = SourceScan.calls(body, "combinedClickable").single().second
        assertEquals(
            listOf(
                "role = Role.Button",
                "onClickLabel = tap.label",
                "onLongClickLabel = tap.longLabel",
                "onClick = tap.run",
                "onLongClick = tap.long",
                "hapticFeedbackEnabled = false",
            ),
            click,
        )
    }

    @Test
    fun aPageOpenedFromDetailsSavesTheHeightDetailsHadAndRestoresIt() {
        assertTrue(viewer.contains("detailsBack = sheet.detent.ordinal"))
        assertTrue(viewer.contains("SheetMath.comeBackTo(detailsBack)?.let { at ->"))
        assertTrue(viewer.contains("sheet.open(at)"))
    }
}

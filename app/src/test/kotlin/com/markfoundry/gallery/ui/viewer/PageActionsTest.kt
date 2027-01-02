package com.markfoundry.gallery.ui.viewer

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.ui.components.ToolbarAction
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** While the strip shows another picture than the pager's page, no button acts on that page. */
class PageActionsTest {
    private val removed = ArrayList<Int>()
    private val scrub = StripScrub()
    private var page = 4
    private fun steady() = PageActions.steady(scrub.preview(page), pagerMoving = false, stripMoving = false)
    private fun buttons() = PageActions.guard(listOf(ToolbarAction("Delete", Icons.Outlined.Delete, { removed += page })), ::steady)

    @Test
    fun aDraggedStripTurnsTheButtonsOffAndATapDoesNothing() {
        val before = buttons().single()
        scrub.begin(page, 0)
        scrub.move(9, 1)
        assertFalse(buttons().single().enabled)
        // The button drawn before the drag began, tapped during it: item 9 is on screen, page 4 must stay.
        before.onClick()
        assertTrue(removed.isEmpty())
        // The pager lands where the strip stopped: the buttons are that page's again.
        page = scrub.end(page)!!
        assertTrue(buttons().single().enabled)
        buttons().single().onClick()
        assertEquals(listOf(9), removed)
    }

    @Test
    fun aMovingPagerOrStripIsNotSteady() {
        assertTrue(PageActions.steady(null, pagerMoving = false, stripMoving = false))
        assertFalse(PageActions.steady(null, pagerMoving = true, stripMoving = false))
        assertFalse(PageActions.steady(null, pagerMoving = false, stripMoving = true))
        assertFalse(PageActions.steady(2, pagerMoving = false, stripMoving = false))
    }

    @Test
    fun bothViewersGuardTheirToolbar() {
        for (name in listOf("ui/viewer/ViewerScreen.kt", "ui/cloudlib/CloudViewer.kt")) {
            val text = SourceScan.code(File("src/main/kotlin/com/markfoundry/gallery/$name"))
            assertTrue(name, text.contains("PageActions.guard(") && text.contains("{ PageActions.steady(strip, pager) }"))
        }
    }
}

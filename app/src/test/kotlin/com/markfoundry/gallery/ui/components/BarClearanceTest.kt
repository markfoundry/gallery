package com.markfoundry.gallery.ui.components

import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.ui.theme.BarSizes
import com.markfoundry.gallery.ui.theme.Spacing
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bottom slot's clearance, given to each screen for its own route (review tabs-a P2-1): published once for the route
 * on top, Photos at its far end was padded for an album as it left, scrolled back to fill the room and came back short.
 */
class BarClearanceTest {
    private val inset = 24.dp

    private fun code(path: String) = SourceScan.code(File(SourceScan.main, path))

    @Test
    fun theClearanceFollowsWhatTheSlotShows() {
        assertEquals("a toolbar floats, also over a docked bar", Spacing.barClearance + inset, clearanceFor(toolbar = true, navBar = true, docked = true, inset = inset))
        assertEquals(Spacing.barClearance + inset, clearanceFor(toolbar = true, navBar = false, docked = false, inset = inset))
        assertEquals("the floating bar", Spacing.barClearance + inset, clearanceFor(toolbar = false, navBar = true, docked = false, inset = inset))
        assertEquals("the docked bar", BarSizes.docked + inset, clearanceFor(toolbar = false, navBar = true, docked = true, inset = inset))
        assertEquals("a pushed screen: the system bar alone", inset, clearanceFor(toolbar = false, navBar = false, docked = true, inset = inset))
        assertEquals(inset, clearanceFor(toolbar = false, navBar = false, docked = false, inset = inset))
    }

    @Test
    fun eachScreenGetsTheClearanceOfItsOwnRoute() {
        val root = code("ui/AppRoot.kt")
        // Every route's wrapper provides it for the entry's own route, not the one on top: Photos keeps its padding while it
        // leaves for an album and while it comes back.
        val wrapper = root.substring(root.indexOf("private fun NavGraphBuilder.screen("), root.indexOf("private fun shellClearance("))
        assertTrue(wrapper, wrapper.contains("LocalBarClearance provides shellClearance(entry.destination.route, LocalBarHost.current.toolbarKey != null)"))
        // The shell's own padding is for the route on top, provided before the screens compose.
        val shell = root.indexOf("LocalBarClearance provides shellClearance(route, barHost.toolbarKey != null)")
        assertTrue(shell >= 0 && shell < root.indexOf("Routes(\n"))
        // The same bar rule as the one BarHost is given (a navigation bar on a tab root, never next to the rail).
        assertTrue(root.contains("navBar = Route.isTab(route) && LocalWidthClass.current == WidthClass.COMPACT,"))
        assertTrue(root.contains("navBar = if (onTab && !rail) {"))
        assertTrue(root.contains("val rail = LocalWidthClass.current != WidthClass.COMPACT"))
        assertTrue(root.contains("docked = LocalLookTokens.current.navBarStyle == NavBarStyle.DOCKED,"))
        // BarHost publishes nothing after its pass, and every reader reads the local.
        val host = code("ui/components/BarHost.kt")
        assertFalse(host.contains("clearance ="))
        assertFalse(host.contains("var clearance"))
        assertTrue(code("ui/albums/OrganizeUi.kt").contains("fun barClearance(): Dp = LocalBarClearance.current"))
        assertEquals(1, Regex("""LocalBarClearance\.current""").findAll(code("ui/library/PhotosTab.kt")).count())
    }
}

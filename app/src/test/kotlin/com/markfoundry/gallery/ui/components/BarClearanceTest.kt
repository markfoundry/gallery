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
 * The bottom slot's clearance is worked out by the shell before the screens compose (review tabs-a P2-1): published
 * after BarHost's own pass, Photos came back from a pushed screen with that screen's value and its far end sat under the bar.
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
    fun theShellProvidesItBeforeTheScreensForTheBarItShows() {
        val root = code("ui/AppRoot.kt")
        val provided = root.indexOf("LocalBarClearance provides clearanceFor(barHost.toolbarKey != null, Route.isTab(route) && !rail, docked, WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())")
        assertTrue("provided from clearanceFor", provided >= 0)
        assertTrue("before the screens compose", provided < root.indexOf("Routes(\n"))
        // The same rule as the bar BarHost is given.
        assertTrue(root.contains("navBar = if (onTab && !rail) {"))
        assertTrue(root.contains("val onTab = Route.isTab(route)"))
        assertTrue(root.contains("docked = docked,"))
        // BarHost publishes nothing after its pass, and every reader reads the local.
        val host = code("ui/components/BarHost.kt")
        assertFalse(host.contains("clearance ="))
        assertFalse(host.contains("var clearance"))
        assertTrue(code("ui/albums/OrganizeUi.kt").contains("fun barClearance(): Dp = LocalBarClearance.current"))
        assertEquals(1, Regex("""LocalBarClearance\.current""").findAll(code("ui/library/PhotosTab.kt")).count())
    }
}

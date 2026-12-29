package com.markfoundry.gallery.ui

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.settings.SettingsRegistry
import com.markfoundry.gallery.settings.StartTab
import com.markfoundry.gallery.settings.TabNames
import com.markfoundry.gallery.settings.AppSettings
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Layout A (owner, 29 Dec 2026): Photos | Utilities | Search, the albums under the photos, the tools on their own tab. */
class TabsTest {
    private fun code(path: String) = SourceScan.code(File(SourceScan.main, path))

    @Test
    fun theBarAndTheRailArePhotosUtilitiesSearch() {
        assertEquals(Route.tabs, navItems.map { it.key })
        assertEquals(listOf("Photos", "Utilities", "Search"), navItems.map { it.label })
        // The route id stays `albums`: Settings > Open on stores StartTab.ALBUMS by that name.
        assertEquals("albums", navItems[1].key)
        assertEquals(Route.ALBUMS, Route.startOf(StartTab.ALBUMS))
        // The album icon is the Photos top bar's album button now, so the tools tab has an icon of its own.
        assertFalse(navItems[1].icon.name.contains("PhotoAlbum"))
    }

    @Test
    fun theToolsTabIsCalledUtilitiesEverywhereItIsNamed() {
        assertEquals("Utilities", TabNames.UTILITIES)
        assertEquals(TabNames.UTILITIES, SettingsRegistry.startTab.label(AppSettings().copy(startTab = StartTab.ALBUMS)))
        assertEquals(1, Regex("""TabTitle\(TabNames\.UTILITIES\)""").findAll(code("ui/albums/UtilitiesTab.kt")).count())
        // The short Utilities part after the last photo has the same name.
        assertEquals(1, Regex("""EndHeading\(TabNames\.UTILITIES\)""").findAll(code("ui/library/PhotosEndContent.kt")).count())
    }

    @Test
    fun theUtilitiesTabKeepsEveryToolInOrderAndNoAlbums() {
        val tab = code("ui/albums/UtilitiesTab.kt")
        val tools = listOf("People", "Vault", "Cleanup", "Trash", "Tags", "Stats", "Drives", "Back up")
        // The cards, and Dot's group of rows, in the same order as the Library tab had them.
        val cards = Regex("""ToolCard\(Icons\.Outlined\.\w+, "([^"]+)"""").findAll(tab).map { it.groupValues[1] }.toList()
        val rows = Regex("""Tool\(Icons\.Outlined\.\w+, "([^"]+)"""").findAll(tab).map { it.groupValues[1] }.toList()
        assertEquals(tools, cards)
        assertEquals(tools, rows)
        assertEquals(1, Regex("""MapLibraryCard\(""").findAll(tab).count())
        assertEquals(1, Regex("""AudioLibraryRow\(""").findAll(tab).count())
        for (album in listOf("AlbumCover(", "CollectionsRow(", "AlbumOptionsHost(", "AlbumsHeader(", "HiddenAlbumsRow(")) {
            assertFalse("Utilities shows no albums: $album", tab.contains(album))
        }
    }

    @Test
    fun theShellOpensUtilitiesOnItsTabAndAllAlbumsOnItsRoute() {
        val root = code("ui/AppRoot.kt")
        assertEquals(1, Regex("""screen\(Route\.ALBUMS\) \{(?:(?!screen\()[\s\S])*?UtilitiesTab\(""").findAll(root).count())
        assertEquals(1, Regex("""screen\(Route\.ALL_ALBUMS\) \{\s*AllAlbumsScreen\(""").findAll(root).count())
        assertEquals(1, Regex("""screen\(Route\.PHOTOS\) \{\s*PhotosTab\(""").findAll(root).count())
        assertTrue(Route.ALL_ALBUMS in Route.all)
    }
}

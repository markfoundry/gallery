package com.markfoundry.gallery.ui

import com.markfoundry.gallery.domain.CleanupKind
import com.markfoundry.gallery.settings.StartTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteTest {
    @Test
    fun theRouteTableIsTheDesigns() {
        // Design 4.3, in its order, without the three stubs nobody opened (vault/import and vault/export are pages
        // inside the Vault, onboarding is the permission gate).
        assertEquals(
            listOf(
                "photos", "albums", "search", "settings", "settings/{page}", "album/{key}", "collection/{kind}", "viewer",
                "editor/{id}", "memories", "memory/{id}", "people", "people/consent", "person/{id}", "person/{id}/review",
                "vault", "vault/setup", "cleanup", "cleanup/{kind}", "albums/hidden",
                "albums/all", // tabs-a
                "map", "map/at/{lat}/{lon}", // worldmap
                "audio", // formats
                "tags", "tag/{id}", // tags
                "stats", // statsblur
                "drives", "backup", // usbbackup
                "freeup", "freed", // freeup
                "cloud-library", "cloud-viewer", // cloudlib
                "cloud-grid-viewer", // a moved photo opened from Photos
            ),
            Route.all,
        )
        assertEquals(Route.all.size, Route.all.toSet().size)
    }

    @Test
    fun everyRouteIsABuiltScreen() {
        val built = setOf(Route.PHOTOS, Route.ALBUMS, Route.SEARCH, Route.SETTINGS, Route.ALBUM, Route.COLLECTION, Route.VIEWER, Route.HIDDEN_ALBUMS, Route.ALL_ALBUMS, Route.SETTINGS_PAGE,
            Route.EDITOR, Route.CLEANUP, Route.CLEANUP_KIND, Route.PEOPLE, Route.PEOPLE_CONSENT, Route.PERSON, Route.PERSON_REVIEW, Route.MEMORIES, Route.MEMORY, Route.VAULT, Route.VAULT_SETUP,
            Route.MAP, Route.MAP_AT, // worldmap
            Route.AUDIO, // formats
            Route.TAGS, Route.TAG, Route.STATS, // tags, statsblur
            Route.DRIVES, Route.BACKUP, // usbbackup
            Route.FREEUP, Route.FREED, // freeup
            Route.CLOUD_LIBRARY, Route.CLOUD_VIEWER, // cloudlib
            Route.CLOUD_GRID_VIEWER)
        assertEquals(Route.all.toSet(), built)
    }

    @Test
    fun noScreenSaysItIsNotBuilt() {
        // The owner's standing order: nothing half-built or "coming soon" is visible (the cloud package's text included).
        val words = Regex(""""[^"]*(Not built yet|[Cc]oming soon|[Nn]ot available yet|in a later (build|step|version))[^"]*"""")
        val found = com.markfoundry.gallery.SourceScan.files()
            .flatMap { (_, f) -> f.readLines().withIndex().filter { words.containsMatchIn(it.value.substringBefore("//")) }.map { "${f.name}:${it.index + 1}" } }
        assertTrue(found.toString(), found.isEmpty())
    }

    @Test
    fun threeTabsAndTheirStart() {
        assertEquals(listOf("photos", "albums", "search"), Route.tabs)
        assertEquals(Route.PHOTOS, Route.startOf(StartTab.PHOTOS))
        assertEquals(Route.ALBUMS, Route.startOf(StartTab.ALBUMS))
        assertEquals(Route.SEARCH, Route.startOf(StartTab.SEARCH))
        assertTrue(Route.isTab("albums"))
        assertFalse(Route.isTab("settings"))
        assertFalse(Route.isTab(null))
    }

    @Test
    fun allAlbumsIsAScreenOfThePhotosTab() {
        // See all under the Photos tab's Albums pushes it: the bar keeps Photos lit, and Photos tapped there goes back.
        assertFalse(Route.isTab(Route.ALL_ALBUMS))
        assertEquals(Route.PHOTOS, Route.ownerTab(Route.PHOTOS, Route.ALL_ALBUMS))
        assertEquals(TabStep.POP_TO_ROOT, Route.tabStep(Route.PHOTOS, Route.ALL_ALBUMS, Route.PHOTOS))
        assertEquals(TabStep.SWITCH, Route.tabStep(Route.ALBUMS, Route.ALL_ALBUMS, Route.PHOTOS))
    }

    @Test
    fun aCleanupRouteResolvesBackToItsCategory() {
        // Stats > Size opens Large files (U06): the path the shell navigates to must be the one the Cleanup route reads back.
        assertEquals("cleanup/large", Route.cleanup(CleanupKind.LARGE))
        for (kind in CleanupKind.entries) {
            val path = Route.cleanup(kind)
            assertEquals(Route.CLEANUP_KIND.replace("{kind}", kind.route), path)
            assertEquals(kind, CleanupKind.fromRoute(path.substringAfter("cleanup/")))
        }
    }

    @Test
    fun aTagRouteCarriesTheTagIdAndDoesNotShadowTheTagList() {
        // U08: a tag chip in Details opens `tag/{id}`; Library > Tags stays `tags`.
        assertEquals("tag/12", Route.tag(12))
        assertEquals(Route.TAG.replace("{id}", "12"), Route.tag(12))
        assertEquals("tags", Route.TAGS)
        assertTrue(Route.TAG in Route.all && Route.TAGS in Route.all)
    }

    @Test
    fun fullScreenRoutesAreTheViewerEditorAndVault() {
        assertTrue(Route.fullScreen.all { it in Route.all })
        for (r in listOf(Route.VIEWER, Route.EDITOR, Route.VAULT, Route.VAULT_SETUP, Route.CLOUD_VIEWER)) assertTrue(r, r in Route.fullScreen)
        for (r in Route.tabs + Route.SETTINGS + Route.ALBUM + Route.CLEANUP + Route.CLOUD_LIBRARY) assertFalse(r, r in Route.fullScreen)
    }

    @Test
    fun aPushedScreenBelongsToTheTabItWasReachedFrom() {
        assertEquals(Route.ALBUMS, Route.ownerTab(Route.PHOTOS, Route.ALBUMS))
        assertEquals(Route.ALBUMS, Route.ownerTab(Route.ALBUMS, Route.ALBUM))
        assertEquals(Route.PHOTOS, Route.ownerTab(Route.PHOTOS, Route.SETTINGS))
        assertEquals(Route.SEARCH, Route.ownerTab(Route.SEARCH, null))
    }

    @Test
    fun aTabTapReselectsPopsToTheRootOrSwitches() {
        // On the tab itself: scroll to top.
        assertEquals(TabStep.RESELECT, Route.tabStep(Route.PHOTOS, Route.PHOTOS, Route.PHOTOS))
        // On a screen pushed on that tab (rail): back to its root.
        assertEquals(TabStep.POP_TO_ROOT, Route.tabStep(Route.ALBUMS, Route.ALBUM, Route.ALBUMS))
        assertEquals(TabStep.POP_TO_ROOT, Route.tabStep(Route.PHOTOS, Route.SETTINGS, Route.PHOTOS))
        // Another tab, from a tab root or from a screen pushed on a tab (core-1: Photos from Utilities, once Library, and from Search).
        assertEquals(TabStep.SWITCH, Route.tabStep(Route.PHOTOS, Route.ALBUMS, Route.ALBUMS))
        assertEquals(TabStep.SWITCH, Route.tabStep(Route.PHOTOS, Route.SEARCH, Route.SEARCH))
        assertEquals(TabStep.SWITCH, Route.tabStep(Route.SEARCH, Route.ALBUM, Route.ALBUMS))
    }

    @Test
    fun theShellReadsTheScreenWhenATabIsTappedNotFromItsComposition() {
        // core-1: the rail's `::selectTab` kept the route of an early composition, so Photos did nothing from Library (now Utilities) or Search.
        val src = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/AppRoot.kt").readText()
        val body = src.substringAfter("fun selectTab(item: NavItem) {").substringBefore("\n    }\n")
        assertTrue(body.contains("nav.currentBackStackEntry"))
        assertFalse("selectTab must not read the composition's route: $body", Regex("""(?<![.\w])(route|ownerTab)\b""").containsMatchIn(body.replace("Route.ownerTab(", "").replace("Route.tabStep(", "")))
    }
}

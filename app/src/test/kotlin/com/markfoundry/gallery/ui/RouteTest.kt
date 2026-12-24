package com.markfoundry.gallery.ui

import com.markfoundry.gallery.settings.StartTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteTest {
    @Test
    fun theRouteTableIsTheDesigns() {
        // Design 4.3, in its order.
        assertEquals(
            listOf(
                "photos", "albums", "search", "settings", "settings/{page}", "album/{key}", "collection/{kind}", "viewer",
                "editor/{id}", "memories", "memory/{id}", "people", "people/consent", "person/{id}", "person/{id}/review",
                "vault", "vault/setup", "vault/import", "vault/export", "cleanup", "cleanup/{kind}", "albums/hidden", "onboarding",
            ),
            Route.all,
        )
        assertEquals(Route.all.size, Route.all.toSet().size)
    }

    @Test
    fun everyRouteIsAScreenOrAStub() {
        val built = setOf(Route.PHOTOS, Route.ALBUMS, Route.SEARCH, Route.SETTINGS, Route.ALBUM, Route.COLLECTION, Route.VIEWER, Route.HIDDEN_ALBUMS, Route.SETTINGS_PAGE,
            Route.EDITOR, Route.CLEANUP, Route.CLEANUP_KIND, Route.PEOPLE, Route.PEOPLE_CONSENT, Route.PERSON, Route.PERSON_REVIEW, Route.MEMORIES, Route.MEMORY, Route.VAULT, Route.VAULT_SETUP)
        assertEquals(Route.all.toSet(), built + stubScreens.keys)
        assertTrue((built intersect stubScreens.keys).isEmpty())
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
    fun fullScreenRoutesAreTheViewerEditorVaultAndWelcome() {
        assertTrue(Route.fullScreen.all { it in Route.all })
        for (r in listOf(Route.VIEWER, Route.EDITOR, Route.VAULT, Route.VAULT_IMPORT, Route.ONBOARDING)) assertTrue(r, r in Route.fullScreen)
        for (r in Route.tabs + Route.SETTINGS + Route.ALBUM + Route.CLEANUP) assertFalse(r, r in Route.fullScreen)
    }

    @Test
    fun aPushedScreenBelongsToTheTabItWasReachedFrom() {
        assertEquals(Route.ALBUMS, Route.ownerTab(Route.PHOTOS, Route.ALBUMS))
        assertEquals(Route.ALBUMS, Route.ownerTab(Route.ALBUMS, Route.ALBUM))
        assertEquals(Route.PHOTOS, Route.ownerTab(Route.PHOTOS, Route.SETTINGS))
        assertEquals(Route.SEARCH, Route.ownerTab(Route.SEARCH, null))
    }
}

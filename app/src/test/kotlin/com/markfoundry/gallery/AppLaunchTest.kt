package com.markfoundry.gallery

import com.markfoundry.gallery.ui.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLaunchTest {
    @Test
    fun aNotificationMayAskForTheFreeUpScreenAndForNothingElse() {
        assertEquals(Route.FREEUP, AppLaunch.ROUTE_FREEUP)
        assertEquals(setOf(Route.FREEUP), AppLaunch.ROUTES)
        assertTrue(AppLaunch.ROUTES.all { it in Route.all })
        assertEquals(Route.FREEUP, AppLaunch.routeOf("freeup"))
    }

    @Test
    fun aRouteOfAnyOtherNameIsIgnored() {
        // The extra comes in an intent: only a screen the app itself asks for in a notification is ever opened.
        for (other in listOf("vault", "vault/setup", "settings", "viewer", "drives", "photos", "freed", "", "freeup/../vault", " freeup")) assertNull(other, AppLaunch.routeOf(other))
        assertNull(AppLaunch.routeOf(null))
    }
}

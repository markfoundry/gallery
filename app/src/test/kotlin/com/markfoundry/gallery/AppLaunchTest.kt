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

    @Test
    fun aTapOnARunningAppReachesItsOwnActivityInsteadOfStackingASecondOne() {
        // The numbers of NEW_TASK, RESET_TASK_IF_NEEDED and SINGLE_TOP: the flags are checked as values, no Intent is built off a device.
        assertEquals(0x10000000 or 0x00200000 or 0x20000000, AppLaunch.FLAGS)
    }

    @Test
    fun theViewerRequestIsOnlyEverARealLibraryId() {
        // The extra comes in an intent that any app can send to the exported main screen: only a MediaStore id (positive) is read.
        assertEquals(42L, AppLaunch.viewerOf(42L))
        for (other in listOf(0L, -1L, -42L, Long.MIN_VALUE)) assertNull(other.toString(), AppLaunch.viewerOf(other))
        assertNull(AppLaunch.viewerOf(null))
        assertNull(AppLaunch.viewerIn(null))
    }
}

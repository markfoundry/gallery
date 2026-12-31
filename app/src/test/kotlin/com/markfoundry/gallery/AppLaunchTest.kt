package com.markfoundry.gallery

import android.content.Intent
import com.markfoundry.gallery.ui.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLaunchTest {
    @Test
    fun aNotificationMayAskForFreeUpTheCloudLibraryOrBackUpPhotosAndForNothingElse() {
        assertEquals(Route.FREEUP, AppLaunch.ROUTE_FREEUP)
        assertEquals(Route.CLOUD_LIBRARY, AppLaunch.ROUTE_CLOUD_LIBRARY)
        assertEquals(Route.BACKUP, AppLaunch.ROUTE_BACKUP)
        assertEquals(setOf(Route.FREEUP, Route.CLOUD_LIBRARY, Route.BACKUP), AppLaunch.ROUTES)
        assertTrue(AppLaunch.ROUTES.all { it in Route.all })
        assertEquals(Route.FREEUP, AppLaunch.routeOf("freeup"))
        assertEquals(Route.CLOUD_LIBRARY, AppLaunch.routeOf("cloud-library"))
    }

    /** Review of 28 Dec: any app can ask for the Cloud library route; with no bucket set up it opened the Back up page under it. */
    @Test
    fun theCloudLibraryRouteOpensNothingWithoutABucketSetUp() = kotlinx.coroutines.runBlocking {
        assertTrue(AppLaunch.opens(AppLaunch.ROUTE_CLOUD_LIBRARY) { true })
        assertFalse(AppLaunch.opens(AppLaunch.ROUTE_CLOUD_LIBRARY) { false })
        assertTrue("the others are not asked", AppLaunch.opens(AppLaunch.ROUTE_FREEUP) { error("not asked") })
        val root = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/AppRoot.kt").readText()
        val gate = root.indexOf("if (AppLaunch.opens(launchRoute) { CloudLibraryGate.shownNow(context) }) {")
        assertTrue("asked before anything is opened", gate >= 0 && gate < root.indexOf("if (launchRoute == Route.CLOUD_LIBRARY) nav.navigate(Route.BACKUP)"))
        assertTrue(root.indexOf("nav.navigate(launchRoute) { launchSingleTop = true }") > gate)
    }

    @Test
    fun aRouteOfAnyOtherNameIsIgnored() {
        // The extra comes in an intent: only a screen the app itself asks for in a notification is ever opened.
        for (other in listOf("vault", "vault/setup", "settings", "viewer", "drives", "photos", "freed", "", "freeup/../vault", " freeup", "cloud-viewer", "backup/cloud", "cloud")) assertNull(other, AppLaunch.routeOf(other))
        assertNull(AppLaunch.routeOf(null))
    }

    @Test
    fun aTapOnARunningAppReachesItsOwnActivityInsteadOfStackingASecondOne() {
        // The numbers of NEW_TASK, RESET_TASK_IF_NEEDED and SINGLE_TOP: the flags are checked as values, no Intent is built off a device.
        assertEquals(0x10000000 or 0x00200000 or 0x20000000, AppLaunch.FLAGS)
    }

    /**
     * A start with an intent other than the one the task began with (the other launcher entry, `am start -n`) put another whole
     * copy of the main screen on top each time: 35 copies and 312 MB in a monkey run. singleTop hands it to the copy on top.
     * Never singleTask or singleInstance: they close what the app opened above itself (an editor, a picker).
     */
    @Test
    fun aStartWithAnotherIntentReachesTheScreenOnTopInsteadOfStackingACopy() {
        val manifest = java.io.File("src/main/AndroidManifest.xml").readText()
        val main = manifest.substring(manifest.indexOf("android:name=\".MainActivity\"")).substringBefore("/>")
        assertTrue(main, main.contains("android:launchMode=\"singleTop\""))
        assertFalse(manifest.contains("launchMode=\"singleTask\""))
        assertFalse(manifest.contains("launchMode=\"singleInstance"))
        // The new intent is kept and read like a first one.
        val activity = java.io.File("src/main/kotlin/com/markfoundry/gallery/MainActivity.kt").readText()
        val onNew = activity.substring(activity.indexOf("override fun onNewIntent(")).substringBefore("\n    }")
        assertTrue(onNew, onNew.contains("setIntent(intent)") && onNew.contains("AppLaunch.routeIn(intent)"))
    }

    @Test
    fun theViewerRequestIsOnlyEverARealLibraryId() {
        // The extra comes in an intent that any app can send to the exported main screen: only a MediaStore id (positive) is read.
        assertEquals(42L, AppLaunch.viewerOf(42L))
        for (other in listOf(0L, -1L, -42L, Long.MIN_VALUE)) assertNull(other.toString(), AppLaunch.viewerOf(other))
        assertNull(AppLaunch.viewerOf(null))
        assertNull(AppLaunch.viewerIn(null))
    }

    /** An intent whose extras can be read only as [extras] says, and that the system started with [flags]. */
    private class FakeIntent(private val flagValue: Int, private val route: String? = null, private val viewer: Long? = null, private val unreadable: Boolean = false) : Intent() {
        override fun getFlags(): Int = flagValue
        override fun hasExtra(name: String?): Boolean = if (unreadable) throw RuntimeException("bad parcel") else viewer != null
        override fun getLongExtra(name: String?, defaultValue: Long): Long = if (unreadable) throw RuntimeException("bad parcel") else viewer ?: defaultValue
        override fun getStringExtra(name: String?): String? = if (unreadable) throw RuntimeException("bad parcel") else route
    }

    @Test
    fun anIntentWhoseBundleCannotBeReadAsksForNothingAndNeverThrows() {
        // Both reads are guarded: the route is read first on every start, so an unreadable bundle must not stop the app there.
        val bad = FakeIntent(0, unreadable = true)
        assertNull(AppLaunch.routeIn(bad))
        assertNull(AppLaunch.viewerIn(bad))
        assertNull(AppLaunch.safely<String> { throw IllegalStateException("x") })
        assertEquals("a", AppLaunch.safely { "a" })
    }

    @Test
    fun anIntentFromTheRecentAppsListAsksForNothingBecauseItIsTheOldOne() {
        val history = Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
        assertEquals(0x00100000, history)
        assertTrue(AppLaunch.fromHistory(history))
        assertTrue(AppLaunch.fromHistory(history or AppLaunch.FLAGS))
        assertFalse(AppLaunch.fromHistory(AppLaunch.FLAGS))
        assertFalse(AppLaunch.fromHistory(0))
        // The same extras that a press brings are dropped when the card brings them back, and read when it is a press.
        assertEquals(42L, AppLaunch.viewerIn(FakeIntent(AppLaunch.FLAGS, viewer = 42L)))
        assertNull(AppLaunch.viewerIn(FakeIntent(AppLaunch.FLAGS or history, viewer = 42L)))
        assertEquals("freeup", AppLaunch.routeIn(FakeIntent(AppLaunch.FLAGS, route = "freeup")))
        assertNull(AppLaunch.routeIn(FakeIntent(AppLaunch.FLAGS or history, route = "freeup")))
        assertFalse(AppLaunch.fromHistory(null as Intent?))
    }
}

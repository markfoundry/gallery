package com.markfoundry.gallery

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * The intent that opens the app, for a notification tap. It names [MainActivity] itself, not the launcher entry: the app has two
 * launcher entries of which one is enabled (icon/AppIconSwitcher), and `getLaunchIntentForPackage` would freeze whichever is enabled
 * when the notification is posted. A tap after the icon changed would then aim at a disabled component. [MainActivity] is always
 * there, and its task is the one the launcher entry started (the entries are aliases of it).
 */
object AppLaunch {
    /** The extra that asks for a screen to be opened (one of [ROUTES]); anything else in it is ignored. */
    const val EXTRA_ROUTE = "com.markfoundry.gallery.route"

    /** The screen of Free up space (its check's notifications open it). Equal to the route table's `freeup`. */
    const val ROUTE_FREEUP = "freeup"

    /**
     * The Cloud library, where a restore's card is (its notification opens it, over the Back up page). Equal to the route table's
     * `cloud-library`. The screen checks for itself that a bucket is set up: asked for with none, it goes back at once.
     */
    const val ROUTE_CLOUD_LIBRARY = "cloud-library"

    /** Back up photos (the backup's status alerts open it). Equal to the route table's `backup`. */
    const val ROUTE_BACKUP = "backup"

    /** The extra that asks for the viewer on a library item (the id of its MediaStore row), from "Open in" of the standalone viewer. */
    const val EXTRA_VIEWER_ID = "com.markfoundry.gallery.viewer_id"

    /** The only screens a notification may ask for: a route in an intent from outside is never opened unless it is one of these. */
    val ROUTES = setOf(ROUTE_FREEUP, ROUTE_CLOUD_LIBRARY, ROUTE_BACKUP)

    /**
     * Single top: with a standard activity and no such flag a tap on a running app stacks a second [MainActivity] over the first
     * (seen on an emulator: two entries in one task), instead of reaching its onNewIntent.
     */
    const val FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or Intent.FLAG_ACTIVITY_SINGLE_TOP

    /** [route] (one of [ROUTES]) is opened once the app is up; null opens it as it was. */
    fun intent(context: Context, route: String? = null): Intent =
        Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(ComponentName(context, MainActivity::class.java))
            .setFlags(FLAGS)
            .apply { if (route != null) putExtra(EXTRA_ROUTE, route) }

    /**
     * The intent of "Open in": the app, with the viewer to open on the library item [id]. The user pressed a button for it, so
     * bringing the app's own task to the front is wanted here (it is the opposite of the open-with screen, which never does).
     * The shell checks the id against the library again: any app can send this extra to the exported main screen.
     */
    fun viewerIntent(context: Context, id: Long): Intent = intent(context).putExtra(EXTRA_VIEWER_ID, id)

    /**
     * The library item [intent] asks the viewer for, or null. A bundle that cannot be read counts as none, and so does an intent the
     * system started from the recent-apps list ([fromHistory]): it is the old one the task was made with, not a new press.
     */
    fun viewerIn(intent: Intent?): Long? =
        if (fromHistory(intent)) null else viewerOf(safely { intent?.takeIf { it.hasExtra(EXTRA_VIEWER_ID) }?.getLongExtra(EXTRA_VIEWER_ID, 0L) })

    /**
     * True for an intent the system started from the recent-apps list. A task whose root activity finished (Back from it, on Android 11)
     * is relaunched from its card with the intent it was first started with, so an old "Open in" or notification request would come back
     * with it: it asks for nothing now.
     */
    fun fromHistory(intent: Intent?): Boolean = fromHistory(safely { intent?.flags } ?: 0)

    fun fromHistory(flags: Int): Boolean = flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0

    /** [read] of an intent's extras or flags, or null when the bundle cannot be read (an extra of a class this app does not have throws). */
    internal inline fun <T> safely(read: () -> T?): T? = try {
        read()
    } catch (_: RuntimeException) {
        null
    }

    /** Only a real MediaStore id (positive) counts: the standalone viewer's own negative ids are never the library's. */
    fun viewerOf(extra: Long?): Long? = extra?.takeIf { it > 0L }

    /** The screen [intent] asks for, or null: only a known route counts. */
    fun routeIn(intent: Intent?): String? = if (fromHistory(intent)) null else routeOf(safely { intent?.getStringExtra(EXTRA_ROUTE) })

    fun routeOf(extra: String?): String? = extra?.takeIf { it in ROUTES }

    /**
     * Whether [route] (from [routeIn]) is opened at all. Any app can ask the exported main screen for the Cloud library: with no bucket set up
     * ([cloudSetUp], read off the main thread) nothing is opened, not even the Back up page it sits over. The others always are.
     */
    suspend fun opens(route: String, cloudSetUp: suspend () -> Boolean): Boolean = route != ROUTE_CLOUD_LIBRARY || cloudSetUp()
}

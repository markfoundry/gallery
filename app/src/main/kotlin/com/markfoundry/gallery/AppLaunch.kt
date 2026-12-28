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

    /** The extra that asks for the viewer on a library item (the id of its MediaStore row), from "Open in" of the standalone viewer. */
    const val EXTRA_VIEWER_ID = "com.markfoundry.gallery.viewer_id"

    /** The only screens a notification may ask for: a route in an intent from outside is never opened unless it is one of these. */
    val ROUTES = setOf(ROUTE_FREEUP)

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

    /** The library item [intent] asks the viewer for, or null. A bundle that cannot be read counts as none. */
    fun viewerIn(intent: Intent?): Long? = viewerOf(runCatching { intent?.takeIf { it.hasExtra(EXTRA_VIEWER_ID) }?.getLongExtra(EXTRA_VIEWER_ID, 0L) }.getOrNull())

    /** Only a real MediaStore id (positive) counts: the standalone viewer's own negative ids are never the library's. */
    fun viewerOf(extra: Long?): Long? = extra?.takeIf { it > 0L }

    /** The screen [intent] asks for, or null: only a known route counts. */
    fun routeIn(intent: Intent?): String? = routeOf(intent?.getStringExtra(EXTRA_ROUTE))

    fun routeOf(extra: String?): String? = extra?.takeIf { it in ROUTES }
}

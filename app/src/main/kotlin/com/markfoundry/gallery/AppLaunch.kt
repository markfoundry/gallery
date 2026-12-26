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
    fun intent(context: Context): Intent =
        Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(ComponentName(context, MainActivity::class.java))
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
}

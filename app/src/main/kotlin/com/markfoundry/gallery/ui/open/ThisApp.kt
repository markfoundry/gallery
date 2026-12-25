package com.markfoundry.gallery.ui.open

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * A chooser for this intent without this app's own "Open with" and picker entries: "Open with another app" must not
 * offer the app the user is in.
 */
fun Intent.withoutThisApp(context: Context, title: String): Intent =
    Intent.createChooser(this, title).putExtra(
        Intent.EXTRA_EXCLUDE_COMPONENTS,
        arrayOf(ComponentName(context, OpenWithActivity::class.java), ComponentName(context, PickActivity::class.java)),
    )

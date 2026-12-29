package com.markfoundry.gallery.ui.viewer

import android.content.ClipData
import android.os.Build
import android.os.PersistableBundle
import com.markfoundry.gallery.ui.cloudlib.ShareClip

/**
 * What a details row copies: a place, a path, a file name. Marked sensitive so Android's copy preview and the keyboard's
 * clipboard history do not show it, and a tap that copies by mistake leaves nothing readable behind.
 */
internal fun detailsClip(label: String, value: String): ClipData =
    ClipData.newPlainText(label, value).apply {
        description.extras = PersistableBundle().apply { putBoolean(ShareClip.sensitiveKey(), true) }
    }

/** Android 13 and later show their own "copied" preview, so the app's snackbar would be a second confirmation. */
internal fun copyNeedsOwnMessage(sdk: Int): Boolean = sdk < Build.VERSION_CODES.TIRAMISU

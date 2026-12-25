package com.markfoundry.gallery.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * The one web address the app knows besides the model hosts: where the privacy policy is published (the Play Console asks for the
 * same address). Blank until the page exists: while it is blank the About card shows no row. The row hands the address to the
 * browser (ACTION_VIEW), so the user leaves the app and the app opens no connection of its own: `NetworkOnlyInNetTest` allows this file
 * to hold an address for that reason and checks that it holds only this one, https, with no query.
 */
object PrivacyLinks {
    const val POLICY_URL = ""

    /** The About row exists only when there is an address to open. */
    val shown: Boolean get() = POLICY_URL.isNotBlank()

    /** Opens [POLICY_URL] in the user's browser. A phone with no browser shows nothing and loses nothing. */
    fun open(context: Context) {
        if (!shown) return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(POLICY_URL)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // No browser installed: the row does nothing.
        }
    }
}

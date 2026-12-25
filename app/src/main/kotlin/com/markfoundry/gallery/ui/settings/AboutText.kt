package com.markfoundry.gallery.ui.settings

import com.markfoundry.gallery.AppName

/** The words of the About card that are not computed (plain constants so a unit test can read them). */
object AboutText {
    const val ON_PHONE_TITLE = "What stays on this phone"
    const val ON_PHONE = "Everything ${AppName.NAME} keeps, its library index, tags, faces, places, settings and the Vault, is on this phone and listed under Privacy. " +
        "Android does not back it up, and uninstalling ${AppName.NAME} removes it."

    const val NETWORK = "No update checks, no account. The only connection ${AppName.NAME} makes is a model download you allowed."

    const val POLICY_TITLE = "Privacy policy"
    const val POLICY = "Opens in your browser. ${AppName.NAME} makes no connection for it."
    const val POLICY_OPENS = "Open the privacy policy in your browser"
}

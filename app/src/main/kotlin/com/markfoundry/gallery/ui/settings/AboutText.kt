package com.markfoundry.gallery.ui.settings

import com.markfoundry.gallery.AppInfo

/** The words of the About card that are not computed (plain constants so a unit test can read them). */
object AboutText {
    const val ON_PHONE_TITLE = "What stays on this phone"
    const val ON_PHONE = "Everything ${AppInfo.NAME} keeps, its library index, tags, faces, places, settings and the Vault, is on this phone and listed under Privacy. " +
        "Android does not back it up, and uninstalling ${AppInfo.NAME} removes it."

    const val LICENCE_TITLE = "Licence"
    const val LICENCE = "${AppInfo.NAME} is free to use. Its source code is under the PolyForm Strict License 1.0.0: source available, not open source. " +
        "Others may read the code but may not copy it or make changed versions. " +
        "The libraries and models the app uses keep their own licences, listed under Licences."

    const val WORKING_NAME_TITLE = "Working name"
    const val WORKING_NAME = "\"${AppInfo.NAME}\" is a working name. The final name is chosen before the store release."

    /** The publisher, not a person. */
    const val COPYRIGHT = "Copyright (c) 2026 markfoundry"

    /** The text of docs/play/LEGAL.md 5.3. "No web links" is true only while the privacy policy row (a link to the browser) is hidden. */
    fun network(policyLinkShown: Boolean): String = if (policyLinkShown) NETWORK_TAIL.replaceFirstChar { it.uppercase() } else "No web links, $NETWORK_TAIL"

    private const val NETWORK_TAIL = "no update checks, no account. The only connections ${AppInfo.NAME} makes are a model download you allowed and, only if you set them up and allow them, a cloud backup to a bucket of your own and a share service of your own."

    const val POLICY_TITLE = "Privacy policy"
    const val POLICY = "Opens in your browser. ${AppInfo.NAME} makes no connection for it."
    const val POLICY_OPENS = "Open the privacy policy in your browser"
}

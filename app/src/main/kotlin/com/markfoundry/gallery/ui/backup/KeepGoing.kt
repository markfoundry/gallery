package com.markfoundry.gallery.ui.backup

/**
 * The "Keep backups going" card of the Back up page: what on this phone holds a backup back right now, each with the system screen that changes
 * it. Pure, so the list and its words are unit tests ([KeepGoingTest]); [KeepGoingCard] reads the phone and draws it. The card only opens
 * Android's own settings: it never asks for the battery exemption itself.
 */
object KeepGoing {
    /** The phone as the card needs it. [unrestricted]: battery use for the app is Unrestricted (`PowerManager.isIgnoringBatteryOptimizations`). */
    data class Phone(
        val batterySaver: Boolean,
        val unrestricted: Boolean,
        val notifications: Boolean,
        val mobileDataOnly: Boolean,
        val samsung: Boolean,
        /** New items may go on mobile data ("Back up new items on mobile data" is on with the automatic backup). */
        val mobileAllowed: Boolean = false,
    )

    /** In the order they are shown: what stops a run now, then what makes a long one fragile, then what keeps the app from saying so. */
    enum class Blocker(val title: String, val body: String, val button: String) {
        BATTERY_SAVER("Battery saver is on", "A backup waits while battery saver is on.", "Battery saver settings"),
        MOBILE_DATA("The phone is on mobile data", "A backup waits for Wi-Fi or another unmetered network.", "Wi-Fi settings"),

        /** In the place of [MOBILE_DATA] while new items may go on mobile data: the sentence above would not be true of them. */
        MOBILE_DATA_NEW_ONLY("The phone is on mobile data", "New items go on mobile data, up to the limit a day. Everything else waits for Wi-Fi or another unmetered network.", "Wi-Fi settings"),
        NOT_UNRESTRICTED(
            "Battery use is not Unrestricted",
            "Android may stop a long backup in the background, and an automatic backup then runs only in short turns. In the app's settings, open Battery and choose Unrestricted.",
            "App settings",
        ),
        NOTIFICATIONS_OFF("Notifications are off", "The app cannot tell you when a backup is paused or has failed.", "Notification settings"),
    }

    fun blockers(p: Phone): List<Blocker> = buildList {
        if (p.batterySaver) add(Blocker.BATTERY_SAVER)
        if (p.mobileDataOnly) add(if (p.mobileAllowed) Blocker.MOBILE_DATA_NEW_ONLY else Blocker.MOBILE_DATA)
        if (!p.unrestricted) add(Blocker.NOT_UNRESTRICTED)
        if (!p.notifications) add(Blocker.NOTIFICATIONS_OFF)
    }

    const val TITLE = "Keep backups going"

    fun summary(blockers: List<Blocker>): String = when (blockers.size) {
        0 -> "None of the settings this app can read is holding backups back."
        1 -> "1 thing on this phone can hold a backup back."
        else -> "${blockers.size} things on this phone can hold a backup back."
    }

    /** A phone maker's own list of apps it puts to sleep cannot be read: the steps are said in words. Null for a phone with no such list we know. */
    fun makerSteps(p: Phone): String? =
        if (p.samsung) "On a Samsung phone, also open Settings > Battery > Background usage limits > Never sleeping apps and add this app." else null

    fun isSamsung(manufacturer: String?): Boolean = manufacturer.equals("samsung", ignoreCase = true)
}

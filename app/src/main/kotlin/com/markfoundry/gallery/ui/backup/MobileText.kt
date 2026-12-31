package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.backup.MobileData
import com.markfoundry.gallery.domain.SizeFormat
import java.util.Locale

/**
 * The words of "Back up new items on mobile data" on the Back up page: the switch, the question it asks before it turns on, the limit a day,
 * and the line that says what new items wait for. Pure, so the wording is tested: it makes promises about what is sent and when.
 */
internal object MobileText {
    const val TITLE = "Back up new items on mobile data"

    /** The switch's line. [autoOn]: "Back up automatically" is on; without it there is no backup this could add to. */
    fun summary(autoOn: Boolean, allowed: Boolean, limitBytes: Long, locale: Locale = Locale.getDefault()): String = when {
        !autoOn -> NEEDS_AUTO
        allowed -> "On. Photos and videos you add from now on are also sent over mobile data when there is no Wi-Fi, up to ${limit(limitBytes, locale)} a day, on battery too, never while roaming. Everything else waits for Wi-Fi."
        else -> OFF
    }

    /** The switch's own line on the page. The whole of what it allows is in the question it asks and in the sheet ([summary]). */
    fun rowLine(autoOn: Boolean, allowed: Boolean, limitBytes: Long, locale: Locale = Locale.getDefault()): String = when {
        !autoOn -> NEEDS_AUTO
        allowed -> "On, up to ${limit(limitBytes, locale)} a day. Never while roaming."
        else -> OFF
    }

    const val OFF = "Off. The automatic backup waits for Wi-Fi."
    const val NEEDS_AUTO = "Not available while \"${CloudText.AUTO_TITLE}\" is off: this only adds to the automatic backup."

    /** The switch can be used: turning it off is always possible, turning it on needs the automatic backup. */
    fun enabled(autoOn: Boolean, allowed: Boolean): Boolean = autoOn || allowed

    const val ASK_TITLE = "Use mobile data for new items?"

    /** What the user allows, in full, before the switch turns on. */
    fun askBody(limitBytes: Long, locale: Locale = Locale.getDefault()): String =
        "Photos and videos you add from now on are encrypted on this phone and sent over mobile data when there is no Wi-Fi, " +
            "up to ${limit(limitBytes, locale)} a day and never while roaming. " +
            "Your existing library, and anything bigger than what is left of the day's limit, wait for Wi-Fi. This uses your data plan."

    const val ALLOW = "Allow mobile data"
    const val NOT_NOW = "Not now"

    const val LIMIT_TITLE = "Mobile data limit a day"
    const val LIMIT_SUMMARY = "A file that does not fit what is left of the day waits whole for Wi-Fi, or for the next day."

    /** "100 MB", "300 MB", "1.0 GB": the choices of the limit, in the page's own sizes. */
    fun limitLabels(locale: Locale = Locale.getDefault()): List<String> = MobileData.LIMITS.map { limit(it, locale) }

    /** Which of the choices the settings hold (the default for a value that is none of them). */
    fun limitIndex(limitBytes: Long): Int = MobileData.LIMITS.indexOf(MobileData.limitOrDefault(limitBytes))

    private fun limit(bytes: Long, locale: Locale): String = SizeFormat.bytes(MobileData.limitOrDefault(bytes), locale)

    /** Added to the charger rule's line while mobile data is allowed: that rule's sentence is about the Wi-Fi backup. */
    fun chargingSummary(mobileOn: Boolean): String =
        if (mobileOn) CloudText.CHARGING_SUMMARY + " New items you allowed on mobile data wait for neither." else CloudText.CHARGING_SUMMARY

    /** Added under a cloud destination's name while mobile data is allowed. */
    fun destination(line: String, mobileOn: Boolean, allowed: Boolean): String = if (mobileOn && allowed) "$line. New items also go on mobile data." else line

    /** How the page's privacy paragraph starts for a cloud backup: on which network copies are sent. */
    fun privacyLead(mobileOn: Boolean): String =
        if (mobileOn) "Photos and videos are encrypted on this phone, then sent on Wi-Fi or another connection that is not mobile data, or on mobile data for the new items you allowed, to your cloud, and only while you allow it. "
        else "Photos and videos are encrypted on this phone, then sent on an unmetered network (usually Wi-Fi) to the cloud you chose, and only while you allow it. "

    const val QUEUED = "Waiting for mobile data or Wi-Fi, not roaming"

    /** The line of the mobile run while it is the only work that waits ([mobile]); null otherwise, and the Wi-Fi backup's own line is shown. */
    fun queuedLine(mobile: Boolean, retryAtMs: Long, startsAtMs: Long, nowMs: Long): String? =
        if (!mobile) null else BackupPageText.cloudRetry(retryAtMs, nowMs) ?: BackupPageText.cloudStartsAgain(startsAtMs, nowMs) ?: QUEUED

    /**
     * What new items wait for, under the status card, or null when there is nothing to say. [on]: mobile data is allowed and the automatic
     * backup is on. [fresh]: new items not backed up yet; [waiting]: of those, the ones that do not fit what is left of today
     * ([MobileData.Plan]). [spent] of [limitBytes] went over mobile data today. [link]: the phone's link now, null when it was not read.
     */
    fun line(on: Boolean, link: MobileData.Link?, fresh: Int, waiting: Int, spent: Long, limitBytes: Long, locale: Locale = Locale.getDefault()): String? {
        if (!on) return null
        val cap = MobileData.limitOrDefault(limitBytes)
        val used = "${SizeFormat.bytes(spent.coerceAtLeast(0), locale)} of ${SizeFormat.bytes(cap, locale)} used today"
        if (fresh <= 0) return if (spent > 0) "Mobile data: $used." else null
        val no = link?.let(MobileData::linkNo)
        return when {
            no == MobileData.No.DATA_SAVER -> "Data Saver is on, so ${items(fresh, locale)} for Wi-Fi. Android's Data Saver settings decide whether this app may use mobile data in the background."
            no == MobileData.No.ROAMING -> "The phone is roaming, so ${items(fresh, locale)} for Wi-Fi."
            spent >= cap -> "Today's limit for mobile data is used ($used): ${items(fresh, locale)} for Wi-Fi, or for tomorrow."
            waiting >= fresh -> "Waiting for Wi-Fi: ${bigger(waiting, locale)} than what is left of today's limit for mobile data ($used)."
            waiting > 0 -> "Mobile data is allowed for new items: ${SizeFormat.count(fresh - waiting, locale)} can go without Wi-Fi. Waiting for Wi-Fi: ${bigger(waiting, locale)} than what is left of today's limit ($used)."
            else -> "Mobile data is allowed for new items: ${items(fresh, locale)} to be sent when there is no Wi-Fi ($used)."
        }
    }

    private fun items(n: Int, locale: Locale): String = if (n == 1) "1 new item waits" else "${SizeFormat.count(n, locale)} new items wait"
    private fun bigger(n: Int, locale: Locale): String = if (n == 1) "1 item is bigger" else "${SizeFormat.count(n, locale)} items are bigger"
}

package com.markfoundry.gallery.backup

import androidx.work.WorkInfo
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.perf.Reason
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupResult
import java.util.Locale

/**
 * What the backup tells the user when its page is not on screen: that Android paused it, that a run failed, that files have waited
 * too long. Counts and reasons only, never a name, so it is safe on the lock screen.
 */
internal data class BackupAlert(val kind: Kind, val title: String, val text: String) {
    enum class Kind {
        /** Android's daily limit for a foreground transfer ended the run's foreground time. */
        TIME_LIMIT,

        /** A run ended with files it could not copy, or for a reason that needs the user. */
        FAILED,

        /** Files have waited more than a day and nothing was copied in that day. */
        STALE,

        PAUSED_BATTERY_SAVER,
        PAUSED_LOW_BATTERY,
        PAUSED_NO_NETWORK,
        PAUSED_MEMORY,

        /** A run ended on an error nobody expected. */
        ERROR,

        /** The app started a backup by itself for the first time on a phone that was set up before it did so. */
        AUTO_ON,

        /** Files too big for a backup in the background have waited more than a day ([BigFiles]). */
        LARGE_WAITING,

        /** A selection's work was ended: its files cannot finish in a backup in the background ([SelectedPark]). */
        SELECTED_WAITING,

        /** New items wait only because today's limit for mobile data is used ([MobileData]). */
        MOBILE_LIMIT,
    }
}

/**
 * The words of each alert and the rule that keeps them few. Pure, so both are unit tests ([BackupAlertsTest]). All kinds share one
 * channel and one notification id: a new alert replaces the one before it, they never stack.
 */
internal object BackupAlerts {
    const val CHANNEL_ID = "photo_backup_status"
    const val CHANNEL_NAME = "Backup status"
    const val CHANNEL_DESCRIPTION = "When a backup is paused, has failed, or has photos waiting for more than a day."

    /** One id for every kind (NotificationIdsTest keeps it apart from the other notices). */
    const val NOTIFICATION_ID = 4130

    /** The one-time "Automatic backup is on" has an id of its own. */
    const val AUTO_NOTIFICATION_ID = 4131

    /** Large files that wait, and a selection that waits for the app, each have their own: neither may take the place of a failure nobody has seen. */
    const val LARGE_NOTIFICATION_ID = 4132
    const val SELECTED_NOTIFICATION_ID = 4133

    /** New items that wait for today's mobile data limit: quiet, and never in the place of a failure. */
    const val MOBILE_NOTIFICATION_ID = 4135

    /** The same kind is said at most once in this long. */
    const val SAME_KIND_GAP_MS = 24 * 60 * 60_000L

    fun timeLimit() = BackupAlert(BackupAlert.Kind.TIME_LIMIT, "Backup paused by Android after 6 hours", "It continues on its own.")

    private const val SEE_WHAT = "Open Backup to see what to do."

    /**
     * How a run ended, when that is worth a notice: files that could not be copied, or an ending with a reason. Null for a run that went as hoped and
     * for one the user stopped. The title is the page's own ([BackupMessages.finish]) without the drive's name, which is the user's text.
     */
    fun ending(r: BackupResult, cloud: Boolean, locale: Locale = Locale.getDefault()): BackupAlert? {
        val m = BackupMessages.finish(r, dest = "", locale = locale, cloud = cloud) ?: return null
        if (m.tone == BackupMessage.Tone.INFO) return null
        return BackupAlert(BackupAlert.Kind.FAILED, m.title, SEE_WHAT)
    }

    /**
     * The kind of pause worth a notice, or null: the pacer's own reason first ([reason]), else what WorkManager stopped the work for ([stopCode]).
     * Heat passes in minutes, unplugging is the user's own act, and Android's time limit has a notice of its own ([timeLimit]).
     */
    fun pausedKind(reason: Reason?, stopCode: Int?): BackupAlert.Kind? = when (reason) {
        Reason.BATTERY_SAVER -> BackupAlert.Kind.PAUSED_BATTERY_SAVER
        Reason.LOW_BATTERY -> BackupAlert.Kind.PAUSED_LOW_BATTERY
        Reason.LOW_MEMORY -> BackupAlert.Kind.PAUSED_MEMORY
        Reason.THERMAL, Reason.NOT_CHARGING, Reason.USING_APP -> null
        null -> when (stopCode) {
            WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY -> BackupAlert.Kind.PAUSED_NO_NETWORK
            WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW -> BackupAlert.Kind.PAUSED_LOW_BATTERY
            else -> null
        }
    }

    /** The words of a pause: why, and what ends it. */
    fun paused(kind: BackupAlert.Kind): BackupAlert = when (kind) {
        BackupAlert.Kind.PAUSED_BATTERY_SAVER -> BackupAlert(kind, "Backup paused: battery saver is on", "It continues when battery saver is off.")
        BackupAlert.Kind.PAUSED_LOW_BATTERY -> BackupAlert(kind, "Backup paused: the battery is low", "It continues when the phone is charging.")
        BackupAlert.Kind.PAUSED_NO_NETWORK -> BackupAlert(kind, "Backup paused: no Wi-Fi", "It continues when the phone is on Wi-Fi or another unmetered network.")
        BackupAlert.Kind.PAUSED_MEMORY -> BackupAlert(kind, "Backup paused: the phone is short of memory", "It continues on its own.")
        else -> throw IllegalArgumentException("not a pause")
    }

    /** [pending] files have waited more than a day. It guesses no reason: the page shows what holds the backup back. */
    fun stale(pending: Int, locale: Locale = Locale.getDefault()): BackupAlert =
        BackupAlert(BackupAlert.Kind.STALE, BackupTruth.waited(pending, locale) + " for backup", "Open Backup to see why.")

    /** Said once, at the first run the app starts by itself, on a phone that had a bucket before the automatic backup existed. */
    fun autoOn() = BackupAlert(
        BackupAlert.Kind.AUTO_ON,
        "Automatic backup is on",
        "${AppInfo.NAME} now backs up to your cloud by itself while the phone charges on Wi-Fi. You can turn this off in Backup.",
    )

    /** Whether [autoOn] is due: never said, and no screen of the app shows (with one up, the switch on the page says it). */
    fun tellsAutoOn(state: BackupWatchState, appVisible: Boolean): Boolean = state.autoToldAtMs == 0L && tells(appVisible)

    /** An error ended a run. [gaveUp]: it was the third in a row, and the work is not asked for again. */
    fun error(gaveUp: Boolean = false) = BackupAlert(BackupAlert.Kind.ERROR, "Backup stopped by an error", if (gaveUp) SEE_WHAT else "It tries again on its own.")

    /** A run that ended with nothing left takes an older notice down. Not a run for a few chosen files: it says nothing of the library. */
    /** [leftOut]: files the run did not take (too big for the background): its "nothing remaining" then says nothing of them. */
    fun clearsNotice(result: BackupResult, wholePlan: Boolean, leftOut: Int = 0): Boolean =
        wholePlan && leftOut == 0 && result.end == BackupEnd.Complete && result.remaining == 0

    /**
     * What a run that copies files proves wrong: a pause it has left behind. Not an error: a run that crashed once can copy a little and
     * crash again, and its notice is the only word of that until a run ends well ([clearsNotice], `RunGuard.ended`).
     */
    private val endedByCopying = setOf(
        BackupAlert.Kind.PAUSED_BATTERY_SAVER, BackupAlert.Kind.PAUSED_LOW_BATTERY, BackupAlert.Kind.PAUSED_NO_NETWORK, BackupAlert.Kind.PAUSED_MEMORY,
    )

    /**
     * A run has sent [sentBytes] of its files: the pause whose notice is to be taken down, or null. It is the last notice said under the
     * shared id ([state]) when that is a pause: "Backup paused" beside a backup that copies says what is no longer so. Any other notice
     * there (an error, files that failed, files that waited a day, Android's limit) still says something true and stays for a run's end
     * to settle. Not a run for a few chosen files or on mobile data ([wholePlan] false): it says nothing of the library.
     */
    fun pauseEndedBy(sentBytes: Long, wholePlan: Boolean, state: BackupWatchState): BackupAlert.Kind? {
        if (!wholePlan || sentBytes <= 0) return null
        val last = BackupAlert.Kind.entries.filter { idOf(it) == NOTIFICATION_ID }.mapNotNull { k -> state.said[k.name]?.let { k to it } }.maxByOrNull { it.second }
        return last?.first?.takeIf { it in endedByCopying }
    }

    /**
     * [state] once the notice of [kind] was taken down because the run copies: when it was said is forgotten, so the same pause coming
     * back the same day is said again ([mayPost]) and the backup is never paused with no notice of it.
     */
    fun forgotten(kind: BackupAlert.Kind, state: BackupWatchState): BackupWatchState = state.copy(said = state.said - kind.name)

    /** [n] large files have waited more than a day for a run with the foreground. */
    fun largeWaiting(n: Int, locale: Locale = Locale.getDefault()): BackupAlert = BackupAlert(BackupAlert.Kind.LARGE_WAITING, BigFiles.noticeTitle(n, locale), BigFiles.NOTICE_TEXT)

    /** [n] files of a selection wait for a run with the app open. */
    fun selectedWaiting(n: Int, locale: Locale = Locale.getDefault()): BackupAlert = BackupAlert(BackupAlert.Kind.SELECTED_WAITING, BigFiles.pickedTitle(n, locale), BigFiles.PICKED_TEXT)

    /** [n] new items wait for Wi-Fi or for tomorrow: today's limit for mobile data leaves no room for them. Said once a day at most ([mayPost]). */
    fun mobileLimit(n: Int, locale: Locale = Locale.getDefault()): BackupAlert = BackupAlert(
        BackupAlert.Kind.MOBILE_LIMIT,
        if (n == 1) "1 new item waits for Wi-Fi" else "${SizeFormat.count(n, locale)} new items wait for Wi-Fi",
        "Today's limit for mobile data leaves no room. They go on Wi-Fi, or tomorrow.",
    )

    /**
     * The id a kind is posted under: one for the notices of a pause, a failure or a wait (a new one replaces the old), and one of its own for
     * [autoOn], for [largeWaiting], for [selectedWaiting] and for [mobileLimit], which must not take a failure's place.
     */
    fun idOf(kind: BackupAlert.Kind): Int = when (kind) {
        BackupAlert.Kind.AUTO_ON -> AUTO_NOTIFICATION_ID
        BackupAlert.Kind.LARGE_WAITING -> LARGE_NOTIFICATION_ID
        BackupAlert.Kind.SELECTED_WAITING -> SELECTED_NOTIFICATION_ID
        BackupAlert.Kind.MOBILE_LIMIT -> MOBILE_NOTIFICATION_ID
        else -> NOTIFICATION_ID
    }

    /** A notice is posted only when no screen of the app shows: with one up, the page says it. */
    fun tells(appVisible: Boolean): Boolean = !appVisible

    /** Whether [kind] may be said at [nowMs] given what [state] remembers. A clock that went back is no reason for silence. */
    fun mayPost(kind: BackupAlert.Kind, state: BackupWatchState, nowMs: Long): Boolean {
        val last = state.said[kind.name] ?: return true
        return nowMs < last || nowMs - last >= SAME_KIND_GAP_MS
    }

    /** [state] after [kind] was said at [nowMs]. */
    fun posted(kind: BackupAlert.Kind, state: BackupWatchState, nowMs: Long): BackupWatchState = state.copy(said = state.said + (kind.name to nowMs))
}

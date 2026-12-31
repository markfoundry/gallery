package com.markfoundry.gallery.backup.cloud.restore

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreState
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import java.text.NumberFormat
import java.util.Locale

/** A restore notification: counts only, never a photo's name or the bucket's, so it is safe on the lock screen. [total] 0: not counted yet. */
data class RestoreNotice(val title: String, val text: String, val done: Int, val total: Int) {
    val indeterminate: Boolean get() = total <= 0
}

/** The notifications of a restore (design section 1, D): their own quiet channel, their ids, and their words. */
object RestoreNotices {
    const val CHANNEL_ID = "cloud_restore"
    const val CHANNEL_NAME = "Restore from your cloud backup"
    const val CHANNEL_DESCRIPTION = "Progress of a restore you started, and how it ended when the app is not on screen."

    /** One id each (NotificationIdsTest): the restore while it runs, and the line it leaves when it ends away from the screen. */
    const val NOTIFICATION_ID = 4128
    const val DONE_ID = 4129
    const val TITLE = "Restoring photos"
    const val STOP = "Stop"

    /** "Restoring photos: 34 of 120, 1.1 GB of 3.4 GB": every item looked at counts (restored, already here, in Trash, failed). */
    fun progress(s: RestoreState?, locale: Locale = Locale.getDefault()): RestoreNotice {
        if (s == null || s.total <= 0) return RestoreNotice(TITLE, "Getting ready", 0, 0)
        val nf = NumberFormat.getIntegerInstance(locale)
        val done = (s.total - s.left).coerceIn(0, s.total)
        val bytes = if (s.bytesTotal > 0) ", ${SizeFormat.bytes(s.bytesDone.coerceIn(0, s.bytesTotal), locale)} of ${SizeFormat.bytes(s.bytesTotal, locale)}" else ""
        return RestoreNotice(TITLE, "${nf.format(done)} of ${nf.format(s.total)}$bytes", done, s.total)
    }

    /** What a rerun shows for the moment it takes the foreground to let go of the notice a killed run left (it goes when the work ends). */
    fun paused(): RestoreNotice = RestoreNotice("Restore paused", "Paused by Android. Open ${AppInfo.NAME} to continue.", 0, 0)

    /** An end is told by a notification only when no screen of the app shows (the card says it there), and never for the user's own Stop. */
    fun endWanted(status: RestoreStatus, appVisible: Boolean): Boolean =
        !appVisible && status != RestoreStatus.STOPPED && status != RestoreStatus.GOING && status != RestoreStatus.IDLE

    /** What a restore that ended away from the screen leaves: counts, and where to go on. */
    fun end(s: RestoreState, locale: Locale = Locale.getDefault()): RestoreNotice {
        val nf = NumberFormat.getIntegerInstance(locale)
        val open = "Open ${AppInfo.NAME} to continue."
        val text = when (s.status) {
            RestoreStatus.DONE -> buildString {
                append("Restored ${nf.format(s.restored)}.")
                if (s.datesNotKept > 0) append(" The original date of ${nf.format(s.datesNotKept)} could not be kept.")
                if (s.alreadyHere > 0) append(" ${nf.format(s.alreadyHere)} ${if (s.alreadyHere == 1) "was" else "were"} already on this phone.")
                if (s.failedCount > 0) append(" ${nf.format(s.failedCount)} could not be restored.")
            }
            // Mobile data was allowed for this restore: it was the connection, not the Wi-Fi.
            RestoreStatus.PAUSED_NETWORK -> "Paused: the ${if (s.allowMetered) "connection" else "Wi-Fi"} went away. ${nf.format(s.left)} left. $open"
            RestoreStatus.PAUSED_SYSTEM -> "Paused by Android. ${nf.format(s.left)} left. $open"
            RestoreStatus.PAUSED_BACKUP -> "Paused: a backup is going. ${nf.format(s.left)} left. $open"
            RestoreStatus.CANNOT_TELL -> "Paused: this phone cannot tell now what is on it. ${nf.format(s.left)} left. $open"
            RestoreStatus.NO_ROOM -> "Stopped: this phone needs ${SizeFormat.bytes(s.needBytes, locale)} more for the next file. $open"
            RestoreStatus.REFUSED, RestoreStatus.BAD_ANSWERS -> "Stopped: your cloud cannot be used now. Open ${AppInfo.NAME} to see why."
            RestoreStatus.STOPPED, RestoreStatus.GOING, RestoreStatus.IDLE -> "${nf.format(s.restored)} of ${nf.format(s.total)} restored."
        }
        val title = when (s.status) {
            RestoreStatus.DONE -> "Restore done"
            RestoreStatus.NO_ROOM, RestoreStatus.REFUSED, RestoreStatus.BAD_ANSWERS -> "Restore stopped"
            else -> "Restore paused"
        }
        return RestoreNotice(title, text, 0, 0)
    }
}

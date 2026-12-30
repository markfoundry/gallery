package com.markfoundry.gallery.backup

import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.sealedbucket.backup.BackupProgress
import java.util.Locale

/**
 * The notification of a backup you started, and the progress line of its screen. Counts only: it never names a photo,
 * so it is safe on the lock screen. [total] 0 = not counted yet (an indeterminate bar).
 */
data class BackupNotice(val title: String, val text: String, val done: Int, val total: Int) {
    val indeterminate: Boolean get() = total <= 0
}

object BackupNotices {
    const val CHANNEL_ID = "photo_backup"
    const val CHANNEL_NAME = "Back up photos"
    const val CHANNEL_DESCRIPTION = "Progress of a backup you started. Shown only while it runs."

    /**
     * One id each, or two notices replace each other (NotificationIdsTest): People's scan is 4107, Smart search 4108, the
     * HEIC run 4123 and 4109 (its end notice), model downloads 4121 and "Copy to phone" 4122.
     */
    const val NOTIFICATION_ID = 4120
    const val TITLE = "Backing up photos"
    const val STOP = "Stop"

    fun of(p: BackupProgress?, locale: Locale = Locale.getDefault()): BackupNotice {
        if (p == null || p.total <= 0) return BackupNotice(TITLE, "Getting ready", 0, 0)
        val done = p.done.coerceIn(0, p.total)
        val nf = java.text.NumberFormat.getIntegerInstance(locale)
        val bytes = if (p.bytesTotal > 0) ", ${SizeFormat.bytes(p.bytesDone.coerceIn(0, p.bytesTotal), locale)} of ${SizeFormat.bytes(p.bytesTotal, locale)}" else ""
        return BackupNotice(TITLE, "${nf.format(done)} of ${nf.format(p.total)} files$bytes", done, p.total)
    }
}

package com.markfoundry.gallery.ui.drives

import com.markfoundry.gallery.backup.BackupNotice
import com.markfoundry.gallery.domain.SizeFormat
import java.util.Locale

/**
 * The notification of a "Copy to phone" you started (it runs as foreground work, so Android lets it go on when the app is
 * left). Counts only: it never names a photo, so it is safe on the lock screen.
 */
object DriveCopyNotices {
    const val CHANNEL_ID = "drive_copy"
    const val CHANNEL_NAME = "Copy to phone"
    const val CHANNEL_DESCRIPTION = "Progress of a copy from a drive that you started. Shown only while it runs."

    /** Own id: People's scan 4107, Smart search 4108, the HEIC run 4108 and 4109, Back up photos 4120, model downloads 4121 (NotificationIdsTest). */
    const val NOTIFICATION_ID = 4122
    const val TITLE = "Copying to this phone"
    const val STOP = "Stop"

    fun of(state: CopyState?, locale: Locale = Locale.getDefault()): BackupNotice {
        if (state == null || state.total <= 0) return BackupNotice(TITLE, "Getting ready", 0, 0)
        val done = state.done.coerceIn(0, state.total)
        return BackupNotice(TITLE, "${SizeFormat.count(done, locale)} of ${SizeFormat.count(state.total, locale)} files", done, state.total)
    }
}

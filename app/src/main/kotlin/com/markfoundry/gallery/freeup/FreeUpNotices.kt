package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.domain.SizeFormat
import java.text.NumberFormat
import java.util.Locale

/** A Free up space notification: counts only, never a photo's name or the drive's, so it is safe on the lock screen. */
data class FreeUpNotice(val title: String, val text: String, val done: Int, val total: Int) {
    val indeterminate: Boolean get() = total <= 0
}

/** The notifications of the check (design 2.2): their channel, their ids and their words. */
object FreeUpNotices {
    const val CHANNEL_ID = "free_up"
    const val CHANNEL_NAME = "Free up space"
    const val CHANNEL_DESCRIPTION = "Progress of a check of your backup copies, and when it is done."

    /** One id each (NotificationIdsTest): the check while it runs, and the line it leaves when it is done. */
    const val NOTIFICATION_ID = 4126
    const val DONE_ID = 4127
    const val TITLE = "Checking copies"
    const val DONE_TITLE = "Free up space"
    const val STOP = "Stop"

    fun progress(p: CheckProgress?, locale: Locale = Locale.getDefault()): FreeUpNotice {
        if (p == null || p.total <= 0) return FreeUpNotice(TITLE, "Getting ready", 0, 0)
        val nf = NumberFormat.getIntegerInstance(locale)
        val done = p.done.coerceIn(0, p.total)
        val bytes = if (p.bytesTotal > 0) ", ${SizeFormat.bytes(p.bytesDone.coerceIn(0, p.bytesTotal), locale)} of ${SizeFormat.bytes(p.bytesTotal, locale)}" else ""
        return FreeUpNotice(TITLE, "${nf.format(done)} of ${nf.format(p.total)}$bytes", done, p.total)
    }

    /** What a check that ended away from the screen leaves: "41 GB checked. Open <app> to finish". */
    fun done(bytes: Long, locale: Locale = Locale.getDefault()): FreeUpNotice =
        FreeUpNotice(DONE_TITLE, "${SizeFormat.bytes(bytes, locale)} checked. Open ${AppInfo.NAME} to finish", 0, 0)
}

/** The one line the Trash screen adds to its confirm when items Free up space moved there are among those to be deleted (design 4.4). */
object FreeUpTrashText {
    fun confirmLine(note: FreeUpTrashNote, locale: Locale = Locale.getDefault()): String {
        val n = NumberFormat.getIntegerInstance(locale).format(note.count)
        val where = note.destination.ifBlank { "your backup drive" }
        return if (note.count == 1) "1 of these was freed up. Its only copy is on $where." else "$n of these were freed up. Their only copy is on $where."
    }
}

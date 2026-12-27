package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.domain.SizeFormat
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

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

    /**
     * Whether a check that ended leaves [DONE_ID]: only when something is checked and no screen of the app is showing (the Free up
     * screen and the card show the result themselves; "Open <app> to finish" to someone looking at it says nothing).
     */
    fun doneWanted(verified: Int, appVisible: Boolean): Boolean = verified > 0 && !appVisible

    /** What a check that ended away from the screen leaves: "41 GB checked. Open <app> to finish". */
    fun done(bytes: Long, locale: Locale = Locale.getDefault()): FreeUpNotice =
        FreeUpNotice(DONE_TITLE, "${SizeFormat.bytes(bytes, locale)} checked. Open ${AppInfo.NAME} to finish", 0, 0)
}

/**
 * The line a permanent delete's confirm adds when items Free up space moved to Trash are among those to be deleted (design 4.4):
 * how many, when their copies were checked and against which drive, and whether that drive was looked at just now. It states a
 * past check, never that a copy is there now: a drive can be changed or lost after it was read.
 */
object FreeUpTrashText {
    fun confirmLine(note: FreeUpTrashNote, locale: Locale = Locale.getDefault(), zone: TimeZone = TimeZone.getDefault()): String {
        val nf = NumberFormat.getIntegerInstance(locale)
        val one = note.count == 1
        val drive = note.destination.ifBlank { "the drive they were backed up to" }
        val dates = DateFormat.getDateInstance(DateFormat.MEDIUM, locale).apply { timeZone = zone }
        val first = dates.format(Date(note.firstCheckedMs))
        val last = dates.format(Date(note.lastCheckedMs))
        val `when` = when {
            note.firstCheckedMs <= 0 || note.lastCheckedMs <= 0 -> ""
            first == last -> " on $first"
            else -> " between $first and $last"
        }
        val freed = if (one) "1 of these was freed up." else "${nf.format(note.count)} of these were freed up."
        val checked = if (one) "It was checked against its copy on $drive$`when`." else "They were checked against their copies on $drive$`when`."
        val now = when {
            !note.looked && note.destination.isBlank() -> listOf("The copies were not looked at now.")
            !note.looked -> listOf("${note.destination} is not connected or could not be read, so the copies were not looked at now.")
            note.notFound == 0 && note.notListed == 0 ->
                listOf(if (one) "Just now ${note.destination} listed the copy with the same size." else "Just now ${note.destination} listed every copy with the same size.")
            else -> listOfNotNull(
                if (note.notFound > 0) "Just now ${nf.format(note.notFound)} of the copies were missing on ${note.destination} or had another size." else null,
                if (note.notListed > 0) "${nf.format(note.notListed)} of the copies could not be looked at." else null,
            )
        }
        return (listOf(freed, checked) + now).joinToString(" ")
    }
}

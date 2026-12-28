package com.markfoundry.gallery.ui.dates

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.actions.DateSaveMode
import com.markfoundry.gallery.actions.DateUndoOutcome
import com.markfoundry.gallery.actions.DateWriteOutcome
import com.markfoundry.gallery.domain.DatePatterns
import com.markfoundry.gallery.domain.DateSkeleton
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** The copy of "Change date and time" (design 5.10 and 5.6), kept free of Android so it can be tested. */
internal object DateEditText {
    const val TITLE = "Change date and time"

    /** Where the new date goes (owner request 12-25), the single item's last step. */
    const val WHERE = "Save the new date"
    const val PHOTOS_ONLY = "In ${AppInfo.NAME} only"

    /** A date kept by Photos stays out of the file; a copy made in Photos later (folder copy, edit, rotate, Vault) carries it. */
    const val PHOTOS_ONLY_LINE = "The file is not changed. Copies you make in ${AppInfo.NAME} take this date."
    const val WRITE_FILE = "Write to the file"
    const val WRITE_FILE_LINE = "The date goes into the file, same name and folder, so other apps see it too. Undo puts the old one back."
    const val COPY = "Save a copy with this date"
    const val COPY_LINE = "A new copy next to the original carries the date. The original is not changed."
    const val WRITE_NEEDS_LOCATION = "To write to the file, allow ${AppInfo.NAME} to read photo locations. Without it the location in the file would be lost."
    const val RESET = "Reset to original"
    const val EDIT = "Edit"
    const val EDIT_LABEL = "Edit date and time"
    const val MENU = "Edit date and time..."
    const val SET_ALL = "Set all"
    const val SHIFT = "Shift by"
    const val SHIFT_ACTION = "Shift"
    const val EARLIER = "Earlier"
    const val LATER = "Later"
    const val DAYS = "Days"
    const val HOURS = "Hours"
    const val NEXT = "Next"
    const val SAVE = "Save"
    const val BACK = "Back"
    const val CANCEL = "Cancel"
    const val UNDO = "Undo"
    const val TO_DIAL = "Switch to the clock"
    const val TO_KEYBOARD = "Switch to typing the time"

    fun setAllLine(count: Int) = "Set all $count items to this date and time. You pick it next."

    /** The Undo snackbar after a date was set or shifted. */
    fun changed(count: Int, skipped: Int): String {
        val done = when (count) {
            0 -> "Nothing changed"
            1 -> "Date changed"
            else -> "Changed the date of $count items"
        }
        return when (skipped) {
            0 -> done
            1 -> "$done. 1 item was left as it was"
            else -> "$done. $skipped items were left as they were"
        }
    }

    /** The Undo snackbar after "Reset to original". */
    fun reset(count: Int): String = when (count) {
        0 -> "Nothing changed"
        1 -> "Back to the original date"
        else -> "$count items back to their original date"
    }

    /** Under the shift fields: what happens to the first item, "24 Dec 2026, 18:42 becomes 26 Dec 2026, 20:42". */
    fun preview(fromMs: Long, toMs: Long, zone: ZoneId, locale: Locale, is24Hour: Boolean): String =
        "${at(fromMs, zone, locale, is24Hour)} becomes ${at(toMs, zone, locale, is24Hour)}"

    /** Why the shift cannot run: no item it could move, or the first one would land before 1970 or in the future. */
    fun shiftBlocked(anyDated: Boolean, tooEarly: Boolean = false): String = when {
        !anyDated -> "These items have no date to shift"
        tooEarly -> "The new date would be before 1970"
        else -> "The new date would be in the future"
    }

    /** While the dates the camera recorded are read first (review 1225b, P2 5): "Reading dates, 120 of 900". */
    fun reading(done: Int, total: Int): String = "Reading dates, $done of $total"

    /** Digits only, at most [max] of them (the sign is the Earlier or Later choice). */
    fun digits(text: String, max: Int): String = text.filter { it in '0'..'9' }.take(max)

    /** The new date at the top of the single item's last step: "24 Dec 2026, 18:42". */
    fun at(ms: Long, zone: ZoneId, locale: Locale, is24Hour: Boolean): String =
        Instant.ofEpochMilli(ms).atZone(zone).let {
            "${DatePatterns.formatter(DateSkeleton.DAY_MONTH_YEAR, locale).format(it)}, ${DatePatterns.clock(is24Hour, locale).format(it)}"
        }

    /** Under "Write to the file" when [count] of [total] items keep no date in their file here ([DateFileRules]). */
    fun libraryOnly(count: Int, total: Int): String? = when {
        count == 0 -> null
        total == 1 -> "This type of file (HEIC, AVIF, GIF or video) keeps its own date. Only Android's library gets the new one."
        else -> "$count of them are HEIC, AVIF, GIF or videos: only Android's library gets their date."
    }

    fun writingTitle(mode: DateSaveMode): String = if (mode == DateSaveMode.COPY) "Saving copies" else "Writing dates"

    /** The progress line while a selection is written: "120 of 900". */
    fun writing(done: Int, total: Int): String = "$done of $total"

    /**
     * The snackbar after "Write to the file" or "Save a copy with this date". [guesses]: items whose new date was only
     * shifted from an estimate, so a guess never becomes a capture date in a file: kept in Photos only when writing,
     * not copied when copying (the original keeps its date).
     */
    fun written(o: DateWriteOutcome, guesses: Int = 0): String {
        val copy = o.mode == DateSaveMode.COPY
        val refused = o.declined + o.couldNotAsk
        if (o.total == 1 && guesses == 0) {
            return when {
                o.copies.isNotEmpty() -> "Saved a copy with this date"
                o.libraryOnly == 1 -> "Date saved in Android's library. This type of file keeps its own"
                o.written.isNotEmpty() -> "Date written to the file"
                o.kept.isNotEmpty() -> "Android would not take this date, so it is saved in ${AppInfo.NAME} only"
                o.declined > 0 -> "Not allowed. Nothing changed"
                o.couldNotAsk > 0 -> "Could not ask for access. Nothing changed"
                o.stopped -> "Stopped. Nothing changed"
                copy -> "Could not save a copy. Nothing changed"
                else -> "Could not write the date. The file is as it was"
            }
        }
        val done = if (copy) o.copies.size else o.written.size
        val parts = ArrayList<String>()
        parts += when {
            done == 0 -> if (copy) "No copies saved" else "Nothing written"
            copy -> if (done == 1) "Saved 1 copy with this date" else "Saved $done copies with this date"
            else -> if (done == 1) "Wrote the date of 1 item" else "Wrote the date of $done items"
        }
        if (!copy && o.libraryOnly > 0) parts += "${o.libraryOnly} only in Android's library"
        val photos = o.kept.size + if (copy) 0 else guesses
        if (photos > 0) parts += "$photos kept in ${AppInfo.NAME} only"
        if (copy && guesses > 0) parts += "$guesses not copied, their date is only an estimate"
        if (o.failed > 0) parts += "${o.failed} could not be ${if (copy) "copied" else "written"}"
        if (o.declined > 0) parts += "${o.declined} not allowed"
        if (o.couldNotAsk > 0) parts += "${o.couldNotAsk} could not be asked for"
        if (o.stopped) {
            val left = o.total - (done + o.kept.size + o.failed + refused)
            parts += if (left == 1) "Stopped, 1 item left as it was" else "Stopped, $left items left as they were"
        }
        return parts.joinToString(". ")
    }

    /** The snackbar after Undo of a date write. */
    fun undone(o: DateUndoOutcome): String {
        val parts = ArrayList<String>()
        if (o.restored > 0) parts += if (o.restored == 1) "Date put back" else "Put back the date of ${o.restored} items"
        if (o.copies.isNotEmpty()) parts += if (o.copies.size == 1) "Copy moved to Trash" else "${o.copies.size} copies moved to Trash"
        if (o.failed > 0) parts += if (o.failed == 1) "1 item could not be put back" else "${o.failed} items could not be put back"
        return parts.joinToString(". ").ifEmpty { "Dates put back" }
    }
}

package com.markfoundry.gallery.ui.dates

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The copy of "Change date and time" (design 5.10 and 5.6), kept free of Android so it can be tested. */
internal object DateEditText {
    const val TITLE = "Change date and time"
    /** A set date stays out of the file; a copy made in Photos later (folder copy, edit, rotate, Vault) carries it. */
    const val FILE_UNCHANGED = "Saved in Photos only. The file is not changed, but copies you make in Photos take this date."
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
    fun preview(fromMs: Long, toMs: Long, zone: ZoneId, locale: Locale, is24Hour: Boolean): String {
        val f = DateTimeFormatter.ofPattern("d MMM yyyy, ${if (is24Hour) "HH:mm" else "h:mm a"}", locale)
        return "${f.format(Instant.ofEpochMilli(fromMs).atZone(zone))} becomes ${f.format(Instant.ofEpochMilli(toMs).atZone(zone))}"
    }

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
}

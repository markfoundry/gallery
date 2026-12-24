package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.DateResolver
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The arithmetic of "Change date and time" (design 5.10 and the selection's "Edit date and time..."), in the phone's
 * zone. Material's DatePicker counts days as UTC midnights; [pickerDay] and [compose] convert between that and a
 * local date and time. Results are checked with [DateResolver.settable] (after 1970, at most a day ahead).
 */
object DateEdits {
    private const val DAY_MS = 86_400_000L
    private const val MINUTE_MS = 60_000L

    /** The first day the picker offers, 2 January 1970 (UTC day 1): a time on it is after 1970 in every zone. */
    const val FIRST_DAY_MS = DAY_MS

    /** What one change will do: the new date of each item, and how many items it leaves as they are. */
    data class Plan(val dates: List<Pair<MediaItem, Long>>, val skipped: Int)

    /** The picker's selection for [ms]: its local day in [zone], as a UTC midnight. */
    fun pickerDay(ms: Long, zone: ZoneId): Long = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay() * DAY_MS

    /** The day a picker selection names. */
    fun dayOf(pickerMs: Long): LocalDate = LocalDate.ofEpochDay(Math.floorDiv(pickerMs, DAY_MS))

    /** The local hour and minute of [ms] in [zone], for the time picker. */
    fun clock(ms: Long, zone: ZoneId): Pair<Int, Int> = Instant.ofEpochMilli(ms).atZone(zone).let { it.hour to it.minute }

    /**
     * The picker's day at [hour]:[minute] in [zone], keeping the seconds and milliseconds of [keepFrom] (so changing a
     * date keeps a burst in order). A time in a daylight-saving gap moves forward by the gap; one in the autumn overlap
     * takes the earlier offset (java.time's rules).
     */
    fun compose(pickerMs: Long, hour: Int, minute: Int, keepFrom: Long, zone: ZoneId): Long {
        val seconds = if (keepFrom > 0) Math.floorMod(keepFrom, MINUTE_MS) else 0L
        return dayOf(pickerMs).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli() + seconds
    }

    /**
     * [days] by the local calendar (a photo at 10:00 stays at 10:00 across a daylight-saving change), then [hours] of
     * exact time (a clock that was an hour off is off by exactly an hour).
     */
    fun shift(ms: Long, days: Int, hours: Int, zone: ZoneId): Long =
        Instant.ofEpochMilli(ms).atZone(zone).plusDays(days.toLong()).toInstant().plus(Duration.ofHours(hours.toLong())).toEpochMilli()

    fun isSelectableDay(pickerMs: Long, nowMs: Long, zone: ZoneId): Boolean = pickerMs in FIRST_DAY_MS..pickerDay(nowMs, zone)

    /** The picker's years: 1970 to this year. */
    fun years(nowMs: Long, zone: ZoneId): IntRange = 1970..Instant.ofEpochMilli(nowMs).atZone(zone).year

    /** Every item to the picked day and time (each keeping its own seconds). */
    fun setAll(items: List<MediaItem>, pickerMs: Long, hour: Int, minute: Int, nowMs: Long, zone: ZoneId): Plan =
        plan(items, nowMs) { compose(pickerMs, hour, minute, it.takenMs, zone) }

    /** Every dated item moved by [days] and [hours]; items with no date are left as they are. */
    fun shiftAll(items: List<MediaItem>, days: Int, hours: Int, nowMs: Long, zone: ZoneId): Plan {
        if (days == 0 && hours == 0) return Plan(emptyList(), 0)
        return plan(items, nowMs) { item ->
            if (item.takenMs <= 0 || item.dateSource == DateSource.UNKNOWN) null else shift(item.takenMs, days, hours, zone)
        }
    }

    private inline fun plan(items: List<MediaItem>, nowMs: Long, next: (MediaItem) -> Long?): Plan {
        val out = ArrayList<Pair<MediaItem, Long>>(items.size)
        var skipped = 0
        for (item in items) {
            val ms = next(item)
            if (ms != null && DateResolver.settable(ms, nowMs)) out += item to ms else skipped++
        }
        return Plan(out, skipped)
    }
}

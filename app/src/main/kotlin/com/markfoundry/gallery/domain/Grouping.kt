package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.HeaderStyle
import com.markfoundry.gallery.settings.SortKey
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** One line of the timeline grid: a section header, a single tile, or the screen's own content above the first section. */
sealed interface Row {
    /** Unique within one list: headers use strings, tiles the media id. */
    val key: Any

    /**
     * [first] is the index in the item list of the section's first item, [count] how many items follow. [day] is the
     * epoch day of the first item ([UNKNOWN_DAY] for the undated section) and [granularity] what the section spans.
     */
    data class Header(
        override val key: String,
        val label: String,
        val first: Int = 0,
        val count: Int = 0,
        val day: Long = UNKNOWN_DAY,
        val granularity: Granularity = Granularity.DAY,
    ) : Row {
        /** Indices of this section's items in the list it was built from. */
        val range: IntRange get() = first until first + count
    }

    data class Tile(val item: MediaItem) : Row {
        override val key: Any get() = item.id
    }

    /** The grid's `topContent` (memory strip, banners): a full-width line before everything else. */
    data object Top : Row {
        override val key: Any get() = "top-content"
    }

    companion object {
        const val UNKNOWN_DAY = Long.MIN_VALUE
    }
}

object Grouping {
    /** The date a list sorted by [key] is ordered by, in epoch ms, or null when the sort is not by a date. */
    fun dateOf(key: SortKey): ((MediaItem) -> Long)? = when (key) {
        SortKey.TAKEN -> { item -> item.takenMs }
        SortKey.ADDED -> { item -> item.addedSec * 1000 }
        SortKey.MODIFIED -> { item -> item.modifiedSec * 1000 }
        SortKey.NAME, SortKey.SIZE -> null
    }

    /**
     * Section headers for a list already sorted by [date] (either direction). Items with no usable date
     * (0 or less) share one "Unknown date" section. Keys are unique even for an unsorted list, so the
     * grid never sees a duplicate key. Day headers say "Today" and "Yesterday" and drop the current year.
     *
     * Labels are formatted only once per section, which keeps this fast for 50,000 items.
     */
    fun rows(
        items: List<MediaItem>,
        granularity: Granularity,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        nowMs: Long = System.currentTimeMillis(),
        date: (MediaItem) -> Long = { it.takenMs },
    ): List<Row> {
        if (items.isEmpty()) return emptyList()
        val rules = zone.rules
        val fixedOffset = if (rules.isFixedOffset) rules.getOffset(Instant.EPOCH).totalSeconds else null
        val today = epochDay(nowMs, fixedOffset ?: rules.getOffset(Instant.ofEpochMilli(nowMs)).totalSeconds)
        val labels = Labels(locale, LocalDate.ofEpochDay(today).year, today)

        val out = ArrayList<Row>(items.size + items.size / 16 + 1)
        val seen = HashSet<String>()
        var group = Long.MIN_VALUE
        var headerAt = -1
        var first = 0
        var lastDay = Long.MIN_VALUE
        var lastDayGroup = 0L

        fun close(end: Int) {
            if (headerAt < 0) return
            val h = out[headerAt] as Row.Header
            out[headerAt] = h.copy(first = first, count = end - first)
        }

        for ((index, item) in items.withIndex()) {
            val ms = date(item)
            val day: Long
            val g: Long
            if (ms <= 0) {
                day = UNKNOWN
                g = UNKNOWN
            } else {
                day = epochDay(ms, fixedOffset ?: rules.getOffset(Instant.ofEpochMilli(ms)).totalSeconds)
                if (day != lastDay) {
                    lastDay = day
                    lastDayGroup = groupOf(day, granularity)
                }
                g = lastDayGroup
            }
            if (g != group) {
                close(index)
                group = g
                first = index
                var key = if (g == UNKNOWN) "hunknown" else "h$g"
                // Only an unsorted list repeats a section; keep the key unique so the grid stays valid.
                if (!seen.add(key)) {
                    var n = 2
                    while (!seen.add("$key#$n")) n++
                    key = "$key#$n"
                }
                headerAt = out.size
                out += if (g == UNKNOWN) {
                    Row.Header(key, UNKNOWN_LABEL, granularity = granularity)
                } else {
                    Row.Header(key, labels.label(day, granularity), day = day, granularity = granularity)
                }
            }
            out += Row.Tile(item)
        }
        close(items.size)
        return out
    }

    const val UNKNOWN_LABEL = "Unknown date"

    /**
     * True when [items] run in one direction by [date] (sorting puts undated items, 0, at one end).
     * Headers only make sense then: an unordered list would repeat its sections.
     */
    fun isOrderedBy(items: List<MediaItem>, date: (MediaItem) -> Long): Boolean {
        var up = false
        var down = false
        for (i in 1 until items.size) {
            val c = date(items[i]).compareTo(date(items[i - 1]))
            if (c > 0) up = true else if (c < 0) down = true
            if (up && down) return false
        }
        return true
    }

    private const val UNKNOWN = Long.MAX_VALUE

    private fun epochDay(ms: Long, offsetSec: Int): Long = Math.floorDiv(Math.floorDiv(ms, 1000L) + offsetSec, 86_400L)

    private fun groupOf(day: Long, granularity: Granularity): Long = when (granularity) {
        Granularity.DAY -> day
        Granularity.MONTH -> LocalDate.ofEpochDay(day).let { it.year * 12L + it.monthValue - 1 }
        Granularity.YEAR -> LocalDate.ofEpochDay(day).year.toLong()
    }

    private class Labels(locale: Locale, private val currentYear: Int, private val today: Long) {
        private val day = DatePatterns.formatter(DateSkeleton.WEEKDAY_DAY_MONTH, locale)
        private val dayYear = DatePatterns.formatter(DateSkeleton.WEEKDAY_DAY_MONTH_YEAR, locale)
        private val month = DatePatterns.formatter(DateSkeleton.MONTH_YEAR_LONG, locale)

        fun label(epochDay: Long, granularity: Granularity): String {
            val d = LocalDate.ofEpochDay(epochDay)
            return when (granularity) {
                Granularity.DAY -> when (epochDay) {
                    today -> "Today"
                    today - 1 -> "Yesterday"
                    else -> d.format(if (d.year == currentYear) day else dayYear)
                }
                Granularity.MONTH -> d.format(month)
                Granularity.YEAR -> d.year.toString()
            }
        }
    }
}

/** "1,212 photos, 9 videos", "1 photo", "3 videos": the counts on LARGE headers and in a selection's details. */
fun mediaSummary(photos: Int, videos: Int, numbers: java.text.NumberFormat = java.text.NumberFormat.getIntegerInstance()): String {
    val p = "${numbers.format(photos)} ${if (photos == 1) "photo" else "photos"}"
    val v = "${numbers.format(videos)} ${if (videos == 1) "video" else "videos"}"
    return when {
        videos == 0 -> p
        photos == 0 -> v
        else -> "$p, $v"
    }
}

/**
 * What a section header says in one header style: a one-line [title] and an optional [subtitle] (or count). DOT
 * headers also carry what TalkBack says ([spoken], the full date and count) and whether the section is today ([now]:
 * the one live signal dot, DESIGN-DOT 4).
 */
data class HeaderText(val title: String, val subtitle: String?, val spoken: String? = null, val now: Boolean = false)

/**
 * The words on section headers for each style of design section 3, and on a Magazine lead photo. Built once per
 * row list (it fixes "today"); every call formats one visible header, so it costs nothing at 50,000 items.
 * STANDARD: "Today" + "Thu, 24 Dec" (the full date only under a relative title). COMPACT: "24 Dec 2026" + the count.
 * LARGE: "December" (this year) or the standard title, + "212 photos, 9 videos". OVERLINE: the standard title in capitals.
 * DOT (DESIGN-DOT 4): "24 DEC" (other years "24 DEC 25") + "TODAY / 14" or "WED / 31"; months "DEC 2026", years
 * "2026", each with the count; spoken in full ("Thursday, 24 December 2026, 14 items").
 */
class SectionText(
    private val locale: Locale = Locale.getDefault(),
    private val zone: ZoneId = ZoneId.systemDefault(),
    nowMs: Long = System.currentTimeMillis(),
) {
    private val todayDate = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    private val today = todayDate.toEpochDay()
    private val year = todayDate.year
    private val dayShort = DatePatterns.formatter(DateSkeleton.WEEKDAY_DAY_MONTH, locale)
    private val dayShortYear = DatePatterns.formatter(DateSkeleton.WEEKDAY_DAY_MONTH_YEAR, locale)
    private val dayCompact = DatePatterns.formatter(DateSkeleton.DAY_MONTH_YEAR, locale)
    private val monthName = DatePatterns.formatter(DateSkeleton.MONTH_LONG, locale)
    private val monthYear = DatePatterns.formatter(DateSkeleton.MONTH_YEAR_LONG, locale)
    private val dayLong = DatePatterns.formatter(DateSkeleton.WEEKDAY_DAY_MONTH_LONG, locale)
    private val dayLongYear = DatePatterns.formatter(DateSkeleton.WEEKDAY_DAY_MONTH_YEAR_LONG, locale)
    private val numbers = java.text.NumberFormat.getIntegerInstance(locale)
    private val dotDay = DatePatterns.formatter(DateSkeleton.DAY_MONTH, locale)
    private val dotDayYear = DatePatterns.formatter(DateSkeleton.DAY_MONTH_SHORT_YEAR, locale)
    private val dotMonth = DatePatterns.formatter(DateSkeleton.MONTH_YEAR, locale)
    private val weekday = DatePatterns.formatter(DateSkeleton.WEEKDAY, locale)
    private val spokenDay = DatePatterns.formatter(DateSkeleton.WEEKDAY_DAY_MONTH_YEAR_LONG, locale)
    private val spokenMonth = DatePatterns.formatter(DateSkeleton.MONTH_YEAR_LONG, locale)

    /** [videos] of the section's [Row.Header.count] items are videos (only LARGE uses it). */
    fun header(h: Row.Header, style: HeaderStyle, videos: Int = 0): HeaderText {
        if (h.day == Row.UNKNOWN_DAY) {
            return when (style) {
                HeaderStyle.STANDARD -> HeaderText(h.label, null)
                HeaderStyle.COMPACT -> HeaderText(h.label, numbers.format(h.count))
                HeaderStyle.LARGE -> HeaderText(h.label, summary(h.count - videos, videos))
                HeaderStyle.OVERLINE -> HeaderText(h.label.uppercase(locale), null)
                HeaderStyle.DOT -> HeaderText(h.label.uppercase(locale), numbers.format(h.count), "${h.label}, ${items(h.count)}")
            }
        }
        val d = LocalDate.ofEpochDay(h.day)
        return when (style) {
            HeaderStyle.STANDARD -> HeaderText(h.label, if (h.granularity == Granularity.DAY && isRelative(h.day)) short(d) else null)
            HeaderStyle.COMPACT -> HeaderText(
                when (h.granularity) {
                    Granularity.DAY -> d.format(dayCompact)
                    Granularity.MONTH -> d.format(monthYear)
                    Granularity.YEAR -> d.year.toString()
                },
                numbers.format(h.count),
            )
            HeaderStyle.LARGE -> HeaderText(
                if (h.granularity == Granularity.MONTH) d.format(if (d.year == year) monthName else monthYear) else h.label,
                summary(h.count - videos, videos),
            )
            HeaderStyle.OVERLINE -> HeaderText(h.label.uppercase(locale), null)
            HeaderStyle.DOT -> dot(h, d)
        }
    }

    private fun dot(h: Row.Header, d: LocalDate): HeaderText {
        val count = numbers.format(h.count)
        return when (h.granularity) {
            Granularity.DAY -> {
                val now = h.day == today
                val title = d.format(if (d.year == year) dotDay else dotDayYear).replace(".", "").uppercase(locale)
                val day = if (now) "TODAY" else d.format(weekday).replace(".", "").uppercase(locale)
                val spoken = (if (now) "Today, " else "") + "${d.format(spokenDay)}, ${items(h.count)}"
                HeaderText(title, "$day / $count", spoken, now)
            }
            // The signal dot marks today only (DESIGN-DOT 4), so months and years never get it.
            Granularity.MONTH -> HeaderText(d.format(dotMonth).replace(".", "").uppercase(locale), count, "${d.format(spokenMonth)}, ${items(h.count)}")
            Granularity.YEAR -> HeaderText(d.year.toString(), count, "${d.year}, ${items(h.count)}")
        }
    }

    private fun items(n: Int) = if (n == 1) "1 item" else "${numbers.format(n)} items"

    /** The day written on a Magazine lead photo taken at [ms]: "Thursday, 24 December" (with the year when not this year). */
    fun lead(ms: Long): String {
        if (ms <= 0) return Grouping.UNKNOWN_LABEL
        val d = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        return d.format(if (d.year == year) dayLong else dayLongYear)
    }

    /** "212 photos, 9 videos", "1 photo", "3 videos". */
    fun summary(photos: Int, videos: Int): String = mediaSummary(photos, videos, numbers)

    private fun isRelative(day: Long) = day == today || day == today - 1

    private fun short(d: LocalDate): String = d.format(if (d.year == year) dayShort else dayShortYear)
}

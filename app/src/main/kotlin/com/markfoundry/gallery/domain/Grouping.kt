package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.SortKey
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One line of the timeline grid: a section header or a single tile. */
sealed interface Row {
    /** Unique within one list: headers use strings, tiles the media id. */
    val key: Any

    /** [first] is the index in the item list of the section's first item, [count] how many items follow. */
    data class Header(override val key: String, val label: String, val first: Int = 0, val count: Int = 0) : Row {
        /** Indices of this section's items in the list it was built from. */
        val range: IntRange get() = first until first + count
    }

    data class Tile(val item: MediaItem) : Row {
        override val key: Any get() = item.id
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
                out += Row.Header(key, if (g == UNKNOWN) UNKNOWN_LABEL else labels.label(day, granularity))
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
        private val day = DateTimeFormatter.ofPattern("EEE, d MMM", locale)
        private val dayYear = DateTimeFormatter.ofPattern("EEE, d MMM yyyy", locale)
        private val month = DateTimeFormatter.ofPattern("MMMM yyyy", locale)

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

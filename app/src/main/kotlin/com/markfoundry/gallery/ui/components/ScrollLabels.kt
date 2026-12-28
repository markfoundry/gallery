package com.markfoundry.gallery.ui.components

import androidx.collection.IntList
import androidx.collection.MutableIntList
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.DatePatterns
import com.markfoundry.gallery.domain.DateSkeleton
import com.markfoundry.gallery.domain.Grouping
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.SortKey
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** A label on the scroller track at [fraction] of the scroll range. */
data class TrackMark(val fraction: Float, val label: String)

/**
 * What the fast scroller says for an item, following the sort (design 5.5): "Dec 2026" for date sorts ("2026" when
 * the headers are by year), the first letter for names, the size for sizes.
 */
class ScrollLabels(private val locale: Locale = Locale.getDefault(), private val zone: ZoneId = ZoneId.systemDefault()) {
    private val month = DatePatterns.formatter(DateSkeleton.MONTH_YEAR, locale)
    private val monthLong = DatePatterns.formatter(DateSkeleton.MONTH_YEAR_LONG, locale)

    fun bubble(item: MediaItem, sort: SortKey, grouping: Granularity = Granularity.DAY): String {
        val date = Grouping.dateOf(sort) ?: return if (sort == SortKey.NAME) initial(item.name) else formatSize(item.sizeBytes, locale)
        val ms = date(item)
        return when {
            ms <= 0 -> UNKNOWN
            grouping == Granularity.YEAR -> Instant.ofEpochMilli(ms).atZone(zone).year.toString()
            else -> Instant.ofEpochMilli(ms).atZone(zone).format(month)
        }
    }

    /** The month an item is in, spelt out for TalkBack ("December 2026"); null for non-date sorts. */
    fun spokenMonth(item: MediaItem, sort: SortKey): String? {
        val date = Grouping.dateOf(sort) ?: return null
        val ms = date(item)
        return if (ms <= 0) UNKNOWN else Instant.ofEpochMilli(ms).atZone(zone).format(monthLong)
    }

    /**
     * The first item of the month (the year for YEAR [grouping]) that holds item [index], so releasing the scroller
     * lands on the start of the period its bubble showed. Non-date sorts land on the item itself. The period's bounds
     * are worked out once, so walking back over a year of items only compares numbers.
     */
    fun periodStart(items: List<MediaItem>, sort: SortKey, index: Int, grouping: Granularity): Int {
        val date = Grouping.dateOf(sort) ?: return index
        if (index !in items.indices) return index.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        val range = period(date(items[index]), grouping)
        var i = index
        while (i > 0 && date(items[i - 1]) in range) i--
        return i
    }

    /**
     * The last item, in list order, of the month (or year) that holds item [index]: where a bottom-up grid's scroller
     * lands, with that row at the bottom. Non-date sorts land on the item itself.
     */
    fun periodEnd(items: List<MediaItem>, sort: SortKey, index: Int, grouping: Granularity): Int {
        val date = Grouping.dateOf(sort) ?: return index
        if (index !in items.indices) return index.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        val range = period(date(items[index]), grouping)
        var i = index
        while (i < items.lastIndex && date(items[i + 1]) in range) i++
        return i
    }

    /** The bounds of the month (the year for YEAR) holding [ms]; undated items share one period. */
    private fun period(ms: Long, grouping: Granularity): LongRange {
        if (ms <= 0) return Long.MIN_VALUE..0L
        val day = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val first = if (grouping == Granularity.YEAR) day.withDayOfYear(1) else day.withDayOfMonth(1)
        val next = if (grouping == Granularity.YEAR) first.plusYears(1) else first.plusMonths(1)
        return first.atStartOfDay(zone).toInstant().toEpochMilli() until next.atStartOfDay(zone).toInstant().toEpochMilli()
    }

    /**
     * Index of the first item of every month, in list order (undated items count as one month). The scroller's
     * accessibility node steps through these. Empty for non-date sorts. One pass, comparing against month bounds.
     */
    fun monthStarts(items: List<MediaItem>, sort: SortKey): IntList {
        val out = MutableIntList()
        val date = Grouping.dateOf(sort) ?: return out
        var start = Long.MAX_VALUE
        var end = Long.MIN_VALUE
        var undated = false
        for (i in items.indices) {
            val ms = date(items[i])
            if (ms <= 0) {
                if (!undated) out.add(i)
                undated = true
                start = Long.MAX_VALUE
                end = Long.MIN_VALUE
                continue
            }
            undated = false
            if (ms in start until end) continue
            val d = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().withDayOfMonth(1)
            start = d.atStartOfDay(zone).toInstant().toEpochMilli()
            end = d.plusMonths(1).atStartOfDay(zone).toInstant().toEpochMilli()
            out.add(i)
        }
        return out
    }

    /**
     * Year labels along the scroller track while dragging: the fraction of the scroll range where each
     * year starts, dropping any closer than [minGap] to the one kept before it. Empty for non-date sorts.
     * Years are found by comparing against the current year's bounds, so 50,000 items cost one pass. [probePx] is how
     * far below the view's top the bubble reads (0, or the view's height for a bottom-up grid), so a mark sits where
     * the bubble turns to its year.
     */
    fun yearMarks(items: List<MediaItem>, sort: SortKey, geometry: GridGeometry, viewport: Int, minGap: Float, probePx: Int = 0): List<TrackMark> {
        val date = Grouping.dateOf(sort) ?: return emptyList()
        val max = geometry.maxScroll(viewport)
        if (max <= 0 || items.isEmpty() || geometry.rowCount == 0) return emptyList()
        val out = ArrayList<TrackMark>()
        var start = Long.MAX_VALUE
        var end = Long.MIN_VALUE
        var lastKept = 0f
        for (i in items.indices) {
            val ms = date(items[i])
            if (ms <= 0 || ms in start until end) continue
            val year = Instant.ofEpochMilli(ms).atZone(zone).year
            start = LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
            end = LocalDate.of(year + 1, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
            val f = ((geometry.topOf(geometry.rowOfItem(i)) - probePx).toFloat() / max).coerceIn(0f, 1f)
            if (out.isEmpty() || f - lastKept >= minGap) {
                out += TrackMark(f, year.toString())
                lastKept = f
            }
        }
        return out
    }

    companion object {
        const val UNKNOWN = Grouping.UNKNOWN_LABEL

        /** "A" for "apple.jpg", "#" for names that start with a digit or a symbol. */
        fun initial(name: String): String {
            val c = name.firstOrNull { !it.isWhitespace() } ?: return "#"
            return if (c.isLetter()) c.uppercaseChar().toString() else "#"
        }

        fun formatSize(bytes: Long, locale: Locale = Locale.getDefault()): String {
            val b = bytes.coerceAtLeast(0)
            return when {
                b < 1_000 -> "$b B"
                b < 999_500 -> "${(b + 500) / 1_000} KB"
                b < 999_950_000 -> String.format(locale, "%.1f MB", b / 1_000_000.0)
                else -> String.format(locale, "%.1f GB", b / 1_000_000_000.0)
            }
        }
    }
}

package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Grouping
import com.markfoundry.gallery.settings.SortKey
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A label on the scroller track at [fraction] of the scroll range. */
data class TrackMark(val fraction: Float, val label: String)

/**
 * What the fast scroller bubble and the floating chip say for an item, following the sort:
 * a month for date sorts ("December 2026"), the first letter for names, the size for sizes.
 */
class ScrollLabels(private val locale: Locale = Locale.getDefault(), private val zone: ZoneId = ZoneId.systemDefault()) {
    private val month = DateTimeFormatter.ofPattern("MMMM yyyy", locale)
    private val day = DateTimeFormatter.ofPattern("d MMMM yyyy", locale)

    fun bubble(item: MediaItem, sort: SortKey): String {
        val date = Grouping.dateOf(sort)
        return when {
            date != null -> date(item).let { ms -> if (ms <= 0) UNKNOWN else Instant.ofEpochMilli(ms).atZone(zone).format(month) }
            sort == SortKey.NAME -> initial(item.name)
            else -> formatSize(item.sizeBytes, locale)
        }
    }

    /** Day precision for the chip shown while scrolling; null when the list is not sorted by a date. */
    fun chip(item: MediaItem, sort: SortKey): String? {
        val date = Grouping.dateOf(sort) ?: return null
        val ms = date(item)
        return if (ms <= 0) UNKNOWN else Instant.ofEpochMilli(ms).atZone(zone).format(day)
    }

    /**
     * Year labels along the scroller track while dragging: the fraction of the scroll range where each
     * year starts, dropping any closer than [minGap] to the one kept before it. Empty for non-date sorts.
     * Years are found by comparing against the current year's bounds, so 50,000 items cost one pass.
     */
    fun yearMarks(items: List<MediaItem>, sort: SortKey, geometry: GridGeometry, viewport: Int, minGap: Float): List<TrackMark> {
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
            val f = (geometry.topOf(geometry.rowOfItem(i)).toFloat() / max).coerceIn(0f, 1f)
            if (out.isEmpty() || f - lastKept >= minGap) {
                out += TrackMark(f, year.toString())
                lastKept = f
            }
        }
        return out
    }

    companion object {
        const val UNKNOWN = "Unknown date"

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

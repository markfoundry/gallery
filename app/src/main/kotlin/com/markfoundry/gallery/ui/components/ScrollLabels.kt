package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Grouping
import com.markfoundry.gallery.settings.SortKey
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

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

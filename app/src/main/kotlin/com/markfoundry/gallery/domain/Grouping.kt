package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.Granularity
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One line of the timeline grid: a section header or a single tile. */
sealed interface Row {
    val key: String

    data class Header(override val key: String, val label: String) : Row

    data class Tile(val item: MediaItem) : Row {
        override val key: String get() = "t${item.id}"
    }
}

object Grouping {
    /** [items] must already be sorted newest first. Items with no usable date go last under "Unknown date". */
    fun rows(
        items: List<MediaItem>,
        granularity: Granularity,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        nowMs: Long = System.currentTimeMillis(),
    ): List<Row> {
        val currentYear = Instant.ofEpochMilli(nowMs).atZone(zone).year
        val day = DateTimeFormatter.ofPattern("EEE, d MMM", locale)
        val dayYear = DateTimeFormatter.ofPattern("EEE, d MMM yyyy", locale)
        val month = DateTimeFormatter.ofPattern("MMMM yyyy", locale)
        val year = DateTimeFormatter.ofPattern("yyyy", locale)

        val out = ArrayList<Row>(items.size + items.size / 20)
        var lastKey: String? = null
        for (item in items) {
            val key: String
            val label: String
            if (item.takenMs <= 0) {
                key = "unknown"
                label = "Unknown date"
            } else {
                val z = Instant.ofEpochMilli(item.takenMs).atZone(zone)
                when (granularity) {
                    Granularity.DAY -> {
                        key = "d${z.toLocalDate()}"
                        label = z.format(if (z.year == currentYear) day else dayYear)
                    }
                    Granularity.MONTH -> {
                        key = "m${z.year}-${z.monthValue}"
                        label = z.format(month)
                    }
                    Granularity.YEAR -> {
                        key = "y${z.year}"
                        label = z.format(year)
                    }
                }
            }
            if (key != lastKey) {
                out += Row.Header("h$key", label)
                lastKey = key
            }
            out += Row.Tile(item)
        }
        return out
    }
}

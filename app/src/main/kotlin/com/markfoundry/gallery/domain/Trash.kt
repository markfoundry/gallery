package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import java.util.Locale
import kotlin.math.ceil

object Trash {
    private const val DAY_MS = 86_400_000L

    /** Whole days until the system deletes the item for good (rounded up), 0 when due; null when unknown. */
    fun daysLeft(expiresSec: Long, nowMs: Long): Int? {
        if (expiresSec <= 0) return null
        val left = expiresSec * 1000 - nowMs
        return if (left <= 0) 0 else ceil(left / DAY_MS.toDouble()).toInt()
    }

    /** "Today", "1 day", "12 days"; null when unknown. */
    fun label(daysLeft: Int?): String? = when {
        daysLeft == null -> null
        daysLeft <= 0 -> "Today"
        daysLeft == 1 -> "1 day"
        else -> "$daysLeft days"
    }

    /** Most recently trashed first (the system sets the expiry when an item is trashed). */
    fun order(items: List<MediaItem>): List<MediaItem> =
        items.sortedWith(compareByDescending<MediaItem> { it.expiresSec }.thenByDescending { it.id })
}

object SizeFormat {
    private val units = listOf("KB", "MB", "GB", "TB")

    /** Decimal units, like Android's own storage screens: "820 B", "4.2 MB", "1.4 GB", "120 GB". */
    fun bytes(n: Long, locale: Locale = Locale.getDefault()): String {
        if (n < 1000) return "${n.coerceAtLeast(0)} B"
        var value = n / 1000.0
        var unit = 0
        while (value >= 999.95 && unit < units.lastIndex) {
            value /= 1000.0
            unit++
        }
        val text = if (value < 99.95) String.format(locale, "%.1f", value) else String.format(locale, "%.0f", value)
        return "$text ${units[unit]}"
    }

    /** "1 item", "24 items". */
    fun items(count: Int): String = if (count == 1) "1 item" else "$count items"
}

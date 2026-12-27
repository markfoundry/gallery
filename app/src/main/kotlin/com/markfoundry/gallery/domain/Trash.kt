package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil

object Trash {
    private const val DAY_MS = 86_400_000L

    /**
     * Days Android keeps a trashed item before deleting it for good. The app's own `trashRetentionDays` has no
     * effect yet (the system decides), so every text about retention uses this.
     */
    const val RETENTION_DAYS = 30

    /** A days-left pill at or under this uses the error container (design 2.9). */
    const val URGENT_DAYS = 3

    fun urgent(daysLeft: Int?): Boolean = daysLeft != null && daysLeft <= URGENT_DAYS

    /** "Photo, deleted 21 December, 27 days left" (design 5.20). The deletion day is the expiry minus the retention. */
    fun describe(item: MediaItem, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val kind = if (item.isVideo) "Video" else "Photo"
        val left = daysLeft(item.expiresSec, nowMs) ?: return kind
        val deleted = Instant.ofEpochSecond(item.expiresSec).atZone(zone).toLocalDate().minusDays(RETENTION_DAYS.toLong())
        val leftText = when (left) {
            0 -> "deleted for good today"
            1 -> "1 day left"
            else -> "$left days left"
        }
        return "$kind, deleted ${deleted.format(DateTimeFormatter.ofPattern("d MMMM", locale))}, $leftText"
    }

    /** The confirm dialog title: "Delete 12 items permanently?". */
    fun deleteTitle(count: Int, locale: Locale = Locale.getDefault()): String = "Delete ${SizeFormat.items(count, locale)} permanently?"

    /** The confirm dialog body, the viewer's order: what happens to it, then that it cannot be undone. */
    fun deleteBody(count: Int): String = "${if (count == 1) "It" else "They"} will be removed from this phone. This cannot be undone."

    fun restoredMessage(count: Int, locale: Locale = Locale.getDefault()): String = "Restored ${SizeFormat.items(count, locale)}"

    fun deletedMessage(count: Int, locale: Locale = Locale.getDefault()): String = "Deleted ${SizeFormat.items(count, locale)} permanently"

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

    /** "9,412": counts are written with the locale's grouping separators (design 5.16). */
    fun count(n: Int, locale: Locale = Locale.getDefault()): String = NumberFormat.getIntegerInstance(locale).format(n)

    /** "1 item", "9,412 items". */
    fun items(count: Int, locale: Locale = Locale.getDefault()): String = if (count == 1) "1 item" else "${count(count, locale)} items"
}

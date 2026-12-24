package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import java.text.NumberFormat
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToLong

/** The five Cleanup categories (5.34), in overview order. [route] is the `cleanup/{kind}` path segment. */
enum class CleanupKind(val route: String, val title: String) {
    DUPLICATES("duplicates", "Duplicates"),
    SIMILAR("similar", "Similar shots"),
    SCREENSHOTS("screenshots", "Screenshots"),
    LARGE("large", "Large files"),
    BLURRY("blurry", "Blurry");

    companion object {
        /** `cleanup/screenshots` and friends; the enum name works too. Null for anything else. */
        fun fromRoute(value: String?): CleanupKind? =
            entries.firstOrNull { it.route.equals(value, ignoreCase = true) || it.name.equals(value, ignoreCase = true) }
    }
}

/**
 * Sizes and counts as the Cleanup screens write them (5.34: "Sizes use GB above 1,000 MB, one decimal"): "412 MB",
 * "9 MB", "1.1 GB", "6.2 GB". Decimal units, like Android's storage screens. [spoken] is the TalkBack form.
 */
object CleanupFormat {
    fun size(bytes: Long, locale: Locale = Locale.getDefault()): String {
        val (value, unit) = scaled(bytes)
        return "${number(value, unit, locale)} ${SHORT[unit]}"
    }

    /** "6.2 gigabytes", "1 megabyte", "820 kilobytes". */
    fun spokenSize(bytes: Long, locale: Locale = Locale.getDefault()): String {
        val (value, unit) = scaled(bytes)
        val text = number(value, unit, locale)
        val one = unit < GB && value.roundToLong() == 1L
        return "$text ${if (one) LONG[unit] else LONG[unit] + "s"}"
    }

    /** "1,904": counts use the locale's grouping. */
    fun count(n: Int, locale: Locale = Locale.getDefault()): String = NumberFormat.getIntegerInstance(locale).format(n)

    /** "1 item", "214 items"; [singular] and [plural] name the thing. */
    fun count(n: Int, singular: String, plural: String, locale: Locale = Locale.getDefault()): String =
        if (n == 1) "1 $singular" else "${count(n, locale)} $plural"

    /** Bytes in whole B, KB or MB, or GB and TB with one decimal; [Pair.second] indexes the unit lists. */
    private fun scaled(bytes: Long): Pair<Double, Int> {
        val b = bytes.coerceAtLeast(0).toDouble()
        return when {
            b < 1_000 -> b to B
            b < 999_500 -> b / 1_000 to KB
            // 999.6 MB would print as "1000 MB": GB takes over where the whole megabytes run out.
            b < 999_500_000 -> b / 1_000_000 to MB
            b < 999_950_000_000 -> b / 1_000_000_000 to GB
            else -> b / 1_000_000_000_000 to TB
        }
    }

    private fun number(value: Double, unit: Int, locale: Locale): String =
        if (unit >= GB) String.format(locale, "%.1f", value) else count(value.roundToLong().toInt(), locale)

    private const val B = 0
    private const val KB = 1
    private const val MB = 2
    private const val GB = 3
    private const val TB = 4
    private val SHORT = listOf("B", "KB", "MB", "GB", "TB")
    private val LONG = listOf("byte", "kilobyte", "megabyte", "gigabyte", "terabyte")
}

/** A photo and its blur estimate, for the Blurry list (worst first). */
data class BlurryItem(val item: MediaItem, val score: Float, val level: BlurScore.Level)

/** Screenshot groups (5.36), newest group first. */
enum class ScreenshotAge(val label: String) { THIS_MONTH("This month"), THIS_YEAR("This year"), OLDER("Older than a year") }

enum class LargeSort(val label: String) { LARGEST("Largest first"), OLDEST("Oldest first") }

/** The metadata-only cleanup lists: large files and screenshots need no hashing at all. */
object CleanupLists {
    /** 5.36: videos over 100 MB, photos over 15 MB (decimal, like the sizes the app shows). */
    const val LARGE_VIDEO_BYTES = 100_000_000L
    const val LARGE_PHOTO_BYTES = 15_000_000L

    fun isLarge(item: MediaItem): Boolean = item.sizeBytes > (if (item.isVideo) LARGE_VIDEO_BYTES else LARGE_PHOTO_BYTES)

    fun large(items: List<MediaItem>, sort: LargeSort = LargeSort.LARGEST): List<MediaItem> {
        val big = items.filter(::isLarge)
        return when (sort) {
            LargeSort.LARGEST -> big.sortedWith(compareByDescending<MediaItem> { it.sizeBytes }.thenBy { it.id })
            LargeSort.OLDEST -> big.sortedWith(compareBy<MediaItem> { it.takenMs }.thenBy { it.id })
        }
    }

    /** Same rule as the Screenshots collection ([Albums.isScreenshot]), so trashing here empties it there. */
    fun screenshots(items: List<MediaItem>): List<MediaItem> = items.filter { !it.isVideo && Albums.isScreenshot(it) }

    /**
     * "This month" is the current calendar month; "This year" the 365 days before that; anything taken
     * earlier (or with no date) is "Older than a year".
     */
    fun ageOf(item: MediaItem, nowMs: Long, zone: ZoneId): ScreenshotAge {
        if (item.takenMs <= 0) return ScreenshotAge.OLDER
        val taken = Instant.ofEpochMilli(item.takenMs).atZone(zone)
        if (YearMonth.from(taken) == YearMonth.from(Instant.ofEpochMilli(nowMs).atZone(zone))) return ScreenshotAge.THIS_MONTH
        return if (item.takenMs > nowMs - 365 * 86_400_000L) ScreenshotAge.THIS_YEAR else ScreenshotAge.OLDER
    }

    fun screenshotGroups(items: List<MediaItem>, nowMs: Long, zone: ZoneId): Map<ScreenshotAge, List<MediaItem>> {
        val grouped = screenshots(items).groupBy { ageOf(it, nowMs, zone) }
        return ScreenshotAge.entries.mapNotNull { age -> grouped[age]?.let { age to it.sortedByDescending(MediaItem::takenMs) } }.toMap()
    }

    /** Blurry photos, worst (lowest score) first; sharp and not-judged ones are left out. */
    fun blurry(scored: List<BlurryItem>): List<BlurryItem> =
        scored.filter { it.level == BlurScore.Level.VERY || it.level == BlurScore.Level.SLIGHTLY }
            .sortedWith(compareBy<BlurryItem> { it.score }.thenBy { it.item.id })
}

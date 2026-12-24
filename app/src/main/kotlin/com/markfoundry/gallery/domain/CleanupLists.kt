package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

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

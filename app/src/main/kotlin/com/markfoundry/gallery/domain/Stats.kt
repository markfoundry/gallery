package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.ExifDates
import com.markfoundry.gallery.data.MediaItem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

/** Photos and videos, with the bytes they take. */
data class StatsTotals(val photos: Int, val videos: Int, val photoBytes: Long, val videoBytes: Long) {
    val count: Int get() = photos + videos
    val bytes: Long get() = photoBytes + videoBytes
}

data class YearStat(val year: Int, val photos: Int, val videos: Int, val bytes: Long) {
    val count: Int get() = photos + videos
}

/** [epochDay] is the day on the clock of the zone the stats were made in. */
data class DayStat(val epochDay: Long, val count: Int)

/** A run of days that each have at least one photo or video: [days] of them from [startDay]. */
data class Streak(val startDay: Long, val days: Int) {
    val endDay: Long get() = startDay + days - 1
}

data class FolderStat(val key: String, val name: String, val count: Int, val bytes: Long)

data class FormatStat(val label: String, val count: Int, val bytes: Long)

data class NamedCount(val name: String, val count: Int)

/**
 * What the camera details pass has read ([read] of the [eligible] photos) and what it found. [devices] and [lenses] are
 * the most used, biggest first.
 */
data class CameraStats(val read: Int, val eligible: Int, val devices: List<NamedCount>, val lenses: List<NamedCount>) {
    val complete: Boolean get() = read >= eligible
}

/** Camera make, model and lens of one photo, as its EXIF said, with the file it was read from (changed file: read again). */
data class CameraDetail(val make: String?, val model: String?, val lens: String?, val modifiedSec: Long, val sizeBytes: Long) {
    fun sameFileAs(item: MediaItem): Boolean = modifiedSec == item.modifiedSec && sizeBytes == item.sizeBytes
}

/** "Your library in numbers" (docs/STATS.md): everything the Stats screen draws, made from the library list alone. */
data class LibraryStats(
    val totals: StatsTotals,
    /** Oldest first, only years that have a dated item. */
    val years: List<YearStat>,
    /** Items whose date is only an estimate from the file's times, or unknown: they count in the totals and nowhere by date. */
    val undated: Int,
    /** Oldest first: one entry per day with a dated item. */
    val days: List<DayStat>,
    val busiestDay: DayStat?,
    val longestStreak: Streak?,
    /** The run of days ending today or yesterday, 0 when there is none. */
    val currentStreak: Int,
    /** Items by hour of the day (24 entries), from times the camera recorded. */
    val hours: List<Int>,
    /** Largest by bytes first, at most [StatsCompute.FOLDERS]. */
    val folders: List<FolderStat>,
    /** Most items first, the small ones gathered under "Other". */
    val formats: List<FormatStat>,
    val cameras: CameraStats,
) {
    /** [currentStreak] as of [today] (an epoch day): a result saved yesterday is read against the day it is shown on. */
    fun currentStreakAt(today: Long): Int = StatsCompute.currentStreak(days, today)

    /** The run behind [currentStreakAt]: where it starts and how long it is, null when there is none. */
    fun currentRunAt(today: Long): Streak? = StatsCompute.currentRun(days, today)
}

/**
 * The five shades of the calendar dots: none, then four steps whose edges follow how busy this library's days are
 * (quartiles of the days that have photos), so a library of ten shots a day and one of two both use every shade.
 */
class HeatLevels private constructor(private val t1: Int, private val t2: Int, private val t3: Int) {
    /** 0 for an empty day, 1 to 4 for a busy one. */
    fun level(count: Int): Int = when {
        count <= 0 -> 0
        count <= t1 -> 1
        count <= t2 -> 2
        count <= t3 -> 3
        else -> 4
    }

    companion object {
        fun of(counts: Collection<Int>): HeatLevels {
            val sorted = counts.filter { it > 0 }.sorted()
            if (sorted.isEmpty()) return HeatLevels(1, 2, 3)
            fun at(p: Double) = sorted[(ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)]
            val t1 = at(0.25)
            val t2 = maxOf(at(0.5), t1 + 1)
            val t3 = maxOf(at(0.75), t2 + 1)
            return HeatLevels(t1, t2, t3)
        }
    }
}

object StatsCompute {
    /** Bump when the numbers mean something else: a saved result of another version is made again. 2: days after today count nowhere by date. */
    const val VERSION = 2
    const val FOLDERS = 8
    const val FORMATS = 6
    const val DEVICES = 6
    const val LENSES = 6
    const val OTHER = "Other"

    private const val DAY_SECONDS = 86_400L
    private const val HOUR_SECONDS = 3_600L

    /** The date is the camera's, the file name's or the user's: it says which day. Estimates from file times do not. */
    fun isDated(item: MediaItem): Boolean = when (item.dateSource) {
        DateSource.TAKEN, DateSource.FILENAME, DateSource.SET -> item.takenMs > 0
        else -> false
    }

    /** The time of day is known too (a name with a date only gives noon). */
    fun hasTime(item: MediaItem): Boolean = (item.dateSource == DateSource.TAKEN || item.dateSource == DateSource.SET) && item.takenMs > 0

    /**
     * The epoch day [item] counts on in the charts by date: its capture day when it is [isDated] and not after [today].
     * A day after today is a camera with a wrong clock: the photo is in the totals and on no day, year or hour.
     */
    fun datedDay(item: MediaItem, zone: ZoneId, today: Long): Long? =
        if (isDated(item)) epochDayOf(item.takenMs, zone).takeIf { it <= today } else null

    /** [hasTime] and counted by date ([datedDay]). */
    fun hasTimeBy(item: MediaItem, zone: ZoneId, today: Long): Boolean = hasTime(item) && datedDay(item, zone, today) != null

    /** The day [ms] falls on, on the clock of [zone]; DST and offsets are the zone's own. */
    fun epochDayOf(ms: Long, zone: ZoneId): Long = Math.floorDiv(localSeconds(ms, zone), DAY_SECONDS)

    /** The hour 0 to 23 [ms] falls in, on the clock of [zone]. */
    fun hourOf(ms: Long, zone: ZoneId): Int = (Math.floorMod(localSeconds(ms, zone), DAY_SECONDS) / HOUR_SECONDS).toInt()

    private fun localSeconds(ms: Long, zone: ZoneId): Long =
        Math.floorDiv(ms, 1000L) + zone.rules.getOffset(Instant.ofEpochMilli(ms)).totalSeconds

    /** [details] by item id (the camera details pass); an entry for another file than the item's is ignored. */
    fun of(items: List<MediaItem>, zone: ZoneId, nowMs: Long, details: Map<Long, CameraDetail> = emptyMap()): LibraryStats {
        val today = epochDayOf(nowMs, zone)
        var photos = 0
        var videos = 0
        var photoBytes = 0L
        var videoBytes = 0L
        var undated = 0
        val dayCounts = HashMap<Long, Int>()
        val yearCounts = HashMap<Int, LongArray>() // photos, videos, bytes
        val yearOfDay = HashMap<Long, Int>()
        val hours = IntArray(24)
        val folders = HashMap<String, FolderAcc>()
        val formats = HashMap<String, LongArray>() // count, bytes
        val formatOfMime = HashMap<String, String>()

        for (item in items) {
            if (item.isVideo) {
                videos++
                videoBytes += item.sizeBytes
            } else {
                photos++
                photoBytes += item.sizeBytes
            }
            folders.getOrPut(Albums.keyOf(item)) { FolderAcc(folderName(item)) }.add(item.sizeBytes)
            val label = formatOfMime.getOrPut(formatKey(item)) { formatLabel(item) }
            formats.getOrPut(label) { LongArray(2) }.let { it[0]++; it[1] += item.sizeBytes }

            val day = datedDay(item, zone, today)
            if (day != null) {
                dayCounts.merge(day, 1, Int::plus)
                val year = yearOfDay.getOrPut(day) { LocalDate.ofEpochDay(day).year }
                yearCounts.getOrPut(year) { LongArray(3) }.let {
                    it[if (item.isVideo) 1 else 0]++
                    it[2] += item.sizeBytes
                }
                if (hasTime(item)) hours[hourOf(item.takenMs, zone)]++
            } else {
                undated++
            }
        }

        val days = dayCounts.entries.map { DayStat(it.key, it.value) }.sortedBy { it.epochDay }
        return LibraryStats(
            totals = StatsTotals(photos, videos, photoBytes, videoBytes),
            years = yearCounts.entries.sortedBy { it.key }.map { (y, v) -> YearStat(y, v[0].toInt(), v[1].toInt(), v[2]) },
            undated = undated,
            days = days,
            busiestDay = days.fold(null as DayStat?) { best, d -> if (best == null || d.count > best.count) d else best },
            longestStreak = longestStreak(days),
            currentStreak = currentStreak(days, today),
            hours = hours.toList(),
            folders = folders.entries
                .map { (key, f) -> FolderStat(key, f.name, f.count, f.bytes) }
                .sortedWith(compareByDescending<FolderStat> { it.bytes }.thenByDescending { it.count }.thenBy { it.key })
                .take(FOLDERS),
            formats = formatList(formats),
            cameras = cameras(items, details),
        )
    }

    /** The camera part of [of] alone: what the details pass has read of [items] ([details] by item id) and what it found. */
    fun cameras(items: List<MediaItem>, details: Map<Long, CameraDetail>): CameraStats {
        var eligible = 0
        var read = 0
        val devices = HashMap<String, NameAcc>()
        val lenses = HashMap<String, NameAcc>()
        for (item in items) {
            if (item.isVideo || !ExifDates.canHold(item.mime)) continue
            eligible++
            val d = details[item.id]
            if (d != null && d.sameFileAs(item)) {
                read++
                MediaFormatNames.device(d.make, d.model)?.let { devices.getOrPut(it.lowercase(Locale.ROOT)) { NameAcc(it) }.count++ }
                MediaFormatNames.lens(d.lens)?.let { lenses.getOrPut(it.lowercase(Locale.ROOT)) { NameAcc(it) }.count++ }
            }
        }
        return CameraStats(read, eligible, top(devices, DEVICES), top(lenses, LENSES))
    }

    /** The format's name as the info sheet writes it; "Image" or "Video" when the type says nothing. */
    fun formatLabel(item: MediaItem): String = FormatSupport.label(item.mime, item.name).ifEmpty { if (item.isVideo) "Video" else "Image" }

    private class FolderAcc(val name: String) {
        var count = 0
        var bytes = 0L
        fun add(size: Long) {
            count++
            bytes += size
        }
    }

    private class NameAcc(val name: String) {
        var count = 0
    }

    private fun folderName(item: MediaItem): String =
        item.bucket.ifEmpty { Albums.keyOf(item).trimEnd('/').substringAfterLast('/') }.ifEmpty { "Other" }

    /** Items of one MIME type and extension share one label. */
    private fun formatKey(item: MediaItem): String = FormatSupport.normalize(item.mime) + "|" + FormatSupport.extension(item.name)

    private fun formatList(counts: Map<String, LongArray>): List<FormatStat> {
        val all = counts.entries.map { (label, v) -> FormatStat(label, v[0].toInt(), v[1]) }
            .sortedWith(compareByDescending<FormatStat> { it.count }.thenBy { it.label })
        if (all.size <= FORMATS) return all
        val rest = all.drop(FORMATS)
        return all.take(FORMATS) + FormatStat(OTHER, rest.sumOf { it.count }, rest.sumOf { it.bytes })
    }

    private fun top(counts: Map<String, NameAcc>, limit: Int): List<NamedCount> =
        counts.values.map { NamedCount(it.name, it.count) }.sortedWith(compareByDescending<NamedCount> { it.count }.thenBy { it.name }).take(limit)

    /** [days] sorted oldest first. The first of equal runs wins. */
    private fun longestStreak(days: List<DayStat>): Streak? {
        var best: Streak? = null
        var start = 0
        for (i in days.indices) {
            val last = i == days.lastIndex || days[i + 1].epochDay != days[i].epochDay + 1
            if (last) {
                val run = Streak(days[start].epochDay, i - start + 1)
                if (best == null || run.days > best.days) best = run
                start = i + 1
            }
        }
        return best
    }

    /** The run that ends on [today] or the day before: it is still alive until the next day is over. Days after [today] are ignored. */
    fun currentStreak(days: List<DayStat>, today: Long): Int = currentRun(days, today)?.days ?: 0

    /** [currentStreak] with the day it starts on; null when there is none. [days] are sorted oldest first. */
    fun currentRun(days: List<DayStat>, today: Long): Streak? {
        var end = days.lastIndex
        // A day after today is a wrong camera clock (a saved result may still hold one): it never ends or breaks a streak.
        while (end >= 0 && days[end].epochDay > today) end--
        if (end < 0 || (days[end].epochDay != today && days[end].epochDay != today - 1)) return null
        var start = end
        while (start > 0 && days[start - 1].epochDay == days[start].epochDay - 1) start--
        return Streak(days[start].epochDay, end - start + 1)
    }
}

/** How camera names are written, so "SAMSUNG" and "samsung " are one camera. */
internal object MediaFormatNames {
    /**
     * A Stats tick cleans the camera name of every photo read so far, and a library has a handful of distinct names:
     * each raw name is cleaned once (the answer is kept per make, then per model; "" holds "no name").
     */
    private val devices = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()
    private val lenses = ConcurrentHashMap<String, String>()

    fun device(make: String?, model: String?): String? {
        val byModel = modelsOf(make ?: NONE)
        return byModel.getOrPut(model ?: NONE) { MediaFormat.camera(make?.squish(), model?.squish())?.takeIf { it.isNotEmpty() }.orEmpty() }.ifEmpty { null }
    }

    fun lens(lens: String?): String? {
        if (lens == null) return null
        if (lenses.size > MAX_NAMES) lenses.clear()
        return lenses.getOrPut(lens) { lens.squish() }.ifEmpty { null }
    }

    private fun modelsOf(make: String): ConcurrentHashMap<String, String> {
        if (devices.size > MAX_NAMES) devices.clear()
        return devices.getOrPut(make) { ConcurrentHashMap() }
    }

    /** The key of a missing make or model: different from an empty one, which squishes to an empty name. */
    private const val NONE = "\u0000"

    /** Raw EXIF text is at most a few dozen distinct values; a library of odd files must not grow the cache without end. */
    private const val MAX_NAMES = 2_000

    private val SPACES = Regex("\\s+")

    private fun String.squish() = trim().replace(SPACES, " ")
}

package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The photos behind one number of the Stats screen (docs/STATS.md): tapping a year, a day, a folder, a format or an hour
 * opens exactly these, in the library's own order (newest first). Pure, so what a tap opens is tested.
 */
sealed interface StatsSlice {
    fun pick(items: List<MediaItem>, zone: ZoneId): List<MediaItem>

    /** The heading of the screen that shows the slice. */
    fun title(zone: ZoneId, locale: Locale = Locale.getDefault()): String

    /** One day of the calendar (its [epochDay] on the clock of the zone). */
    data class Day(val epochDay: Long) : StatsSlice {
        override fun pick(items: List<MediaItem>, zone: ZoneId) = items.filter { StatsCompute.isDated(it) && StatsCompute.epochDayOf(it.takenMs, zone) == epochDay }

        override fun title(zone: ZoneId, locale: Locale): String = LocalDate.ofEpochDay(epochDay).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale))
    }

    /** From [first] to [last] day, both included (a streak). */
    data class Days(val first: Long, val last: Long) : StatsSlice {
        override fun pick(items: List<MediaItem>, zone: ZoneId) = items.filter {
            StatsCompute.isDated(it) && StatsCompute.epochDayOf(it.takenMs, zone) in first..last
        }

        override fun title(zone: ZoneId, locale: Locale): String {
            val f = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
            return "${LocalDate.ofEpochDay(first).format(f)} to ${LocalDate.ofEpochDay(last).format(f)}"
        }
    }

    data class Year(val year: Int) : StatsSlice {
        private val days = Days(LocalDate.of(year, 1, 1).toEpochDay(), LocalDate.of(year, 12, 31).toEpochDay())

        override fun pick(items: List<MediaItem>, zone: ZoneId) = days.pick(items, zone)

        override fun title(zone: ZoneId, locale: Locale): String = year.toString()
    }

    /** A device folder by its album key; [name] is what to call it ([title] falls back to the last part of the path). */
    data class Folder(val key: String, val name: String? = null) : StatsSlice {
        override fun pick(items: List<MediaItem>, zone: ZoneId) = items.filter { Albums.keyOf(it) == key }

        override fun title(zone: ZoneId, locale: Locale): String = name ?: key.trimEnd('/').substringAfterLast('/').ifEmpty { key }
    }

    /** One format by the name the Stats screen shows ("JPEG", "HEIC"). */
    data class Format(val label: String) : StatsSlice {
        override fun pick(items: List<MediaItem>, zone: ZoneId) = items.filter { StatsCompute.formatLabel(it) == label }

        override fun title(zone: ZoneId, locale: Locale): String = label
    }

    /** The hour 0 to 23 on the camera's own clock. */
    data class Hour(val hour: Int) : StatsSlice {
        override fun pick(items: List<MediaItem>, zone: ZoneId) = items.filter { StatsCompute.hasTime(it) && StatsCompute.hourOf(it.takenMs, zone) == hour }

        override fun title(zone: ZoneId, locale: Locale): String = "%02d:00".format(Locale.ROOT, hour)
    }

    data object Photos : StatsSlice {
        override fun pick(items: List<MediaItem>, zone: ZoneId) = items.filterNot { it.isVideo }

        override fun title(zone: ZoneId, locale: Locale): String = "Photos"
    }

    data object Videos : StatsSlice {
        override fun pick(items: List<MediaItem>, zone: ZoneId) = items.filter { it.isVideo }

        override fun title(zone: ZoneId, locale: Locale): String = "Videos"
    }
}

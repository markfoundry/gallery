package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import java.net.URLDecoder
import java.net.URLEncoder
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
    /** [today]: the epoch day the screen is read on; what the charts leave out as after today is left out here too (the default keeps every dated item). */
    fun pick(items: List<MediaItem>, zone: ZoneId, today: Long = Long.MAX_VALUE): List<MediaItem>

    /** The heading of the screen that shows the slice. */
    fun title(zone: ZoneId, locale: Locale = Locale.getDefault()): String

    /** Plain text that [decode] turns back into this slice: the screen keeps it across a rotation or the process being recreated. */
    fun encode(): String = when (this) {
        is Day -> "day:$epochDay"
        is Days -> "days:$first:$last"
        is Year -> "year:$year"
        is Folder -> if (name == null) "folder:${enc(key)}" else "folder:${enc(key)}:${enc(name)}"
        is Format -> "format:${enc(label)}"
        is Hour -> "hour:$hour"
        Photos -> "photos"
        Videos -> "videos"
    }

    companion object {
        /** The slice [encode] wrote, null for anything else (an old or damaged value). */
        fun decode(text: String): StatsSlice? = try {
            read(text.split(':'))
        } catch (_: IllegalArgumentException) {
            null // a broken %-escape in a folder or format name
        }

        private fun read(p: List<String>): StatsSlice? {
            return when (p[0]) {
                "day" -> p.getOrNull(1)?.toLongOrNull()?.let(::Day)
                "days" -> {
                    val a = p.getOrNull(1)?.toLongOrNull()
                    val b = p.getOrNull(2)?.toLongOrNull()
                    if (a != null && b != null && a <= b) Days(a, b) else null
                }
                "year" -> p.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..9999 }?.let(::Year)
                "folder" -> p.getOrNull(1)?.let(::dec)?.takeIf { it.isNotEmpty() }?.let { Folder(it, p.getOrNull(2)?.let(::dec)) }
                "format" -> p.getOrNull(1)?.let(::dec)?.takeIf { it.isNotEmpty() }?.let(::Format)
                "hour" -> p.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..23 }?.let(::Hour)
                "photos" -> Photos
                "videos" -> Videos
                else -> null
            }
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")
    }

    /** One day of the calendar (its [epochDay] on the clock of the zone). */
    data class Day(val epochDay: Long) : StatsSlice {
        override fun pick(items: List<MediaItem>, zone: ZoneId, today: Long) = items.filter { StatsCompute.datedDay(it, zone, today) == epochDay }

        override fun title(zone: ZoneId, locale: Locale): String = LocalDate.ofEpochDay(epochDay).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale))
    }

    /** From [first] to [last] day, both included (a streak). */
    data class Days(val first: Long, val last: Long) : StatsSlice {
        override fun pick(items: List<MediaItem>, zone: ZoneId, today: Long) = items.filter {
            StatsCompute.datedDay(it, zone, today)?.let { day -> day in first..last } == true
        }

        override fun title(zone: ZoneId, locale: Locale): String {
            val f = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
            return "${LocalDate.ofEpochDay(first).format(f)} to ${LocalDate.ofEpochDay(last).format(f)}"
        }
    }

    data class Year(val year: Int) : StatsSlice {
        private val days = Days(LocalDate.of(year, 1, 1).toEpochDay(), LocalDate.of(year, 12, 31).toEpochDay())

        override fun pick(items: List<MediaItem>, zone: ZoneId, today: Long) = days.pick(items, zone, today)

        override fun title(zone: ZoneId, locale: Locale): String = year.toString()
    }

    /** A device folder by its album key; [name] is what to call it ([title] falls back to the last part of the path). */
    data class Folder(val key: String, val name: String? = null) : StatsSlice {
        override fun pick(items: List<MediaItem>, zone: ZoneId, today: Long) = items.filter { Albums.keyOf(it) == key }

        override fun title(zone: ZoneId, locale: Locale): String = name ?: key.trimEnd('/').substringAfterLast('/').ifEmpty { key }
    }

    /** One format by the name the Stats screen shows ("JPEG", "HEIC"). */
    data class Format(val label: String) : StatsSlice {
        override fun pick(items: List<MediaItem>, zone: ZoneId, today: Long) = items.filter { StatsCompute.formatLabel(it) == label }

        override fun title(zone: ZoneId, locale: Locale): String = label
    }

    /** The hour 0 to 23 on the camera's own clock. */
    data class Hour(val hour: Int) : StatsSlice {
        override fun pick(items: List<MediaItem>, zone: ZoneId, today: Long) = items.filter { StatsCompute.hasTimeBy(it, zone, today) && StatsCompute.hourOf(it.takenMs, zone) == hour }

        override fun title(zone: ZoneId, locale: Locale): String = "%02d:00".format(Locale.ROOT, hour)
    }

    data object Photos : StatsSlice {
        override fun pick(items: List<MediaItem>, zone: ZoneId, today: Long) = items.filterNot { it.isVideo }

        override fun title(zone: ZoneId, locale: Locale): String = "Photos"
    }

    data object Videos : StatsSlice {
        override fun pick(items: List<MediaItem>, zone: ZoneId, today: Long) = items.filter { it.isVideo }

        override fun title(zone: ZoneId, locale: Locale): String = "Videos"
    }
}

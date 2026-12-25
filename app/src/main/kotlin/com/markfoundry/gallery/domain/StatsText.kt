package com.markfoundry.gallery.domain

import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** The sentences and small numbers of the Stats screen, as plain functions so the wording is tested. */
object StatsText {
    /** A bar never gets thinner than this share of the biggest one: a year with a few photos still shows. */
    const val MIN_BAR = 0.04f

    /** A whole percent. Something is never "0%", and a part short of the whole is never "100%". */
    fun percent(part: Long, whole: Long): String {
        if (part <= 0 || whole <= 0) return "0%"
        val p = (part * 100.0 / whole).roundToInt()
        return when {
            part >= whole -> "100%"
            p < 1 -> "<1%"
            p > 99 -> "99%"
            else -> "$p%"
        }
    }

    fun percent(part: Int, whole: Int): String = percent(part.toLong(), whole.toLong())

    /** The hour with the most items; the first of equal hours. Null when no item has a time. */
    fun peakHour(hours: List<Int>): Int? {
        val max = hours.maxOrNull() ?: return null
        return if (max <= 0) null else hours.indexOf(max)
    }

    fun hourLabel(hour: Int): String = "%02d:00".format(Locale.ROOT, hour)

    fun peakLine(hours: List<Int>): String? = peakHour(hours)?.let { "Busiest around ${hourLabel(it)}" }

    fun days(n: Int, locale: Locale = Locale.getDefault()): String =
        "${NumberFormat.getIntegerInstance(locale).format(n)} ${if (n == 1) "day" else "days"}"

    fun day(epochDay: Long, locale: Locale = Locale.getDefault()): String = DateTimeFormatter.ofPattern(WITH_YEAR, locale).format(LocalDate.ofEpochDay(epochDay))

    /** "10 Mar 2026", "10 Mar to 13 Mar 2026" or "30 Dec 2025 to 2 Jan 2026". */
    fun dayRange(first: Long, last: Long, locale: Locale = Locale.getDefault()): String {
        if (first == last) return day(first, locale)
        val a = LocalDate.ofEpochDay(first)
        val b = LocalDate.ofEpochDay(last)
        if (a.year != b.year) return "${day(first, locale)} to ${day(last, locale)}"
        return "${DateTimeFormatter.ofPattern(NO_YEAR, locale).format(a)} to ${day(last, locale)}"
    }

    /** What the camera details pass has done, or null when there is nothing to say (all read, or nothing to read). */
    fun cameraLine(read: Int, eligible: Int, running: Boolean, locale: Locale = Locale.getDefault()): String? {
        if (eligible <= 0 || read >= eligible) return null
        val f = NumberFormat.getIntegerInstance(locale)
        return if (running) "Reading camera details ${f.format(read)} of ${f.format(eligible)}"
        else "${f.format(read)} of ${f.format(eligible)} read. The rest is read while the phone charges."
    }

    /** 0 to 1, the share of the biggest bar, never under [MIN_BAR] for a bar that has something. */
    fun barFraction(value: Int, max: Int): Float {
        if (value <= 0 || max <= 0) return 0f
        return (value.toFloat() / max).coerceIn(MIN_BAR, 1f)
    }

    fun barFraction(value: Long, max: Long): Float {
        if (value <= 0 || max <= 0) return 0f
        return (value.toDouble() / max).toFloat().coerceIn(MIN_BAR, 1f)
    }

    fun undatedLine(count: Int, locale: Locale = Locale.getDefault()): String? {
        if (count <= 0) return null
        val f = NumberFormat.getIntegerInstance(locale).format(count)
        return if (count == 1) "1 item has no usable capture date, so it is left out of the charts by date."
        else "$f items have no usable capture date, so they are left out of the charts by date."
    }

    private const val WITH_YEAR = "d MMM yyyy"
    private const val NO_YEAR = "d MMM"
}

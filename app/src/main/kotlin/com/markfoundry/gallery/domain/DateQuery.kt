package com.markfoundry.gallery.domain

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale

/** Date words that depend on today ("last month"). */
enum class DatePreset(val label: String) {
    TODAY("Today"),
    YESTERDAY("Yesterday"),
    THIS_WEEK("This week"),
    LAST_WEEK("Last week"),
    THIS_MONTH("This month"),
    LAST_MONTH("Last month"),
    THIS_YEAR("This year"),
    LAST_YEAR("Last year"),
}

/**
 * One date choice: a chip on the Search start screen, a suggestion parsed from typed text, or the filter sheet's
 * custom range. Every kind matches by the item's local day (`year * 10000 + month * 100 + day`, see [SearchIndex]).
 */
sealed interface DateFilter {
    val label: String

    data class Preset(val preset: DatePreset) : DateFilter {
        override val label: String get() = preset.label
    }

    /** Today's day and month in earlier years. */
    data object OnThisDay : DateFilter {
        override val label: String get() = "On this day"
    }

    data class Year(val year: Int) : DateFilter {
        override val label: String get() = year.toString()
    }

    data class InMonth(val year: Int, val month: Int) : DateFilter {
        override val label: String get() = "${monthName(month)} $year"
    }

    data class OnDay(val date: LocalDate) : DateFilter {
        override val label: String get() = date.format(DAY_LABEL)
    }

    /** Both ends included. */
    data class Between(val from: LocalDate, val to: LocalDate) : DateFilter {
        override val label: String
            get() = when {
                from == to -> from.format(DAY_LABEL)
                from.year == to.year -> "${from.format(SHORT_DAY)} to ${to.format(DAY_LABEL)}"
                else -> "${from.format(DAY_LABEL)} to ${to.format(DAY_LABEL)}"
            }
    }
}

private val DAY_LABEL: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)
private val SHORT_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

internal fun monthName(month: Int): String = Month.of(month).getDisplayName(TextStyle.FULL, Locale.ENGLISH)

/** Local days as `yyyymmdd` integers, so a date test on 50,000 items is integer compares only. */
/** yyyymmdd; years outside 1..9999 are clamped so the number always fits and 0 stays "no date". */
internal fun ymd(date: LocalDate): Int = date.year.coerceIn(1, 9999) * 10000 + date.monthValue * 100 + date.dayOfMonth

/** Resolves, matches, parses and stores [DateFilter]s. Pure: today, the zone and the locale are passed in. */
object DateQuery {
    /** First (inclusive) and last (inclusive) day of [preset], seen from [today]. Weeks start on the [locale]'s first day. */
    fun days(preset: DatePreset, today: LocalDate, locale: Locale): Pair<LocalDate, LocalDate> {
        val firstDay: DayOfWeek = WeekFields.of(locale).firstDayOfWeek
        val week = today.with(TemporalAdjusters.previousOrSame(firstDay))
        val month = today.withDayOfMonth(1)
        val year = today.withDayOfYear(1)
        val (from, toExclusive) = when (preset) {
            DatePreset.TODAY -> today to today.plusDays(1)
            DatePreset.YESTERDAY -> today.minusDays(1) to today
            DatePreset.THIS_WEEK -> week to week.plusWeeks(1)
            DatePreset.LAST_WEEK -> week.minusWeeks(1) to week
            DatePreset.THIS_MONTH -> month to month.plusMonths(1)
            DatePreset.LAST_MONTH -> month.minusMonths(1) to month
            DatePreset.THIS_YEAR -> year to year.plusYears(1)
            DatePreset.LAST_YEAR -> year.minusYears(1) to year
        }
        return from to toExclusive.minusDays(1)
    }

    /**
     * A test on an item's `yyyymmdd` day (0 = unknown date, which never matches). On this day on 28 February of a
     * year without a 29th also takes the 29ths of earlier leap years, so they are not skipped for three years.
     */
    fun matcher(filter: DateFilter, today: LocalDate, locale: Locale): (Int) -> Boolean = when (filter) {
        is DateFilter.Preset -> days(filter.preset, today, locale).let { (a, b) -> between(ymd(a), ymd(b)) }
        is DateFilter.Year -> { d -> d > 0 && d / 10000 == filter.year }
        is DateFilter.InMonth -> { d -> d > 0 && d / 100 == filter.year * 100 + filter.month }
        is DateFilter.OnDay -> ymd(filter.date).let { day -> { d -> d == day } }
        is DateFilter.Between -> between(ymd(minOf(filter.from, filter.to)), ymd(maxOf(filter.from, filter.to)))
        DateFilter.OnThisDay -> {
            val md = today.monthValue * 100 + today.dayOfMonth
            val leapDayToo = today.monthValue == 2 && today.dayOfMonth == 28 && !today.isLeapYear
            val year = today.year
            { d -> d > 0 && d / 10000 < year && (d % 10000 == md || (leapDayToo && d % 10000 == 229)) }
        }
    }

    private fun between(from: Int, to: Int): (Int) -> Boolean = { d -> d > 0 && d in from..to }

    private val phrases: List<Pair<String, DateFilter>> =
        DatePreset.entries.map { it.label.lowercase(Locale.ROOT) to DateFilter.Preset(it) } + ("on this day" to DateFilter.OnThisDay)

    private val months: Map<String, Int> = buildMap {
        for (m in Month.entries) put(m.getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase(Locale.ROOT), m.value)
    }

    /**
     * Dates the typed [text] could mean, for the suggestion list (design 5.22): "march 2025", "mar" (the latest March
     * that is not in the future), "25 dec 2024", "2024" or the start of one of [years], "last week", "on this d...".
     * At most [max], best first; nothing for plain words.
     */
    fun suggest(text: String, today: LocalDate, years: List<Int> = emptyList(), max: Int = 3): List<DateFilter> {
        val q = text.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim('.', ',')
        if (q.isEmpty()) return emptyList()
        val out = LinkedHashSet<DateFilter>()
        if (q.length >= 3) phrases.filter { (p, _) -> p.startsWith(q) }.forEach { out += it.second }
        val words = q.split(' ', ',', '/').filter { it.isNotEmpty() }
        val month = words.firstNotNullOfOrNull(::month)
        val year = words.firstNotNullOfOrNull(::year)
        val day = words.firstNotNullOfOrNull(::day)
        val others = words.count { month(it) == null && year(it) == null && day(it) == null && it !in fillers }
        if (month != null && others == 0) {
            val y = year ?: latestYearOf(month, day, today)
            val date = day?.let { runCatching { LocalDate.of(y, month, it) }.getOrNull() }
            out += if (date != null) DateFilter.OnDay(date) else DateFilter.InMonth(y, month)
        } else if (month == null && words.size == 1) {
            val w = words.single()
            if (year != null) {
                out += DateFilter.Year(year)
            } else if (w.length in 2..3 && w.all { it.isDigit() }) {
                years.filter { it.toString().startsWith(w) }.sortedDescending().take(2).forEach { out += DateFilter.Year(it) }
            }
        }
        return out.take(max)
    }

    private val fillers = setOf("of", "in", "on")
    private val ordinal = Regex("^(\\d{1,2})(st|nd|rd|th)?$")

    private fun year(w: String): Int? =
        if (w.length == 4 && w.all { it.isDigit() }) w.toInt().takeIf { it in QueryParser.MIN_YEAR..QueryParser.MAX_YEAR } else null

    private fun day(w: String): Int? = ordinal.matchEntire(w)?.groupValues?.get(1)?.toInt()?.takeIf { it in 1..31 }

    /** A full month name, or the start of one (3 letters or more). */
    private fun month(w: String): Int? {
        if (w.length < 3 || !w.all { it.isLetter() }) return null
        months[w]?.let { return it }
        return months.entries.firstOrNull { it.key.startsWith(w) }?.value ?: if (w == "sept") 9 else null
    }

    private fun latestYearOf(month: Int, day: Int?, today: LocalDate): Int {
        val thisYear = today.year
        val ahead = month > today.monthValue || (month == today.monthValue && day != null && day > today.dayOfMonth)
        return if (ahead) thisYear - 1 else thisYear
    }

    /** A compact string for saved state ("p:THIS_MONTH", "m:2025-3", "r:2025-03-01:2025-04-05"); [decode] reads it back. */
    fun encode(filter: DateFilter): String = when (filter) {
        is DateFilter.Preset -> "p:${filter.preset.name}"
        DateFilter.OnThisDay -> "o"
        is DateFilter.Year -> "y:${filter.year}"
        is DateFilter.InMonth -> "m:${filter.year}-${filter.month}"
        is DateFilter.OnDay -> "d:${filter.date}"
        is DateFilter.Between -> "r:${filter.from}:${filter.to}"
    }

    /** Never throws: anything unreadable is no filter. */
    fun decode(text: String?): DateFilter? = runCatching {
        val s = text ?: return null
        val body = s.substringAfter(':', "")
        when (s.substringBefore(':')) {
            "p" -> DateFilter.Preset(DatePreset.valueOf(body))
            "o" -> DateFilter.OnThisDay
            "y" -> DateFilter.Year(body.toInt())
            "m" -> DateFilter.InMonth(body.substringBefore('-').toInt(), body.substringAfter('-').toInt().also { require(it in 1..12) })
            "d" -> DateFilter.OnDay(LocalDate.parse(body))
            "r" -> DateFilter.Between(LocalDate.parse(body.substringBefore(':')), LocalDate.parse(body.substringAfter(':')))
            else -> null
        }
    }.getOrNull()
}

package com.markfoundry.gallery.domain

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month

/** Where a month's name goes over the calendar: above the [week] column its first day falls in. */
data class MonthMark(val month: Month, val week: Int)

/**
 * One year of the calendar dots (docs/STATS.md): [weeks] columns of seven rows, the first row being the week's first
 * day, one cell per day of the year and nothing in the cells before 1 January or after 31 December. Pure geometry, so
 * which dot is which day (and what a tap on it opens) is tested; the screen only draws it.
 */
class HeatmapGrid internal constructor(
    val year: Int,
    private val firstDay: Long,
    private val lead: Int,
    private val length: Int,
    private val counts: IntArray,
    val total: Int,
    val activeDays: Int,
) {
    val weeks: Int = (lead + length + ROWS - 1) / ROWS

    val monthStarts: List<MonthMark> by lazy {
        Month.entries.map { m -> MonthMark(m, cellIndex(LocalDate.of(year, m, 1).toEpochDay()) / ROWS) }
    }

    /** The epoch day in a cell, or [StatsHeatmap.NONE] outside the year. */
    fun dayAt(week: Int, row: Int): Long {
        if (week !in 0 until weeks || row !in 0 until ROWS) return StatsHeatmap.NONE
        val i = week * ROWS + row - lead
        return if (i in 0 until length) firstDay + i else StatsHeatmap.NONE
    }

    fun countAt(week: Int, row: Int): Int {
        if (week !in 0 until weeks || row !in 0 until ROWS) return 0
        val i = week * ROWS + row - lead
        return if (i in 0 until length) counts[i] else 0
    }

    /** The (week, row) of a day of this year, null for any other day. */
    fun cellOf(epochDay: Long): Pair<Int, Int>? {
        val i = epochDay - firstDay
        if (i !in 0 until length) return null
        val cell = (i + lead).toInt()
        return cell / ROWS to cell % ROWS
    }

    private fun cellIndex(epochDay: Long): Int = (epochDay - firstDay).toInt() + lead

    companion object {
        const val ROWS = 7
    }
}

object StatsHeatmap {
    /** "No day here": the empty cells of the first and last week. */
    const val NONE = Long.MIN_VALUE

    fun of(year: Int, days: List<DayStat>, firstDayOfWeek: DayOfWeek): HeatmapGrid {
        val start = LocalDate.of(year, 1, 1)
        val length = start.lengthOfYear()
        val first = start.toEpochDay()
        val lead = Math.floorMod(start.dayOfWeek.value - firstDayOfWeek.value, HeatmapGrid.ROWS)
        val counts = IntArray(length)
        var total = 0
        var active = 0
        for (d in days) {
            val i = d.epochDay - first
            if (i !in 0 until length || d.count <= 0) continue
            counts[i.toInt()] += d.count
            total += d.count
            active++
        }
        return HeatmapGrid(year, first, lead, length, counts, total, active)
    }

    /** The years that have a day, newest first: the chips above the calendar. A day after [today] (a wrong camera clock) is no year. */
    fun yearsOf(days: List<DayStat>, today: Long = Long.MAX_VALUE): List<Int> =
        days.filter { it.epochDay <= today }.mapTo(sortedSetOf<Int>(compareByDescending { it })) { LocalDate.ofEpochDay(it.epochDay).year }.toList()
}

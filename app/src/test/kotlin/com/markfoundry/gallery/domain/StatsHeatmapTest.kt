package com.markfoundry.gallery.domain

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StatsHeatmapTest {
    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).toEpochDay()

    @Test
    fun aYearIsWholeWeeksOfSevenRowsStartingOnTheWeeksFirstDay() {
        // 1 Jan 2026 is a Thursday: with Monday first it sits in row 3 of week 0, and 31 Dec 2026 (a Thursday) in row 3 of the last week.
        val g = StatsHeatmap.of(2026, emptyList(), DayOfWeek.MONDAY)
        assertEquals(53, g.weeks)
        assertEquals(day(2026, 1, 1), g.dayAt(0, 3))
        assertEquals(StatsHeatmap.NONE, g.dayAt(0, 2))
        assertEquals(day(2026, 12, 31), g.dayAt(52, 3))
        assertEquals(StatsHeatmap.NONE, g.dayAt(52, 4))
    }

    @Test
    fun theFirstDayOfTheWeekMovesTheRows() {
        val sunday = StatsHeatmap.of(2026, emptyList(), DayOfWeek.SUNDAY)
        assertEquals(day(2026, 1, 1), sunday.dayAt(0, 4))
        val saturday = StatsHeatmap.of(2026, emptyList(), DayOfWeek.SATURDAY)
        assertEquals(day(2026, 1, 1), saturday.dayAt(0, 5))
    }

    @Test
    fun everyDayOfTheYearHasExactlyOneCellIncludingTheLeapDay() {
        for (year in listOf(2024, 2025, 2026)) {
            val g = StatsHeatmap.of(year, emptyList(), DayOfWeek.MONDAY)
            val days = (0 until g.weeks).flatMap { w -> (0 until 7).map { r -> g.dayAt(w, r) } }.filter { it != StatsHeatmap.NONE }
            assertEquals(LocalDate.of(year, 1, 1).lengthOfYear(), days.size)
            assertEquals(days.size, days.toSet().size)
            assertEquals(days.sorted(), days)
        }
    }

    @Test
    fun countsLandOnTheirDayAndOthersYearsAreIgnored() {
        val days = listOf(DayStat(day(2025, 12, 31), 9), DayStat(day(2026, 1, 1), 4), DayStat(day(2026, 6, 15), 2), DayStat(day(2027, 1, 1), 7))
        val g = StatsHeatmap.of(2026, days, DayOfWeek.MONDAY)
        assertEquals(4, g.countAt(0, 3))
        val (w, r) = g.cellOf(day(2026, 6, 15))!!
        assertEquals(2, g.countAt(w, r))
        assertEquals(0, g.countAt(0, 4))
        assertEquals(null, g.cellOf(day(2025, 12, 31)))
        assertEquals(6, g.total)
        assertEquals(2, g.activeDays)
    }

    @Test
    fun cellOfAndDayAtAreInverses() {
        val g = StatsHeatmap.of(2026, emptyList(), DayOfWeek.MONDAY)
        for (offset in 0 until 365) {
            val d = day(2026, 1, 1) + offset
            val (w, r) = g.cellOf(d)!!
            assertEquals(d, g.dayAt(w, r))
        }
    }

    @Test
    fun monthLabelsSitOverTheWeekTheMonthStartsIn() {
        val g = StatsHeatmap.of(2026, emptyList(), DayOfWeek.MONDAY)
        val marks = g.monthStarts
        assertEquals(12, marks.size)
        assertEquals(Month.JANUARY to 0, marks.first().let { it.month to it.week })
        assertTrue("marks go left to right", marks.map { it.week }.zipWithNext().all { (a, b) -> b > a })
        // 1 Mar 2026 is a Sunday: the last day of week 8 when Monday is first, so March is labelled on week 8.
        assertEquals(8, marks.first { it.month == Month.MARCH }.week)
    }

    @Test
    fun outOfRangeCellsAreSafe() {
        val g = StatsHeatmap.of(2026, emptyList(), DayOfWeek.MONDAY)
        assertEquals(StatsHeatmap.NONE, g.dayAt(-1, 0))
        assertEquals(StatsHeatmap.NONE, g.dayAt(0, 7))
        assertEquals(StatsHeatmap.NONE, g.dayAt(53, 0))
        assertEquals(0, g.countAt(99, 99))
    }

    @Test
    fun theYearsToChooseFromAreTheYearsWithDaysNewestFirst() {
        val days = listOf(DayStat(day(2024, 5, 1), 1), DayStat(day(2026, 1, 1), 1), DayStat(day(2024, 7, 1), 1))
        assertEquals(listOf(2026, 2024), StatsHeatmap.yearsOf(days))
        assertEquals(emptyList<Int>(), StatsHeatmap.yearsOf(emptyList()))
    }

    @Test
    fun aFutureDayIsNotAYearToChoose() {
        val days = listOf(DayStat(day(2026, 5, 1), 1), DayStat(day(2031, 1, 12), 3), DayStat(day(2026, 12, 30), 1))
        assertEquals("the year of a wrong clock is not offered", listOf(2026), StatsHeatmap.yearsOf(days, today = day(2026, 12, 24)))
        assertEquals(emptyList<Int>(), StatsHeatmap.yearsOf(listOf(DayStat(day(2031, 1, 12), 3)), today = day(2026, 12, 24)))
    }
}

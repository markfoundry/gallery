package com.markfoundry.gallery.domain

import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StatsTextTest {
    private val us = Locale.US

    @Test
    fun sharesAreWholePercentsAndNeverZeroForSomething() {
        assertEquals("50%", StatsText.percent(1, 2))
        assertEquals("33%", StatsText.percent(1, 3))
        assertEquals("<1%", StatsText.percent(1, 1_000))
        assertEquals("100%", StatsText.percent(5, 5))
        assertEquals("0%", StatsText.percent(0, 5))
        assertEquals("0%", StatsText.percent(3, 0))
    }

    @Test
    fun theBusiestHourIsNamedOnlyWhenThereIsATimeToName() {
        assertNull(StatsText.peakHour(List(24) { 0 }))
        assertEquals(18, StatsText.peakHour(List(24) { if (it == 18) 40 else it }))
        assertEquals("Busiest around 18:00", StatsText.peakLine(List(24) { if (it == 18) 40 else it }))
        assertNull(StatsText.peakLine(List(24) { 0 }))
    }

    @Test
    fun theSharesOfAListAddUpToOneHundred() {
        // core-28: 16, 5 and 1 of 22 read 73% + 23% + 5% = 101% when each is rounded alone.
        assertEquals(listOf("73%", "23%", "5%"), listOf(16L, 5L, 1L).map { StatsText.percent(it, 22) })
        assertEquals(listOf("73%", "23%", "4%"), StatsText.percents(listOf(16, 5, 1)))
        assertEquals(listOf("50%", "50%"), StatsText.percents(listOf(1, 1)))
        assertEquals(listOf("34%", "33%", "33%"), StatsText.percents(listOf(1, 1, 1)))
        assertEquals(listOf("100%"), StatsText.percents(listOf(7)))
        assertEquals(listOf("<1%", "99%"), StatsText.percents(listOf(1, 999)))
        assertEquals(listOf("0%", "0%"), StatsText.percents(listOf(0, 0)))
    }

    @Test
    fun theBusiestHourFollowsTheClockTheUserHas() {
        assertEquals("22:00", StatsText.hourLabel(22))
        assertEquals("22:00", StatsText.hourLabel(22, is24Hour = true, locale = us))
        assertEquals("10:00 PM", StatsText.hourLabel(22, is24Hour = false, locale = us))
        assertEquals("12:00 AM", StatsText.hourLabel(0, is24Hour = false, locale = us))
        assertEquals("Busiest around 10:00 PM", StatsText.peakLine(List(24) { if (it == 22) 9 else 0 }, is24Hour = false, locale = us))
        assertEquals("Counts only the 5 of 23 items that carry a time of day", StatsText.hoursNote(5, 23, us))
        assertEquals("All 23 items carry a time of day", StatsText.hoursNote(23, 23, us))
    }

    @Test
    fun theFirstOfEqualHoursWins() {
        assertEquals(5, StatsText.peakHour(List(24) { if (it == 5 || it == 9) 3 else 0 }))
    }

    @Test
    fun streaksAreSaidInDays() {
        assertEquals("1 day", StatsText.days(1))
        assertEquals("12 days", StatsText.days(12))
        assertEquals("1,200 days", StatsText.days(1200, us))
    }

    @Test
    fun aRangeOfDaysIsOneDateWhenItIsOneDay() {
        val a = LocalDate.of(2026, 3, 10).toEpochDay()
        assertEquals("10 Mar 2026", StatsText.dayRange(a, a, us))
        assertEquals("10 Mar to 13 Mar 2026", StatsText.dayRange(a, a + 3, us))
        assertEquals("30 Dec 2025 to 2 Jan 2026", StatsText.dayRange(LocalDate.of(2025, 12, 30).toEpochDay(), LocalDate.of(2026, 1, 2).toEpochDay(), us))
    }

    @Test
    fun aSingleDayHasItsLongForm() {
        assertEquals("24 Dec 2026", StatsText.day(LocalDate.of(2026, 12, 24).toEpochDay(), us))
    }

    @Test
    fun theCameraLineSaysWhereTheReadingIs() {
        assertEquals("Reading camera details 4,200 of 15,306", StatsText.cameraLine(4200, 15306, running = true, locale = us))
        assertEquals("4,200 of 15,306 read. The rest is read while the phone charges.", StatsText.cameraLine(4200, 15306, running = false, locale = us))
        assertNull(StatsText.cameraLine(15306, 15306, running = false, locale = us))
        assertNull(StatsText.cameraLine(0, 0, running = false, locale = us))
    }

    @Test
    fun barsAreAShareOfTheLargestWithAFloorSoASmallYearStillShows() {
        assertEquals(1f, StatsText.barFraction(50, 50), 0.001f)
        assertEquals(0.5f, StatsText.barFraction(25, 50), 0.001f)
        assertEquals(0.04f, StatsText.barFraction(1, 5_000), 0.001f)
        assertEquals(0f, StatsText.barFraction(0, 50), 0.001f)
        assertEquals(0f, StatsText.barFraction(5, 0), 0.001f)
    }

    @Test
    fun theUndatedLineIsPlain() {
        assertEquals("6,306 items have no usable capture date, so they are left out of the charts by date.", StatsText.undatedLine(6306, us))
        assertEquals("1 item has no usable capture date, so it is left out of the charts by date.", StatsText.undatedLine(1, us))
        assertNull(StatsText.undatedLine(0, us))
    }

    @Test
    fun aSliceSurvivesTheScreenBeingRecreated() {
        val slices = listOf(
            StatsSlice.Day(20_000), StatsSlice.Days(20_000, 20_010), StatsSlice.Year(2026), StatsSlice.Folder("DCIM/Camera/", "Camera"),
            StatsSlice.Folder("a|b/", null), StatsSlice.Format("JPEG"), StatsSlice.Hour(7), StatsSlice.Photos, StatsSlice.Videos,
        )
        for (s in slices) assertEquals(s, StatsSlice.decode(s.encode()))
        assertNull(StatsSlice.decode(""))
        assertNull(StatsSlice.decode("nonsense:1"))
        assertNull(StatsSlice.decode("year:abc"))
        assertNull(StatsSlice.decode("folder:%zz"))
        assertNull(StatsSlice.decode("hour:24"))
        assertNull(StatsSlice.decode("days:5:2"))
    }
}

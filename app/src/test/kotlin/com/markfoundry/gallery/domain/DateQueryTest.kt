package com.markfoundry.gallery.domain

import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DateQueryTest {
    /** Thursday 24 Dec 2026. */
    private val today = LocalDate.of(2026, 12, 24)

    private fun matches(filter: DateFilter, date: LocalDate, on: LocalDate = today) = DateQuery.matcher(filter, on, Locale.UK)(ymd(date))

    @Test
    fun presetsCoverWholeDaysAndWeeksFollowTheLocale() {
        assertEquals(today to today, DateQuery.days(DatePreset.TODAY, today, Locale.UK))
        assertEquals(LocalDate.of(2026, 12, 21) to LocalDate.of(2026, 12, 27), DateQuery.days(DatePreset.THIS_WEEK, today, Locale.UK))
        assertEquals(LocalDate.of(2026, 12, 20) to LocalDate.of(2026, 12, 26), DateQuery.days(DatePreset.THIS_WEEK, today, Locale.US))
        assertEquals(LocalDate.of(2026, 11, 1) to LocalDate.of(2026, 11, 30), DateQuery.days(DatePreset.LAST_MONTH, today, Locale.UK))
        assertEquals(LocalDate.of(2025, 1, 1) to LocalDate.of(2025, 12, 31), DateQuery.days(DatePreset.LAST_YEAR, today, Locale.UK))
        assertTrue(matches(DateFilter.Preset(DatePreset.THIS_YEAR), LocalDate.of(2026, 1, 1)))
        assertFalse(matches(DateFilter.Preset(DatePreset.THIS_YEAR), LocalDate.of(2025, 12, 31)))
    }

    @Test
    fun unknownDatesNeverMatch() {
        for (f in listOf(DateFilter.OnThisDay, DateFilter.Year(2026), DateFilter.Preset(DatePreset.LAST_YEAR), DateFilter.Between(LocalDate.MIN, LocalDate.MAX))) {
            assertFalse(f.label, DateQuery.matcher(f, today, Locale.UK)(0))
        }
    }

    @Test
    fun onThisDayIsEarlierYearsOnly() {
        assertTrue(matches(DateFilter.OnThisDay, LocalDate.of(2019, 12, 24)))
        assertFalse(matches(DateFilter.OnThisDay, today))
        assertFalse(matches(DateFilter.OnThisDay, LocalDate.of(2025, 12, 23)))
    }

    @Test
    fun onThisDayAroundTheLeapDay() {
        val leapDay = LocalDate.of(2024, 2, 29)
        // 28 Feb of a common year also shows the 29ths, so they are not skipped for three years.
        assertTrue(matches(DateFilter.OnThisDay, leapDay, on = LocalDate.of(2025, 2, 28)))
        assertTrue(matches(DateFilter.OnThisDay, LocalDate.of(2023, 2, 28), on = LocalDate.of(2025, 2, 28)))
        // In a leap year the 28th and the 29th are their own days.
        assertFalse(matches(DateFilter.OnThisDay, leapDay, on = LocalDate.of(2028, 2, 28)))
        assertTrue(matches(DateFilter.OnThisDay, leapDay, on = LocalDate.of(2028, 2, 29)))
    }

    @Test
    fun rangesIncludeBothEndsInEitherOrder() {
        val f = DateFilter.Between(LocalDate.of(2025, 3, 10), LocalDate.of(2025, 3, 1))
        assertTrue(matches(f, LocalDate.of(2025, 3, 1)))
        assertTrue(matches(f, LocalDate.of(2025, 3, 10)))
        assertFalse(matches(f, LocalDate.of(2025, 3, 11)))
    }

    @Test
    fun suggestionsFromTypedText() {
        assertEquals(listOf(DateFilter.InMonth(2025, 3)), DateQuery.suggest("march 2025", today))
        assertEquals(listOf(DateFilter.InMonth(2025, 3)), DateQuery.suggest("Mar 2025", today))
        // A month alone is the latest one that has begun: March 2026, but December is this month.
        assertEquals(listOf(DateFilter.InMonth(2026, 3)), DateQuery.suggest("march", today))
        assertEquals(listOf(DateFilter.InMonth(2026, 12)), DateQuery.suggest("dec", today))
        assertEquals(listOf(DateFilter.OnDay(LocalDate.of(2024, 12, 25))), DateQuery.suggest("25 dec 2024", today))
        assertEquals(listOf(DateFilter.OnDay(LocalDate.of(2025, 12, 25))), DateQuery.suggest("25th december", today))
        assertEquals(listOf(DateFilter.Year(2024)), DateQuery.suggest("2024", today))
        assertEquals(listOf(DateFilter.Preset(DatePreset.LAST_WEEK)), DateQuery.suggest("last week", today))
        assertEquals(listOf(DateFilter.Preset(DatePreset.LAST_WEEK), DateFilter.Preset(DatePreset.LAST_MONTH), DateFilter.Preset(DatePreset.LAST_YEAR)), DateQuery.suggest("last", today))
        assertEquals(listOf(DateFilter.OnThisDay), DateQuery.suggest("on this d", today))
        assertEquals(listOf(DateFilter.Year(2025), DateFilter.Year(2024)), DateQuery.suggest("202", today, years = listOf(2019, 2024, 2025)))
    }

    @Test
    fun plainWordsAreNotDates() {
        for (q in listOf("", "  ", "beach", "decor", "img_2024", "march beach", "2", "12345", "ma")) {
            assertEquals(q, emptyList<DateFilter>(), DateQuery.suggest(q, today))
        }
    }

    @Test
    fun labelsReadAsDates() {
        assertEquals("March 2025", DateFilter.InMonth(2025, 3).label)
        assertEquals("25 December 2024", DateFilter.OnDay(LocalDate.of(2024, 12, 25)).label)
        assertEquals("1 Mar to 9 March 2025", DateFilter.Between(LocalDate.of(2025, 3, 1), LocalDate.of(2025, 3, 9)).label)
        assertEquals("On this day", DateFilter.OnThisDay.label)
    }

    @Test
    fun encodingRoundTripsAndBadTextIsNoFilter() {
        val all = listOf(
            DateFilter.Preset(DatePreset.YESTERDAY), DateFilter.OnThisDay, DateFilter.Year(1999), DateFilter.InMonth(2025, 11),
            DateFilter.OnDay(LocalDate.of(2024, 2, 29)), DateFilter.Between(LocalDate.of(2020, 1, 1), LocalDate.of(2021, 6, 30)),
        )
        for (f in all) assertEquals(f, DateQuery.decode(DateQuery.encode(f)))
        assertNull(DateQuery.decode(null))
        assertNull(DateQuery.decode("m:2025-13"))
        assertNull(DateQuery.decode("p:SOMEDAY"))
        assertNull(DateQuery.decode("zzz"))
    }
}

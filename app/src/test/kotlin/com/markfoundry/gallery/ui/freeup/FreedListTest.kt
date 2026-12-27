package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.freeup.FreeUpState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FreedListTest {
    private val day = 24L * 60 * 60 * 1000
    private val jan15 = 1_800_000_000_000L

    @Test
    fun theFreedItemsAreGroupedByMonthNewestFirst() {
        val items = listOf(
            record(1, size = 1_000_000, freedAt = jan15 - 40 * day),
            record(2, size = 2_000_000, freedAt = jan15),
            record(3, size = 3_000_000, freedAt = jan15 - day),
        )
        val months = FreedList.months(items, UTC, US)
        assertEquals(listOf("January 2027", "December 2026"), months.map { it.title })
        assertEquals("2 items, 5.0 MB", months[0].line)
        assertEquals("1 item, 1.0 MB", months[1].line)
        assertEquals(listOf("IMG_2.jpg", "IMG_3.jpg"), months[0].rows.map { it.name })
        assertEquals("2.0 MB, freed 15 Jan", months[0].rows[0].detail)
    }

    @Test
    fun aListWithNothingFreedHasNoMonths() {
        assertEquals(emptyList<FreedMonth>(), FreedList.months(emptyList(), UTC, US))
    }

    @Test
    fun sameMonthOfAnotherYearIsAnotherGroup() {
        val a = record(1, freedAt = jan15)
        val b = record(2, freedAt = jan15 - 365 * day)
        assertEquals(2, FreedList.months(listOf(a, b), UTC, US).size)
        assertTrue(FreedList.months(listOf(a, b), UTC, US).map { it.title }.containsAll(listOf("January 2027", "January 2026")))
    }

    @Test
    fun onlyTheRecordsGivenAreListed() {
        // The engine hands over freed records only; the list does not look at anything else.
        assertEquals(FreeUpState.FREED, record(1).state)
        assertEquals(1, FreedList.months(listOf(record(1)), UTC, US).sumOf { it.rows.size })
    }

    @Test
    fun theDaysTheirCopiesWereCheckedAreTheFirstAndTheLastThatSayAnything() {
        val items = listOf(record(1, verifiedAt = 1_799_000_000_000L), record(2, verifiedAt = 0), record(3, verifiedAt = 1_800_000_000_000L), record(4, verifiedAt = 1_799_500_000_000L))
        assertEquals(1_799_000_000_000L..1_800_000_000_000L, FreedList.checked(items))
        assertNull("records with no check say nothing", FreedList.checked(listOf(record(1), record(2))))
        assertNull(FreedList.checked(emptyList()))
    }
}

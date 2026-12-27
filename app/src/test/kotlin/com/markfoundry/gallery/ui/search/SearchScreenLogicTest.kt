package com.markfoundry.gallery.ui.search

import com.markfoundry.gallery.domain.SearchOrder
import com.markfoundry.gallery.domain.Term
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.SortKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchScreenLogicTest {
    @Test
    fun modeFollowsTextFocusAndFilters() {
        assertEquals(SearchMode.START, searchMode("", null, focused = true, filtersActive = false))
        assertEquals(SearchMode.START, searchMode("   ", "old", focused = false, filtersActive = false))
        assertEquals(SearchMode.RESULTS, searchMode("", null, focused = false, filtersActive = true))
        assertEquals(SearchMode.TYPING, searchMode("bea", null, focused = true, filtersActive = false))
        assertEquals(SearchMode.TYPING, searchMode("beach 2", "beach", focused = true, filtersActive = false))
        assertEquals(SearchMode.RESULTS, searchMode("beach ", "beach", focused = true, filtersActive = false))
        assertEquals(SearchMode.RESULTS, searchMode("bea", null, focused = false, filtersActive = false))
    }

    @Test
    fun emptyAndSheetCopy() {
        assertEquals("No results for \"beach\"", noResultsTitle("  beach "))
        assertEquals("No results", noResultsTitle(""))
        assertEquals("Show results", showResultsLabel(null))
        assertEquals("No results", showResultsLabel(0))
        assertEquals("Show 1 result", showResultsLabel(1))
        assertEquals("Show 12 results", showResultsLabel(12))
    }

    @Test
    fun theSheetHasNoCountUntilSomethingIsAsked() {
        // core-6: nothing typed and nothing chosen read "No results" on a disabled button although the library has photos.
        assertNull(sheetCount(emptyList()) { 22 })
        assertEquals(22, sheetCount(listOf(Term.AnyTag)) { 22 })
        assertEquals(0, sheetCount(listOf(Term.AnyTag)) { 0 })
        assertNull(sheetCount(listOf(Term.AnyTag)) { null })
    }

    @Test
    fun resultGridsAreByMonthInTheChosenDirection() {
        val base = AppSettings(sortKey = SortKey.NAME, sortDescending = false, grouping = Granularity.DAY)
        val newest = resultGridSettings(base, SearchOrder.NEWEST)
        assertEquals(SortKey.TAKEN, newest.sortKey)
        assertTrue(newest.sortDescending)
        assertEquals(Granularity.MONTH, newest.grouping)
        assertFalse(resultGridSettings(base, SearchOrder.OLDEST).sortDescending)
        assertEquals(base.columnsPortrait, newest.columnsPortrait)
    }

    @Test
    fun startSectionsStaggerThirtyMsApartUpToTheSixth() {
        assertEquals(listOf(0L, 30L, 60L, 150L, 150L), listOf(0, 1, 2, 5, 9).map(::staggerDelayMs))
        assertEquals(0L, staggerDelayMs(-1))
    }
}

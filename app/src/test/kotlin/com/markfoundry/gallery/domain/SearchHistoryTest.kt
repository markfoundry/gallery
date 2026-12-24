package com.markfoundry.gallery.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchHistoryTest {
    @Test
    fun newestFirstWithoutDuplicatesIgnoringCaseAndSpaces() {
        var h = emptyList<String>()
        h = SearchHistory.add(h, "beach")
        h = SearchHistory.add(h, "dec 2025")
        h = SearchHistory.add(h, "  Beach ")
        assertEquals(listOf("Beach", "dec 2025"), h)
    }

    @Test
    fun blankQueriesAreNotSaved() {
        assertEquals(listOf("a"), SearchHistory.add(listOf("a"), "   "))
    }

    @Test
    fun keepsOnlyTheNewest() {
        val h = (1..15).fold(emptyList<String>()) { acc, i -> SearchHistory.add(acc, "q$i") }
        assertEquals(SearchHistory.MAX, h.size)
        assertEquals("q15", h.first())
        assertEquals("q${15 - SearchHistory.MAX + 1}", h.last())
    }

    @Test
    fun removeOne() {
        assertEquals(listOf("b"), SearchHistory.remove(listOf("A", "b"), "a"))
    }

    @Test
    fun roundTripsAndSurvivesBrokenFiles() {
        val h = listOf("videos", "december 2025", "goa")
        assertEquals(h, SearchHistory.fromJson(SearchHistory.toJson(h)))
        assertEquals(emptyList<String>(), SearchHistory.fromJson(null))
        assertEquals(emptyList<String>(), SearchHistory.fromJson("{}"))
        assertEquals(listOf("a", "b"), SearchHistory.fromJson("""["a", 4, "", "b", "A"]"""))
    }
}

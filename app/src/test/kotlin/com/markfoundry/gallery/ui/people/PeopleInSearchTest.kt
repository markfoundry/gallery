package com.markfoundry.gallery.ui.people

import com.markfoundry.gallery.domain.MediaKind
import com.markfoundry.gallery.domain.SearchIndex
import com.markfoundry.gallery.domain.SearchOrder
import com.markfoundry.gallery.domain.Term
import com.markfoundry.gallery.testItem
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

/** Search by a person's name (design 5.22): their photos join the text matches and obey every other filter. */
class PeopleInSearchTest {
    // Ids 1..6, newest first by id; 3 is a video; 2 is called asha.jpg so it matches the text itself.
    private val items = listOf(
        testItem(1), testItem(2, name = "asha.jpg"), testItem(3, isVideo = true), testItem(4), testItem(5, sizeBytes = 90_000), testItem(6),
    )
    private val index = SearchIndex.build(items, ZoneOffset.UTC)
    private val asha = listOf<Term>(Term.Word("asha"))

    @Test
    fun withoutPeopleItIsPlainSearch() {
        assertEquals(listOf(2L), PeopleInSearch.run(index, asha, SearchOrder.NEWEST, emptySet()).map { it.id })
    }

    @Test
    fun aNameAddsThatPersonsPhotosNewestFirstWithoutDuplicates() {
        val r = PeopleInSearch.run(index, asha, SearchOrder.NEWEST, setOf(5, 2, 4))
        assertEquals(listOf(2L, 4L, 5L), r.map { it.id })
    }

    @Test
    fun otherFiltersStillApplyToThePersonsPhotos() {
        // "asha" + Videos: the person's photos 4 and 5 are not videos; their video 3 is.
        val r = PeopleInSearch.run(index, asha + Term.Kind(MediaKind.VIDEO), SearchOrder.NEWEST, setOf(3, 4, 5))
        assertEquals(listOf(3L), r.map { it.id })
    }

    @Test
    fun orderIsTheSameAsSearch() {
        val oldest = PeopleInSearch.run(index, asha, SearchOrder.OLDEST, setOf(4, 6))
        assertEquals(listOf(6L, 4L, 2L), oldest.map { it.id })
        val largest = PeopleInSearch.run(index, asha, SearchOrder.LARGEST, setOf(4, 5))
        assertEquals(listOf(5L, 4L, 2L), largest.map { it.id })
    }
}

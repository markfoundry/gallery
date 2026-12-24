package com.markfoundry.gallery.domain

import com.markfoundry.gallery.bestTimeMs
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.syntheticLibrary
import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SortingTest {
    private fun ids(list: List<com.markfoundry.gallery.data.MediaItem>) = list.map { it.id }

    @Test
    fun dateTakenNewestFirstAndOldestFirst() {
        val items = listOf(testItem(1, takenMs = 300), testItem(2, takenMs = 100), testItem(3, takenMs = 200))
        assertEquals(listOf(1L, 3L, 2L), ids(Sorting.apply(items, SortKey.TAKEN, descending = true)))
        assertEquals(listOf(2L, 3L, 1L), ids(Sorting.apply(items, SortKey.TAKEN, descending = false)))
    }

    @Test
    fun addedModifiedAndSizeUseTheirOwnFields() {
        val items = listOf(
            testItem(1, addedSec = 10, modifiedSec = 30, sizeBytes = 5),
            testItem(2, addedSec = 30, modifiedSec = 10, sizeBytes = 9),
            testItem(3, addedSec = 20, modifiedSec = 20, sizeBytes = 1),
        )
        assertEquals(listOf(2L, 3L, 1L), ids(Sorting.apply(items, SortKey.ADDED, true)))
        assertEquals(listOf(1L, 3L, 2L), ids(Sorting.apply(items, SortKey.MODIFIED, true)))
        assertEquals(listOf(3L, 1L, 2L), ids(Sorting.apply(items, SortKey.SIZE, false)))
    }

    @Test
    fun tiesBreakByIdSoReloadsKeepTheOrder() {
        val items = listOf(testItem(5, takenMs = 100), testItem(2, takenMs = 100), testItem(9, takenMs = 100))
        assertEquals(listOf(2L, 5L, 9L), ids(Sorting.apply(items, SortKey.TAKEN, false)))
        assertEquals(listOf(9L, 5L, 2L), ids(Sorting.apply(items, SortKey.TAKEN, true)))
    }

    @Test
    fun namesSortNaturallyAndIgnoreCase() {
        val names = listOf("IMG_10.jpg", "img_2.jpg", "IMG_1.jpg", "b.png", "A.png", "IMG_02.jpg")
        val items = names.mapIndexed { i, n -> testItem(i + 1L, name = n) }
        val sorted = Sorting.apply(items, SortKey.NAME, false).map { it.name }
        assertEquals(listOf("A.png", "b.png", "IMG_1.jpg", "img_2.jpg", "IMG_02.jpg", "IMG_10.jpg"), sorted)
        assertEquals(sorted.reversed(), Sorting.apply(items, SortKey.NAME, true).map { it.name })
    }

    @Test
    fun naturalCompareEdgeCases() {
        assertTrue(Sorting.naturalCompare("a", "ab") < 0)
        assertTrue(Sorting.naturalCompare("x9", "x10") < 0)
        assertTrue(Sorting.naturalCompare("x10", "x9") > 0)
        assertTrue(Sorting.naturalCompare("7", "07") < 0)
        assertTrue(Sorting.naturalCompare("0", "00") < 0)
        assertEquals(0, Sorting.naturalCompare("Photo", "photo"))
        assertTrue(Sorting.naturalCompare("", "a") < 0)
        assertTrue(Sorting.naturalCompare("IMG_20261224_090000", "IMG_20261224_100000") < 0)
        // Longer than a Long: compared by length then digit by digit, no overflow.
        assertTrue(Sorting.naturalCompare("n123456789012345678901", "n99999999999999999999") > 0)
    }

    @Test
    fun fiftyThousandItemsSortFast() {
        val lib = syntheticLibrary(50_000).shuffled(kotlin.random.Random(7))
        for (key in SortKey.entries) {
            val best = bestTimeMs { Sorting.apply(lib, key, true) }
            assertTrue("$key took $best ms", best < 600)
        }
        val byName = Sorting.apply(lib, SortKey.NAME, false)
        for (i in 1 until byName.size) assertTrue(Sorting.naturalCompare(byName[i - 1].name, byName[i].name) <= 0)
    }
}

package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.data.LastResult
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.GridDirection
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.syntheticLibrary
import com.markfoundry.gallery.ui.library.TimelineKey
import com.markfoundry.gallery.ui.library.TimelineMemo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The holders that keep a large library's grid work across screens (docs/PERFORMANCE.md). */
class GridMemoTest {
    private val library = syntheticLibrary(2_000)

    @Before
    fun reset() = GridRowsMemo.clear()

    @Test
    fun theSameListGetsTheSameRowsBack() {
        val first = GridRowsMemo.of(library, GridDirection.TOP_DOWN, SortKey.TAKEN, grouped = true)
        val rows = first.rows(Granularity.DAY)
        val again = GridRowsMemo.of(library, GridDirection.TOP_DOWN, SortKey.TAKEN, grouped = true)
        assertSame(first, again)
        assertSame(rows, again.rows(Granularity.DAY))
    }

    @Test
    fun aNewLoadIsANewListEvenWhenEqual() {
        val first = GridRowsMemo.of(library, GridDirection.TOP_DOWN, SortKey.TAKEN, grouped = true)
        val reloaded = library.toList()
        val second = GridRowsMemo.of(reloaded, GridDirection.TOP_DOWN, SortKey.TAKEN, grouped = true)
        assertNotSame(first, second)
        assertEquals(first.rows(Granularity.DAY), second.rows(Granularity.DAY))
    }

    @Test
    fun rowsMatchWhatTheGridBuiltBefore() {
        for (direction in GridDirection.entries) {
            val kept = GridRowsMemo.of(library, direction, SortKey.TAKEN, grouped = true)
            val plain = GridRows(GridOrder.displayed(library, direction), { it.takenMs })
            assertEquals(plain.items, kept.items)
            assertEquals(plain.rows(Granularity.MONTH), kept.rows(Granularity.MONTH))
        }
        // Not grouped, or not a date order: plain tiles.
        assertEquals(false, GridRowsMemo.of(library, GridDirection.TOP_DOWN, SortKey.NAME, grouped = true).dated)
        assertEquals(false, GridRowsMemo.of(library, GridDirection.TOP_DOWN, SortKey.TAKEN, grouped = false).dated)
    }

    @Test
    fun smallListsAndTheVaultAreNotKept() {
        val small = library.take(GridRowsMemo.MIN_ITEMS - 1)
        assertNotSame(GridRowsMemo.of(small, GridDirection.TOP_DOWN, SortKey.TAKEN, true), GridRowsMemo.of(small, GridDirection.TOP_DOWN, SortKey.TAKEN, true))
        assertNotSame(
            GridRowsMemo.of(library, GridDirection.TOP_DOWN, SortKey.TAKEN, true, keep = false),
            GridRowsMemo.of(library, GridDirection.TOP_DOWN, SortKey.TAKEN, true, keep = false),
        )
    }

    @Test
    fun onlyTheLastFewListsAreKept() {
        val lists = List(GridRowsMemo.SIZE + 1) { library.toList() }
        val first = GridRowsMemo.of(lists[0], GridDirection.TOP_DOWN, SortKey.TAKEN, true)
        lists.drop(1).forEach { GridRowsMemo.of(it, GridDirection.TOP_DOWN, SortKey.TAKEN, true) }
        assertNotSame(first, GridRowsMemo.of(lists[0], GridDirection.TOP_DOWN, SortKey.TAKEN, true))
    }

    @Test
    fun warmBuildsTheRowsAhead() {
        GridRowsMemo.warm(library, GridDirection.TOP_DOWN, SortKey.TAKEN, listOf(Granularity.DAY, Granularity.YEAR))
        val rows = GridRowsMemo.of(library, GridDirection.TOP_DOWN, SortKey.TAKEN, true)
        assertSame(rows.rows(Granularity.YEAR), rows.rows(Granularity.YEAR))
    }

    @Test
    fun timelineIsKeptForTheSameLibraryAndSettings() {
        val key = TimelineKey(AppSettings())
        val shown = TimelineMemo.get(library, key)
        assertSame(shown, TimelineMemo.peek(library, key))
        assertSame(shown, TimelineMemo.get(library, key))
        assertNull(TimelineMemo.peek(library.toList(), key))
        val oldestFirst = key.copy(descending = !key.descending)
        assertNull(TimelineMemo.peek(library, oldestFirst))
        assertEquals(shown.reversed(), TimelineMemo.get(library, oldestFirst))
    }

    @Test
    fun lastResultComparesByIdentityAndStamp() {
        var runs = 0
        val sum = LastResult<List<Int>, List<Int>, Int> { a, b -> runs++; a.sum() + b.sum() }
        val a = listOf(1, 2)
        val b = listOf(3)
        assertEquals(6, sum(a, b))
        assertEquals(6, sum(a, b))
        assertEquals(1, runs)
        sum(a.toList(), b)
        assertEquals(2, runs)
        sum(a.toList().also { }, b, stamp = 1)
        assertEquals(3, runs)
    }

    @Test
    fun lastResultPeeksWithoutComputing() {
        var runs = 0
        val sum = LastResult<List<Int>, List<Int>, Int> { a, b -> runs++; a.sum() + b.sum() }
        val a = listOf(1, 2)
        val b = listOf(3)
        assertNull(sum.peek(a, b))
        assertEquals(0, runs)
        sum(a, b, stamp = 7)
        assertEquals(6, sum.peek(a, b, stamp = 7))
        // Another list, another stamp: nothing kept for it, and still nothing computed.
        assertNull(sum.peek(a.toList(), b, stamp = 7))
        assertNull(sum.peek(a, b, stamp = 8))
        assertEquals(1, runs)
    }

    @Test
    fun lastResultPeeksWhileAnotherThreadIsComputing() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val sum = LastResult<List<Int>, List<Int>, Int> { a, b ->
            if (a.size > 1) {
                started.countDown()
                release.await()
            }
            a.sum() + b.sum()
        }
        val a = listOf(1)
        val b = listOf(3)
        sum(a, b)
        val pool = Executors.newFixedThreadPool(2)
        try {
            pool.submit { sum(listOf(5, 6), b) }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            // The main thread asks while the long count holds the lock: it gets the kept answer, not a wait.
            assertEquals(4, pool.submit<Int?> { sum.peek(a, b) }.get(2, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            pool.shutdown()
        }
    }
}

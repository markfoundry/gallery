package com.markfoundry.gallery.data

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dates the user set in Photos, as the library index applies them (design 5.10, owner decision 7). */
class LibraryIndexDatesTest {
    private val now = 1_798_000_000_000L
    private val zone: ZoneId = ZoneId.of("Asia/Kolkata")
    private var dates = DateOverrides.EMPTY
    private val set = 1_500_000_000_000L

    private fun index(store: FakeIndexStore, ms: MediaProvider) =
        LibraryIndex(store, ms, now = { now }, zone = { zone }, overrides = { dates })

    private fun library(n: Int): FakeMediaStore = FakeMediaStore().apply { repeat(n) { insert() } }

    private fun items(index: LibraryIndex): List<MediaItem> = index.snapshot()!!.items

    private fun item(index: LibraryIndex, id: Long) = items(index).single { it.id == id }

    private fun setDate(ms: FakeMediaStore, id: Long, at: Long = set) {
        val r = ms.row(id)!!
        dates = dates.set(listOf(DateKey(r.id, r.relativePath, r.name, r.sizeBytes) to at)).first
    }

    @Test
    fun aDateSetBeforeTheFirstBuildIsAppliedAndSortedIn() {
        val ms = library(20)
        // The fake's lowest id is its newest photo (2023); the date set is in 2017, older than every other.
        val newest = ms.ids().first()
        setDate(ms, newest)
        val index = index(FakeIndexStore(), ms)
        index.sync(Access.FULL)
        val list = items(index)
        assertEquals(newest, list.last().id)
        assertEquals(set, list.last().takenMs)
        assertEquals(DateSource.SET, list.last().dateSource)
    }

    @Test
    fun aChangedDateRegroupsAtOnceWithoutReadingMediaStore() {
        val ms = library(20)
        val store = FakeIndexStore()
        val index = index(store, ms)
        index.sync(Access.FULL)
        val before = index.snapshot()!!
        val reads = ms.fullReads to ms.idPasses
        assertNull("nothing changed yet", index.refreshDates())

        val id = ms.ids().first()
        setDate(ms, id)
        val after = index.refreshDates()
        assertNotNull(after)
        assertTrue(after!!.version > before.version)
        assertEquals(id, after.items.last().id)
        assertEquals(reads, ms.fullReads to ms.idPasses)
        // Only the changed item is a new instance: the grid's whole-list compares stay identity checks.
        val unchanged = before.items.filter { it.id != id }
        assertTrue(unchanged.all { u -> after.items.any { it === u } })
        assertTrue("never written into the index's own rows", store.savedRows.values.none { it.takenMs == set })

        dates = dates.set(listOf(DateKey.of(after.items.last()) to null)).first
        val reset = index.refreshDates()!!
        assertEquals(before.items, reset.items)
        assertEquals(DateSource.TAKEN, reset.items.single { it.id == id }.dateSource)
    }

    @Test
    fun aDateSetBeforeTheIndexIsLoadedWaitsForIt() {
        val ms = library(3)
        val index = index(FakeIndexStore(), ms)
        setDate(ms, ms.ids().first())
        assertNull(index.refreshDates())
        assertNull(index.snapshot())
        index.sync(Access.FULL)
        assertEquals(set, items(index).last().takenMs)
    }

    @Test
    fun datesSurviveRebuildingTheIndex() {
        val ms = library(15)
        val id = ms.ids()[4]
        setDate(ms, id)
        val store = FakeIndexStore()
        val index = index(store, ms)
        index.sync(Access.FULL)
        index.sync(Access.FULL, rebuild = true)
        assertEquals(1, store.clears)
        assertEquals(set, item(index, id).takenMs)
    }

    @Test
    fun datesSurviveADamagedIndexAndANewStart() {
        val ms = library(15)
        val id = ms.ids()[4]
        setDate(ms, id)
        val store = FakeIndexStore()
        index(store, ms).sync(Access.FULL)
        assertEquals("a new start shows the saved copy with the date", set, index(store, ms).cached(Access.FULL)!!.items.single { it.id == id }.takenMs)
        store.corrupt = true
        val next = index(store, ms)
        assertNull(next.cached(Access.FULL))
        next.sync(Access.FULL)
        assertEquals(set, item(next, id).takenMs)
    }

    @Test
    fun aDateFollowsTheFileWhenMediaStoreGivesItANewId() {
        val ms = library(10)
        val old = ms.ids()[3]
        val name = ms.row(old)!!.name
        setDate(ms, old)
        val index = index(FakeIndexStore(), ms)
        index.sync(Access.FULL)
        ms.rebuildDatabase()
        index.sync(Access.FULL)
        val moved = items(index).single { it.name == name }
        assertTrue(moved.id != old)
        assertEquals(set, moved.takenMs)
        assertEquals(DateSource.SET, moved.dateSource)
        // The id the date was set under now names another file: that one keeps its own date.
        items(index).singleOrNull { it.id == old }?.let { other ->
            assertEquals(DateSource.TAKEN, other.dateSource)
        }
    }

    @Test
    fun aDateIsKeptThroughAChangeOfTheFileAndASyncOfOtherRows() {
        val ms = library(10)
        val id = ms.ids()[2]
        setDate(ms, id)
        val index = index(FakeIndexStore(), ms)
        index.sync(Access.FULL)
        ms.rewrite(id) // rotated in place: new size and time, same id and name
        ms.favorite(ms.ids()[5], true)
        index.sync(Access.FULL)
        assertEquals(set, item(index, id).takenMs)
    }

    @Test
    fun aDateSetPhotoIsNotQueuedForItsExifDate() {
        val ms = FakeMediaStore()
        val id = ms.insert(name = "DSC01234.JPG", takenMs = 0, modifiedSec = 1_750_000_000L)
        val index = index(FakeIndexStore(), ms)
        index.sync(Access.FULL)
        assertEquals(1, index.exifJobs(10).size)
        setDate(ms, id)
        index.refreshDates()
        assertTrue(index.exifJobs(10).isEmpty())
    }

    @Test
    fun withNoDatesSetTheIndexBehavesAsBefore() {
        val ms = library(30)
        val plain = LibraryIndex(FakeIndexStore(), ms, now = { now }, zone = { zone })
        plain.sync(Access.FULL)
        val withStore = index(FakeIndexStore(), ms)
        withStore.sync(Access.FULL)
        assertEquals(ms.truth(now, zone), items(plain))
        assertEquals(items(plain), items(withStore))
        val snap = withStore.snapshot()
        assertNull(withStore.refreshDates())
        assertSame(snap!!.items, withStore.snapshot()!!.items)
    }
}

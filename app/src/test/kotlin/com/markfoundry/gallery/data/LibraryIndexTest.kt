package com.markfoundry.gallery.data

import com.markfoundry.gallery.bestTimeMs
import java.time.ZoneId
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The library index against a fake MediaStore: every sync must end equal to a full read, whatever happened. */
class LibraryIndexTest {
    private val now = 1_798_000_000_000L
    private var zone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val logs: MutableList<String> = Collections.synchronizedList(ArrayList())

    private fun index(store: FakeIndexStore, ms: MediaProvider) = LibraryIndex(store, ms, now = { now }, zone = { zone }, log = { m, _ -> logs += m })

    private fun library(n: Int): FakeMediaStore = FakeMediaStore().apply { repeat(n) { insert() } }

    private fun done(r: SyncResult): SyncResult.Done = r as? SyncResult.Done ?: error("sync failed: ${(r as SyncResult.Failed).reason}")

    private fun items(index: LibraryIndex): List<MediaItem> = index.snapshot()!!.items

    /** The screens' list equals a full read, and so does what is saved for the next start. */
    private fun assertMatches(index: LibraryIndex, ms: FakeMediaStore, store: FakeIndexStore) {
        assertEquals(ms.truth(now, zone), items(index))
        assertEquals(ms.ids(), store.savedRows.keys.sorted())
        for (id in ms.ids()) assertEquals(ms.row(id), store.savedRows[id]!!.fromStore())
    }

    @Test
    fun theFirstSyncReadsEverythingAndSavesIt() {
        val ms = library(50)
        val store = FakeIndexStore()
        val index = index(store, ms)
        assertNull(index.cached(Access.FULL))
        val r = done(index.sync(Access.FULL))
        assertEquals(SyncKind.FULL, r.kind)
        assertTrue(r.snapshot.confirmed)
        assertEquals(1, ms.fullReads)
        assertEquals(listOf(VolumeStamp("external_primary", "v1", ms.generation)), store.savedMeta!!.volumes)
        assertMatches(index, ms, store)
    }

    @Test
    fun aChangeIsFetchedAloneNotByAFullRead() {
        val ms = library(200)
        val store = FakeIndexStore()
        val index = index(store, ms)
        index.sync(Access.FULL)
        val added = ms.insert()
        ms.favorite(7, true)
        ms.rewrite(9)
        val r = done(index.sync(Access.FULL))
        assertEquals(SyncKind.INCREMENTAL, r.kind)
        assertEquals(3, r.changed)
        assertEquals(1, ms.fullReads)
        assertEquals(3, ms.fetchedRows)
        assertTrue(items(index).any { it.id == added })
        assertTrue(items(index).first { it.id == 7L }.favorite)
        assertMatches(index, ms, store)
    }

    @Test
    fun deletedAndTrashedRowsLeaveAndRestoredOnesComeBack() {
        val ms = library(30)
        val store = FakeIndexStore()
        val index = index(store, ms)
        index.sync(Access.FULL)
        ms.delete(3)
        ms.trash(4)
        index.sync(Access.FULL)
        assertFalse(items(index).any { it.id == 3L || it.id == 4L })
        assertMatches(index, ms, store)
        ms.restore(4)
        assertEquals(SyncKind.INCREMENTAL, done(index.sync(Access.FULL)).kind)
        assertTrue(items(index).any { it.id == 4L })
        assertMatches(index, ms, store)
        assertEquals(1, ms.fullReads)
    }

    @Test
    fun aPendingFileAppearsWhenItIsPublished() {
        val ms = library(10)
        val store = FakeIndexStore()
        val index = index(store, ms)
        val shot = ms.insert(isPending = true)
        index.sync(Access.FULL)
        assertFalse(items(index).any { it.id == shot })
        ms.publishPending(shot)
        index.sync(Access.FULL)
        assertTrue(items(index).any { it.id == shot })
        assertMatches(index, ms, store)
    }

    @Test
    fun nothingChangedKeepsTheSameListAndVersion() {
        val ms = library(40)
        val store = FakeIndexStore()
        val index = index(store, ms)
        val first = done(index.sync(Access.FULL)).snapshot
        val again = done(index.sync(Access.FULL))
        assertEquals(SyncKind.UNCHANGED, again.kind)
        assertSame(first.items, again.snapshot.items)
        assertEquals(first.version, again.snapshot.version)
        assertEquals(0, ms.fetchedRows)
    }

    @Test
    fun unchangedItemsKeepTheirInstancesAcrossAChange() {
        val ms = library(40)
        val index = index(FakeIndexStore(), ms)
        val before = done(index.sync(Access.FULL)).snapshot.items.associateBy { it.id }
        ms.favorite(5, true)
        val after = done(index.sync(Access.FULL)).snapshot.items
        for (item in after) if (item.id != 5L) assertSame(before[item.id], item)
    }

    @Test
    fun theSavedIndexShowsAtOnceButIsNotConfirmedUntilSynced() {
        val ms = library(60)
        val store = FakeIndexStore()
        index(store, ms).sync(Access.FULL)
        // Changes while the app was not running.
        ms.delete(10)
        val added = ms.insert()
        ms.favorite(20, true)
        val next = index(store, ms)
        val cached = next.cached(Access.FULL)
        assertNotNull(cached)
        assertFalse(cached!!.confirmed)
        assertSame(cached, next.cachedNow)
        assertEquals(60, cached.items.size)
        val r = done(next.sync(Access.FULL))
        assertEquals(SyncKind.INCREMENTAL, r.kind)
        assertTrue(r.snapshot.confirmed)
        assertTrue(r.snapshot.version > cached.version)
        assertTrue(r.snapshot.items.any { it.id == added })
        assertMatches(next, ms, store)
        assertEquals(1, ms.fullReads)
    }

    @Test
    fun theSavedIndexNeedsFullAccessAndTheSameMediaStore() {
        val ms = library(20)
        val store = FakeIndexStore()
        index(store, ms).sync(Access.FULL)
        assertNull(index(store, ms).cached(Access.PARTIAL))
        // Another volume (an SD card): not shown, but kept.
        ms.volumeNames = listOf("external_primary", "1234-5678")
        assertNull(index(store, ms).cached(Access.FULL))
        assertEquals(20, store.savedRows.size)
        ms.volumeNames = listOf("external_primary")
        // MediaStore rebuilt: its ids mean other files, so the saved rows go.
        ms.rebuildDatabase()
        assertNull(index(store, ms).cached(Access.FULL))
        assertTrue(store.savedRows.isEmpty())
    }

    @Test
    fun aPartialAccessIndexIsNeverShownFromTheSavedCopy() {
        val ms = library(20)
        val store = FakeIndexStore()
        index(store, ms).sync(Access.PARTIAL)
        assertNull(index(store, ms).cached(Access.FULL))
        assertNull(index(store, ms).cached(Access.PARTIAL))
    }

    @Test
    fun aNewMediaStoreVersionReadsEverythingAgain() {
        val ms = library(30)
        val store = FakeIndexStore()
        val index = index(store, ms)
        index.sync(Access.FULL)
        ms.rebuildDatabase()
        assertEquals(SyncKind.FULL, done(index.sync(Access.FULL)).kind)
        assertMatches(index, ms, store)
    }

    @Test
    fun aDamagedSavedIndexIsRebuilt() {
        val ms = library(30)
        val store = FakeIndexStore()
        index(store, ms).sync(Access.FULL)
        store.corrupt = true
        val next = index(store, ms)
        assertNull(next.cached(Access.FULL))
        assertEquals(1, store.clears)
        assertEquals(SyncKind.FULL, done(next.sync(Access.FULL)).kind)
        assertMatches(next, ms, store)
    }

    @Test
    fun aGenerationThatWentBackReadsEverythingAgain() {
        val ms = library(30)
        val store = FakeIndexStore()
        val index = index(store, ms)
        index.sync(Access.FULL)
        ms.generation = 5 // wrapped or reset, same version
        ms.insert()
        assertEquals(SyncKind.FULL, done(index.sync(Access.FULL)).kind)
        assertMatches(index, ms, store)
        // From the new generation on, diffs work again.
        ms.insert()
        assertEquals(SyncKind.INCREMENTAL, done(index.sync(Access.FULL)).kind)
        assertMatches(index, ms, store)
    }

    @Test
    fun aRowTheDiffShouldHaveSeenMakesItReadEverything() {
        val ms = library(30)
        val store = FakeIndexStore()
        val index = index(store, ms)
        index.sync(Access.FULL)
        // A row with a generation from before the last sync that the index never got: the diff cannot be trusted.
        val late = ms.insert()
        ms.update(late) { it }
        val lost = LibraryIndex(FakeIndexStore().apply { replace(store.savedRows.values, store.savedMeta!!.copy(volumes = ms.volumes()!!)) }, ms, now = { now }, zone = { zone })
        lost.cached(Access.FULL)
        val r = done(lost.sync(Access.FULL))
        assertEquals(SyncKind.FULL, r.kind)
        assertEquals(ms.truth(now, zone), r.snapshot.items)
    }

    @Test
    fun partialAccessReadsEverythingEveryTime() {
        val ms = library(20)
        val index = index(FakeIndexStore(), ms)
        index.sync(Access.PARTIAL)
        ms.insert()
        assertEquals(SyncKind.FULL, done(index.sync(Access.PARTIAL)).kind)
        assertEquals(2, ms.fullReads)
        assertEquals(ms.truth(now, zone), items(index))
    }

    @Test
    fun goingFromPartialToFullAccessReadsEverything() {
        val ms = library(20)
        val index = index(FakeIndexStore(), ms)
        index.sync(Access.PARTIAL)
        assertEquals(SyncKind.FULL, done(index.sync(Access.FULL)).kind)
        assertEquals(SyncKind.UNCHANGED, done(index.sync(Access.FULL)).kind)
    }

    @Test
    fun aFailedReadKeepsTheLastState() {
        val ms = library(20)
        val index = index(FakeIndexStore(), ms)
        val before = done(index.sync(Access.FULL)).snapshot
        ms.failing = true
        assertTrue(index.sync(Access.FULL) is SyncResult.Failed)
        assertSame(before.items, items(index))
        ms.failing = false
        ms.insert()
        assertEquals(SyncKind.INCREMENTAL, done(index.sync(Access.FULL)).kind)
    }

    @Test
    fun aFirstBuildThatFailsShowsNothing() {
        val ms = library(20).apply { failing = true }
        val index = index(FakeIndexStore(), ms)
        assertTrue(index.sync(Access.FULL) is SyncResult.Failed)
        assertNull(index.snapshot())
    }

    @Test
    fun aFailedWriteSavesEverythingOnTheNextOne() {
        val ms = library(20)
        val store = FakeIndexStore()
        val index = index(store, ms)
        index.sync(Access.FULL)
        store.failWrites = true
        ms.insert()
        done(index.sync(Access.FULL))
        assertEquals(ms.truth(now, zone), items(index))
        store.failWrites = false
        ms.favorite(2, true)
        val replaces = store.replaces
        index.sync(Access.FULL)
        assertEquals(replaces + 1, store.replaces)
        assertMatches(index, ms, store)
    }

    @Test
    fun aFirstBuildShowsItsFirstRowsAndCountsWhatItReads() {
        val ms = library(LibraryIndex.FIRST_WINDOW * 3)
        val windows = ArrayList<IndexSnapshot>()
        val progress = ArrayList<Pair<Int, Int>>()
        val listener = object : IndexListener {
            override fun onWindow(snapshot: IndexSnapshot) {
                windows += snapshot
            }

            override fun onProgress(read: Int, total: Int) {
                progress += read to total
            }
        }
        val index = index(FakeIndexStore(), ms)
        val r = done(index.sync(Access.FULL, listener))
        assertEquals(1, windows.size)
        assertEquals(LibraryIndex.FIRST_WINDOW, windows[0].items.size)
        assertFalse(windows[0].confirmed)
        assertFalse(windows[0].complete)
        assertTrue(r.snapshot.version > windows[0].version)
        assertEquals(ms.liveCount to ms.liveCount, progress.last())
        assertTrue(progress.all { it.second == ms.liveCount })
        // A later full read has a grid to keep: no window.
        ms.rebuildDatabase()
        index.sync(Access.FULL, listener)
        assertEquals(1, windows.size)
    }

    @Test
    fun rebuildStartsANewFileAndKeepsTheList() {
        val ms = library(30)
        val store = FakeIndexStore()
        val index = index(store, ms)
        val before = done(index.sync(Access.FULL)).snapshot
        val r = done(index.sync(Access.FULL, rebuild = true))
        assertEquals(SyncKind.FULL, r.kind)
        assertEquals(1, store.clears)
        assertSame(before.items, r.snapshot.items)
        assertMatches(index, ms, store)
    }

    @Test
    fun forgetDropsEverythingHereAndOnDisk() {
        val ms = library(10)
        val store = FakeIndexStore()
        val index = index(store, ms)
        index.sync(Access.FULL)
        index.forget()
        assertNull(index.snapshot())
        assertTrue(store.savedRows.isEmpty())
        assertNull(store.savedMeta)
        assertNull(index(store, ms).cached(Access.FULL))
    }

    @Test
    fun aNewTimeZoneResolvesNameDatesAgain() {
        val ms = FakeMediaStore()
        ms.insert(name = "IMG_20240115_123456.jpg", takenMs = 0, modifiedSec = 1_750_000_000L)
        val index = index(FakeIndexStore(), ms)
        index.sync(Access.FULL)
        val india = items(index).single().takenMs
        zone = ZoneId.of("Europe/London")
        index.sync(Access.FULL)
        assertEquals(ms.truth(now, zone), items(index))
        assertEquals(india + (5 * 60 + 30) * 60_000L, items(index).single().takenMs)
    }

    @Test
    fun verifyFindsWhatTheDiffMissedAndHeals() {
        val ms = library(40)
        val store = FakeIndexStore()
        val index = index(store, ms)
        index.sync(Access.FULL)
        assertTrue(index.verify(Access.FULL)!!.ok)
        // A store that changes a row without moving its generation: the diff cannot see it, the check can.
        ms.forgetGenerationOnUpdate = true
        ms.favorite(12, true)
        index.sync(Access.FULL)
        assertFalse(items(index).first { it.id == 12L }.favorite)
        val v = index.verify(Access.FULL)!!
        assertFalse(v.ok)
        assertEquals(1, v.differing)
        assertEquals(0, v.missing)
        assertEquals(0, v.phantom)
        assertMatches(index, ms, store)
        assertTrue(index.verify(Access.FULL)!!.ok)
    }

    @Test
    fun versionsOnlyGrow() {
        val ms = library(30)
        val store = FakeIndexStore()
        index(store, ms).sync(Access.FULL)
        val index = index(store, ms)
        var last = index.cached(Access.FULL)!!.version
        repeat(20) { step ->
            if (step % 3 == 0) ms.insert() else ms.favorite((step % 20 + 1).toLong(), step % 2 == 0)
            val v = done(index.sync(Access.FULL)).snapshot.version
            assertTrue(v >= last)
            last = v
        }
    }

    @Test
    fun randomChangesAlwaysEndEqualToAFullRead() {
        for (seed in 1..5) {
            val rnd = Random(seed)
            val ms = library(80)
            val store = FakeIndexStore()
            var index = index(store, ms)
            index.sync(Access.FULL)
            val trashed = ArrayList<Long>()
            val pending = ArrayList<Long>()
            repeat(400) { step ->
                val ids = ms.ids()
                when (rnd.nextInt(10)) {
                    0, 1 -> ms.insert()
                    2 -> if (ids.isNotEmpty()) ms.delete(ids.random(rnd))
                    3 -> if (ids.isNotEmpty()) ids.random(rnd).also { ms.trash(it); trashed += it }
                    4 -> if (trashed.isNotEmpty()) ms.restore(trashed.removeAt(rnd.nextInt(trashed.size)))
                    5 -> if (ids.isNotEmpty()) ms.favorite(ids.random(rnd), rnd.nextBoolean())
                    6 -> if (ids.isNotEmpty()) ms.rewrite(ids.random(rnd))
                    7 -> pending += ms.insert(isPending = true)
                    8 -> if (pending.isNotEmpty()) ms.publishPending(pending.removeAt(0))
                    else -> if (rnd.nextInt(20) == 0) index = index(store, ms).also { it.cached(Access.FULL) } // app restart
                }
                if (step % 4 == 0) {
                    done(index.sync(Access.FULL))
                    assertMatches(index, ms, store)
                }
            }
            done(index.sync(Access.FULL))
            assertMatches(index, ms, store)
            assertTrue("seed $seed read everything ${ms.fullReads} times", ms.fullReads <= 2)
        }
    }

    @Test
    fun syncsFromManyThreadsWhileTheStoreChangesEndEqualToAFullRead() {
        val ms = library(300)
        val locked = LockedProvider(ms)
        val store = FakeIndexStore()
        val index = LibraryIndex(store, locked, now = { now }, zone = { zone })
        index.sync(Access.FULL)
        val failure = AtomicReference<Throwable?>(null)
        val start = CountDownLatch(1)
        val threads = List(4) {
            Thread {
                try {
                    start.await()
                    var last = 0L
                    repeat(60) {
                        val r = index.sync(Access.FULL)
                        val v = (r as SyncResult.Done).snapshot.version
                        check(v >= last) { "version went from $last to $v" }
                        last = v
                    }
                } catch (t: Throwable) {
                    failure.set(t)
                }
            }.apply { start() }
        }
        start.countDown()
        val rnd = Random(7)
        repeat(300) {
            synchronized(locked) {
                val ids = ms.ids()
                when (rnd.nextInt(4)) {
                    0 -> ms.insert()
                    1 -> ms.delete(ids.random(rnd))
                    2 -> ms.favorite(ids.random(rnd), rnd.nextBoolean())
                    else -> ms.trash(ids.random(rnd))
                }
            }
        }
        threads.forEach { it.join() }
        failure.get()?.let { throw it }
        done(index.sync(Access.FULL))
        assertMatches(index, ms, store)
    }

    @Test
    fun fiftyThousandItemsSyncWithinBounds() {
        val ms = library(50_000)
        val store = FakeIndexStore()
        val first = index(store, ms)
        done(first.sync(Access.FULL))
        // A start: the saved index read, then a sync that finds 100 changes and 50 deletions.
        val startMs = bestTimeMs(runs = 2) { index(store, ms).cached(Access.FULL) }
        var round = 0
        val syncMs = bestTimeMs(runs = 2) {
            round++
            repeat(100) { ms.favorite((it + 1 + round * 100).toLong(), round % 2 == 0) }
            repeat(50) { ms.delete((40_000 + it + round * 50).toLong()) }
            val r = done(first.sync(Access.FULL))
            check(r.kind == SyncKind.INCREMENTAL)
        }
        assertMatches(first, ms, store)
        assertTrue("saved index of 50k read in $startMs ms", startMs < 3_000)
        assertTrue("50k sync with 150 changes took $syncMs ms", syncMs < 1_500)
    }

    /** [ms] behind one lock, so the test thread can change it while syncs read it. */
    private class LockedProvider(private val ms: FakeMediaStore) : MediaProvider {
        override fun volumes() = synchronized(this) { ms.volumes() }
        override fun readAll(window: Int, onWindow: (List<IndexRow>) -> Unit, onProgress: (Int, Int) -> Unit) = synchronized(this) { ms.readAll(window, onWindow, onProgress) }
        override fun generations() = synchronized(this) { ms.generations() }
        override fun rows(ids: LongArray) = synchronized(this) { ms.rows(ids) }
    }
}

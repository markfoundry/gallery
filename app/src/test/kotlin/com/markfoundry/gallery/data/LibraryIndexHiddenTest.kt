package com.markfoundry.gallery.data

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Untyped rows (docs/FORMATS.md) in the index: shown like any photo, through the Files table; hidden ones (a
 * `.nomedia` folder) kept for the sync but never shown, and never a reason for another full read.
 */
class LibraryIndexHiddenTest {
    private val now = 1_798_000_000_000L
    private val zone = ZoneId.of("Asia/Kolkata")

    private fun index(store: FakeIndexStore, ms: MediaProvider) = LibraryIndex(store, ms, now = { now }, zone = { zone }, log = { _, _ -> })

    private fun done(r: SyncResult): SyncResult.Done = r as? SyncResult.Done ?: error("sync failed: ${(r as SyncResult.Failed).reason}")

    @Test
    fun hiddenRowsAreIndexedButNeverShownAndCostNoFullRead() {
        val ms = FakeMediaStore().apply { repeat(20) { insert() } }
        val heic = ms.insert(name = "a.heic", mime = "image/heic")
        ms.update(heic) { it.copy(untyped = true) }
        val secret = ms.insert(name = "b.heic", mime = "image/heic")
        ms.update(secret) { it.copy(untyped = true, hidden = true) }
        val store = FakeIndexStore()
        val index = index(store, ms)
        done(index.sync(Access.FULL))
        val shown = index.snapshot()!!.items
        assertEquals(ms.truth(now, zone), shown)
        assertTrue(shown.first { it.id == heic }.untyped)
        assertFalse(shown.any { it.id == secret })
        // The hidden row is saved, so the next id pass finds nothing new.
        assertTrue(secret in store.savedRows.keys)
        repeat(3) { assertEquals(SyncKind.UNCHANGED, done(index.sync(Access.FULL)).kind) }
        assertEquals(1, ms.fullReads)
        assertEquals(0, ms.fetchedRows)
    }

    @Test
    fun aRowThatBecomesHiddenLeavesTheGridAndComesBackWhenShownAgain() {
        val ms = FakeMediaStore().apply { repeat(10) { insert() } }
        val id = ms.insert(name = "c.mkv", video = true, mime = "video/x-matroska")
        ms.update(id) { it.copy(untyped = true) }
        val index = index(FakeIndexStore(), ms)
        done(index.sync(Access.FULL))
        assertTrue(index.snapshot()!!.items.first { it.id == id }.isVideo)
        ms.update(id) { it.copy(hidden = true) }
        done(index.sync(Access.FULL))
        assertFalse(index.snapshot()!!.items.any { it.id == id })
        ms.update(id) { it.copy(hidden = false) }
        done(index.sync(Access.FULL))
        assertEquals(ms.truth(now, zone), index.snapshot()!!.items)
    }

    @Test
    fun aSavedIndexWithHiddenRowsStartsWithoutThem() {
        val ms = FakeMediaStore().apply { repeat(5) { insert() } }
        val id = ms.insert(name = "d.heic", mime = "image/heic")
        ms.update(id) { it.copy(untyped = true, hidden = true) }
        val store = FakeIndexStore()
        done(index(store, ms).sync(Access.FULL))
        // A new process reads the saved file first.
        val again = index(store, ms)
        val cached = again.cached(Access.FULL)!!
        assertFalse(cached.items.any { it.id == id })
        assertEquals(5, cached.items.size)
    }
}

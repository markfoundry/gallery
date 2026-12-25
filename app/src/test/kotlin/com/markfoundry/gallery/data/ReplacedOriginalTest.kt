package com.markfoundry.gallery.data

import com.markfoundry.gallery.ml.ScanRules
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A replaced original (owner request 12-25) keeps its MediaStore id, name and folder; its size, modified time and
 * generation move. Everything the app keeps about it must follow: the index row, the date set in Photos, and the
 * Cleanup and People records, which must be redone for the new pixels.
 */
class ReplacedOriginalTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private var dates = DateOverrides.EMPTY

    private fun index(ms: FakeMediaStore) = LibraryIndex(FakeIndexStore(), ms, now = { 1_798_000_000_000L }, zone = { zone }, overrides = { dates })

    @Test
    fun theIndexRowTakesTheNewSizeAndTimeUnderTheSameIdWithoutAFullRead() {
        val ms = FakeMediaStore().apply { repeat(50) { insert() } }
        val index = index(ms)
        index.sync(Access.FULL)
        val before = index.snapshot()!!.items.first { it.id == 9L }
        ms.rewrite(9)
        val r = index.sync(Access.FULL) as SyncResult.Done
        assertEquals(SyncKind.INCREMENTAL, r.kind)
        assertEquals(1, r.changed)
        val after = index.snapshot()!!.items.first { it.id == 9L }
        assertEquals(before.id, after.id)
        assertEquals(before.name, after.name)
        assertEquals(before.relativePath, after.relativePath)
        assertNotEquals(before.sizeBytes, after.sizeBytes)
        assertNotEquals(before.modifiedSec, after.modifiedSec)
        // The viewer keys its full picture by modifiedSec: a new one loads the new pixels.
        assertTrue(after.modifiedSec > before.modifiedSec)
    }

    @Test
    fun aDateSetInPhotosFollowsTheReplacedFile() {
        val ms = FakeMediaStore().apply { repeat(5) { insert() } }
        val index = index(ms)
        index.sync(Access.FULL)
        val item = index.snapshot()!!.items.first { it.id == 3L }
        val set = 1_600_000_000_000L
        dates = DateOverrides.EMPTY.set(listOf(DateKey.of(item) to set)).first
        index.refreshDates()
        ms.rewrite(3)
        index.sync(Access.FULL)
        val after = index.snapshot()!!.items.first { it.id == 3L }
        // Same id, name and folder (an edit in place, SameFile.byId): the date the user set stays.
        assertEquals(set, after.takenMs)
        assertEquals(DateSource.SET, after.dateSource)
    }

    @Test
    fun cleanupAndPeopleRedoAReplacedPhoto() {
        val item = com.markfoundry.gallery.testItem(4)
        val record = HashRecord(item.id, generation = 100, size = item.sizeBytes, modifiedSec = item.modifiedSec, sha256 = "old")
        assertTrue(ScanDiff.isFresh(record, item, generation = 100))
        // The replace: new size, new time, new generation (or only the time and generation, same size by chance).
        val replaced = item.copy(sizeBytes = item.sizeBytes + 10, modifiedSec = item.modifiedSec + 60)
        assertFalse(ScanDiff.isFresh(record, replaced, generation = 101))
        assertFalse(ScanDiff.isFresh(record, item.copy(modifiedSec = item.modifiedSec + 60), generation = 101))
        // People keys a scan by the file's modified time: the new pixels are scanned again.
        assertNotEquals(ScanRules.version(item), ScanRules.version(replaced))
    }
}

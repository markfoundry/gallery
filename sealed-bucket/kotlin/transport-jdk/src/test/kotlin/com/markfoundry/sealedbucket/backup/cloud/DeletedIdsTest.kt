package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.cloud.library.CloudReader
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryIndex
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows
import com.markfoundry.sealedbucket.backup.cloud.library.SegmentCache
import com.markfoundry.sealedbucket.domain.BackupArrangement
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What a run makes of an id another device deleted from the backup (spec/CLOUD_DELETE.md section 3.6): a tombstone later than the id's entries takes it
 * out of the entries a reader sees, an object of it that is gone is no loss, and one still in the bucket is never made into an entry again. The real
 * engine and target against the signature-checking fake; the tombstone is put into the bucket as another device's writer leaves it.
 */
class DeletedIdsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val phone = MemoryPhone()
    private val ledger = MemoryLedger()
    private var clock = 1_800_000_000_000L
    private val day = 24L * 3_600_000
    private val later = 1_900_000_000_000L

    private val readers = ArrayList<CloudReader>()

    @After
    fun stop() {
        readers.forEach { it.close() }
        rig.close()
    }

    private fun engine(target: BucketBackupTarget = rig.target()) = BackupEngine(target, ledger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }

    /** The cloud library of a phone that kept nothing. */
    private fun library(): LibraryIndex {
        val reader = rig.reader().also { readers += it }
        return LibraryIndex(reader, SegmentCache(File(tmp.newFolder(), SegmentCache.ROOT), reader.stamp) { 10L shl 30 }, now = { rig.nowMs })
    }

    private fun ids(rows: LibraryRows) = (0 until rows.size).map { rows.id(it) }.toSet()

    @Test
    fun anIdWithALaterTombstoneIsNoEntryOfTheReadAndIsListedAsDeleted() {
        val a = phone.add(1, size = 400)
        val b = phone.add(2, size = 400)
        engine().run(listOf(a, b))
        rig.putSegment(rig.tombstone(rig.idOf(a), later, later + 30 * day))
        val read = rig.index().read()
        assertEquals(listOf(rig.idOf(b)), read.entries.map { it.id })
        assertEquals(listOf(rig.idOf(a)), read.deleted.map { it.tombstone.id })
        assertEquals("the entry shown is kept for the list of deleted items", rig.idOf(a), read.deleted.single().entry?.id)
        assertEquals("a tombstone is neither damage nor a line this reader skips", 0, read.badLines + read.newer)
        assertTrue(read.raisesMarker)
    }

    @Test
    fun aTombstoneNoLaterThanTheEntryAndADamagedOneDeleteNothing() {
        val a = phone.add(1, size = 400)
        engine().run(listOf(a))
        val at = rig.index().read().entries.single().atMs
        // A tie goes to the entry; a `pa` below `at` is a damaged tombstone.
        rig.putSegment(rig.tombstone(rig.idOf(a), at, at + 30 * day), rig.tombstone(rig.idOf(a), later, later - 1))
        val read = rig.index().read()
        assertEquals(listOf(rig.idOf(a)), read.entries.map { it.id })
        assertEquals(0, read.deleted.size)
        assertEquals(1, read.badLines)
        assertEquals(1, read.damagedTombstones)
    }

    @Test
    fun anObjectOfADeletedIdThatIsGoneIsNoLoss() {
        val a = phone.add(1, size = 400)
        val b = phone.add(2, size = 400)
        engine().run(listOf(a, b))
        rig.putSegment(rig.tombstone(rig.idOf(a), later, later))
        // Erased by another device's purge.
        rig.server.objects.remove("o/" + rig.idOf(a))
        rig.server.objects.remove("t/" + rig.idOf(a))
        rig.nowMs += 8 * day
        val r = engine().run(listOf(b))
        assertEquals("an erased object of a deleted id is not missing", 0, r.lost)
        assertEquals(0, rig.state().lostIds().size)
        // The same bucket with a live id's object gone still says so: the check looked.
        rig.server.objects.remove("o/" + rig.idOf(b))
        rig.nowMs += 8 * day
        assertEquals(1, engine().run(emptyList()).lost)
    }

    @Test
    fun anObjectOfADeletedIdStillInTheBucketIsNotMadeIntoAnEntryAgain() {
        val a = phone.add(1, size = 400)
        engine().run(listOf(a))
        rig.putSegment(rig.tombstone(rig.idOf(a), later, later + 30 * day))
        assertTrue("held: its object is kept", rig.objectKeys().contains("o/" + rig.idOf(a)))
        val segments = rig.segments().size
        rig.nowMs += 8 * day
        val r = engine().run(emptyList())
        assertEquals("no rebuilt entry was written for it", segments, rig.segments().size)
        assertEquals(0, rig.index().pendingCount())
        assertEquals("and the list is not called damaged over an object a tombstone names", 0, r.damaged)
        assertEquals(listOf(rig.idOf(a)), rig.index().read().deleted.map { it.tombstone.id })
    }

    @Test
    fun aDeletedItemIsNoRowOfTheLibraryAndItsObjectIsNotShownAgainFromItsOwnRecord() {
        val a = phone.add(1, size = 400)
        val b = phone.add(2, size = 400)
        engine().run(listOf(a, b))
        val lib = library()
        assertEquals(setOf(rig.idOf(a), rig.idOf(b)), ids((runBlocking { lib.visit(allowMetered = false) } as LibraryIndex.Visit.Done).rows))
        rig.putSegment(rig.tombstone(rig.idOf(a), later, later + 30 * day))
        val visit = runBlocking { lib.visit(allowMetered = false) } as LibraryIndex.Visit.Done
        assertEquals("hidden at the next read of the list", setOf(rig.idOf(b)), ids(visit.rows))
        assertEquals("no entry of it can be asked for", null, runBlocking { lib.entry(rig.idOf(a)) })
        // Held: its object is still in the bucket. The look at the objects must not take it for a file the list forgot.
        rig.server.requests.clear()
        val checked = runBlocking { lib.checkObjects(allowMetered = false) }!!
        assertEquals(setOf(rig.idOf(b)), ids(checked.rows))
        assertEquals(0, checked.health.unlisted)
        assertEquals("and its record is not even read", emptyList<String>(), rig.server.requests("GET", "o/").map { it.key })
    }

    @Test
    fun aDeletedItemIsNeverTheCopyAnotherFileIsSkippedAgainst() {
        val a = phone.add(1, size = 400)
        engine(rig.target(contents = rig.contents())).run(listOf(a))
        // The same bytes under another name: with the item live, it is recorded as held by that object and nothing is uploaded.
        val twin = phone.add(2, name = "copy.jpg", path = "Download/", size = 400).also { phone.put(2, phone.content(a.mediaId)) }
        rig.putSegment(rig.tombstone(rig.idOf(a), later, later + 30 * day))
        val r = engine(rig.target(contents = rig.contents())).run(listOf(twin))
        assertEquals("the twin is an item of its own: its bytes are sent", 1, r.copied)
        assertEquals("o/" + rig.idOf(twin), ledger.records(rig.targetId).getValue(twin.key).destPath)
        assertTrue(rig.objectKeys().contains("o/" + rig.idOf(twin)))
    }
}

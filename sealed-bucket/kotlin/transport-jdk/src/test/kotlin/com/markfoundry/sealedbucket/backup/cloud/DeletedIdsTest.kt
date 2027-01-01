package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.cloud.library.CloudReader
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryContents
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryIndex
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows
import com.markfoundry.sealedbucket.backup.cloud.library.SegmentCache
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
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

    private fun engine(target: BucketBackupTarget = rig.target(), ledger: BackupLedger = this.ledger) = BackupEngine(target, ledger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }

    private fun puts(prefix: String) = rig.server.requests("PUT", prefix).size

    private fun copied(l: BackupLedger = ledger) = l.records(rig.targetId)

    private fun removed(l: BackupLedger = ledger) = l.removed(rig.targetId)

    /** Both ways a run reads the list: through the library's saved copies (a phone's run), and whole from the bucket (no saved list to read through). */
    private fun bothReads(body: (target: () -> BucketBackupTarget) -> Unit) {
        body { rig.target() }
        // The same bucket, emptied, and a phone that kept nothing.
        rig.server.clearFaults()
        ledger.clear(rig.targetId)
        rig.server.objects.keys.removeAll { it.startsWith("x/") || it.startsWith("o/") || it.startsWith("t/") }
        rig.journal.delete()
        rig.stateFile.delete()
        File(rig.dir, "cloud-library").deleteRecursively()
        body { rig.target(contents = null) }
    }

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

    // ------------------------------------------------------------------------------------------------ the run and the ledger

    @Test
    fun aPhoneWithNoRowsUploadsNoneOfTheDeletedFilesAndKeepsThemAsRemoved() = bothReads { target ->
        val a = phone.add(1, size = 400)
        val b = phone.add(2, size = 400)
        engine(target()).run(listOf(a, b))
        rig.putSegment(rig.tombstone(rig.idOf(a), later, later + 30 * day))
        // A new phone with the same two files and one more: no ledger. One of them was deleted from the backup on another device.
        val fresh = MemoryLedger()
        val c = phone.add(3, size = 400)
        val before = puts("o/")
        val r = engine(target(), fresh).run(listOf(a, b, c))
        assertEquals("only the new file is sent", before + 1, puts("o/"))
        assertEquals(listOf(1, 1, 1), listOf(r.copied, r.alreadyThere, r.removed))
        assertEquals(setOf(b.key, c.key), copied(fresh).keys)
        val row = removed(fresh).getValue(a.key)
        assertEquals(listOf("o/" + rig.idOf(a), later), listOf(row.destPath, row.atMs))
        assertEquals("no entry of it was written again", listOf(rig.idOf(a)), rig.index().read().deleted.map { it.tombstone.id })
        // The next run does not ask again: the row alone leaves it out.
        val again = engine(target(), fresh).run(listOf(a, b, c))
        assertEquals(listOf(0, 1), listOf(again.copied, again.removed))
    }

    @Test
    fun anotherDevicesDeleteMovesTheRowAndEveryFileHeldByThatObjectAndNothingOfThemIsSentAgain() {
        val a = phone.add(1, size = 400)
        val twin = phone.add(2, name = "copy.jpg", path = "Download/", size = 400).also { phone.put(2, phone.content(a.mediaId)) }
        engine().run(listOf(a))
        engine().run(listOf(a, twin))
        assertEquals("the twin is recorded as held by the first file's object", "o/" + rig.idOf(a), copied().getValue(twin.key).destPath)
        rig.putSegment(rig.tombstone(rig.idOf(a), later, later))
        // Erased by that device's purge as well.
        rig.server.objects.remove("o/" + rig.idOf(a))
        rig.server.objects.remove("t/" + rig.idOf(a))
        val c = phone.add(3, size = 400)
        val before = puts("o/")
        val r = engine().run(listOf(a, twin, c))
        assertEquals(before + 1, puts("o/"))
        assertEquals(listOf(1, 2, 0), listOf(r.copied, r.removed, r.lost))
        assertEquals(setOf(c.key), copied().keys)
        assertEquals(setOf(a.key, twin.key), removed().keys)
        // A week later the check finds the object gone: still no loss, still nothing sent, no row back.
        rig.nowMs += 8 * day
        val week = engine().run(listOf(a, twin, c))
        assertEquals(listOf(0, 2, 0), listOf(week.copied, week.removed, week.lost))
        assertEquals(before + 1, puts("o/"))
    }

    @Test
    fun aRowIsSettledOnlyByARunThatHasSomethingToSend() {
        val a = phone.add(1, size = 400)
        engine().run(listOf(a))
        rig.putSegment(rig.tombstone(rig.idOf(a), later, later + 30 * day))
        rig.server.requests.clear()
        engine().run(listOf(a))
        assertEquals("nothing to send: the list is not read, the row stays", setOf(a.key), copied().keys)
        assertEquals(emptyList<String>(), rig.server.requests.map { it.key })
    }

    @Test
    fun anEditedFileIsANewItemAndIsBackedUp() {
        val a = phone.add(1, size = 400)
        engine().run(listOf(a))
        rig.putSegment(rig.tombstone(rig.idOf(a), later, later + 30 * day))
        val other = phone.add(2, size = 400)
        engine().run(listOf(a, other))
        assertEquals(setOf(a.key), removed().keys)
        // The same path, other bytes and another time: another id.
        val edited = phone.add(1, size = 450, modifiedMs = a.modifiedMs + 5_000)
        val r = engine().run(listOf(edited, other))
        assertEquals(listOf(1, 0), listOf(r.copied, r.removed))
        assertEquals("o/" + rig.idOf(edited), copied().getValue(a.key).destPath)
        assertEquals("the row of the deleted copy goes with the new one", emptySet<String>(), removed().keys)
    }

    @Test
    fun aPutBackOnAnotherDeviceBringsTheRowBackToTheCopiedFiles() = bothReads { target ->
        val a = phone.add(1, size = 400)
        engine(target()).run(listOf(a))
        val entry = rig.index().read().entries.single()
        rig.putSegment(rig.tombstone(rig.idOf(a), later, later + 30 * day))
        val b = phone.add(2, size = 400)
        engine(target()).run(listOf(a, b))
        assertEquals(setOf(a.key), removed().keys)
        // An entry no later than the tombstone puts nothing back; one later does (the put back's rule, section 3.7).
        rig.putSegment(entry.copy(atMs = later).toJson())
        val c = phone.add(3, size = 400)
        engine(target()).run(listOf(a, b, c))
        assertEquals("a tie goes to the entry in the view, but the row needs an entry later than its tombstone", setOf(a.key), removed().keys)
        rig.putSegment(entry.copy(atMs = later + 1).toJson())
        val d = phone.add(4, size = 400)
        val before = puts("o/")
        val r = engine(target()).run(listOf(a, b, c, d))
        assertEquals(emptySet<String>(), removed().keys)
        assertEquals("o/" + rig.idOf(a), copied().getValue(a.key).destPath)
        assertEquals("and it is not sent again", listOf(before + 1, 0), listOf(puts("o/"), r.removed))
    }

    @Test
    fun aListThatCannotBeFetchedSendsNothingAndADamagedOneDoesNotStopTheRun() = bothReads { target ->
        val a = phone.add(1, size = 400)
        engine(target()).run(listOf(a))
        val b = phone.add(2, size = 400)
        // One part of the list no longer opens: damage, which may never repair itself. The run goes on.
        val damaged = rig.putSegment("{}")
        rig.server.objects[damaged] = FakeS3Server.Stored(ByteArray(80), emptyMap())
        assertEquals(1, engine(target()).run(listOf(a, b)).copied)
        // A part that is listed and cannot be downloaded: a tombstone may be in it.
        rig.putSegment(rig.tombstone(rig.idOf(a), later, later))
        rig.server.inject(times = 1000, fault = Fault.Status(503, "SlowDown")) { it.method == "GET" && it.key.startsWith("x/") }
        val c = phone.add(3, size = 400)
        val before = puts("o/")
        val r = engine(target()).run(listOf(a, b, c))
        assertTrue("the run ends as the cloud not reached: ${r.end}", r.end is BackupEnd.Cloud)
        assertEquals(listOf(0, before), listOf(r.copied, puts("o/")))
        assertEquals(setOf(a.key, b.key), copied().keys)
    }

    @Test
    fun anEntryWhoseIdGainsATombstoneWhileTheRunGoesOnIsDroppedBeforeItsSegmentIsStored() {
        val a = phone.add(1, size = 400)
        val b = phone.add(2, size = 400)
        // The other device deletes the first file's id after this run read the list and before it stores its segment: as its object arrives.
        var planted = false
        val target = rig.target(uploads = 1)
        rig.server.onStored = { key ->
            if (!planted && key == "o/" + rig.idOf(a)) {
                planted = true
                rig.putSegment(rig.tombstone(rig.idOf(a), later, later + 30 * day))
            }
        }
        engine(target).run(listOf(a, b))
        rig.server.onStored = null
        assertTrue(planted)
        val read = rig.index().read()
        assertEquals("only the other file's entry was stored", listOf(rig.idOf(b)), read.entries.map { it.id })
        assertEquals(0, rig.index().pendingCount())
        assertEquals("its entries are the tombstone alone: this run wrote no line for it", null, read.deleted.single().entry)
        // The ledger says so at the end of this very run: the file it sent is a removed row, not a copied one that no list names.
        assertEquals(setOf(b.key), copied().keys)
        assertEquals(listOf("o/" + rig.idOf(a), later), removed().getValue(a.key).let { listOf(it.destPath, it.atMs) })
    }

    @Test
    fun anIdDeletedBeforeItsUploadEndsStaysDeletedThoughItsSegmentWasLookedAtAlready() {
        // A run sends its files in their own order: the one that is deleted is the later of the two.
        val b = phone.add(1, size = 400)
        val a = phone.add(2, size = 400)
        engine().run(listOf(a))
        // Its object is lost, and a week later the check says so: this run sends it again.
        rig.server.objects.remove("o/" + rig.idOf(a))
        rig.nowMs += 8 * day
        // The other device deletes it while the other file is sent, by a bucket clock behind this phone's. The look before the other file's segment reads
        // the tombstone while the deleted file has no entry yet.
        val deletedAt = rig.nowMs - 1
        var planted = false
        rig.server.onStored = { key ->
            if (!planted && key == "o/" + rig.idOf(b)) {
                planted = true
                rig.putSegment(rig.tombstone(rig.idOf(a), deletedAt, deletedAt + 30 * day))
            }
        }
        val r = engine(rig.target(uploads = 1, flushEvery = 1)).run(listOf(b, a))
        rig.server.onStored = null
        assertTrue(planted)
        assertEquals("both were sent, the deleted one after the look that read its tombstone", listOf(2, "o/" + rig.idOf(a)), listOf(r.copied, rig.server.requests("PUT", "o/").last().key))
        val read = rig.index().read()
        assertEquals("the deleted id is not live again", listOf(rig.idOf(a)), read.deleted.map { it.tombstone.id })
        assertEquals(listOf(rig.idOf(b)), read.entries.map { it.id })
        assertEquals(0, rig.index().pendingCount())
        assertEquals(listOf("o/" + rig.idOf(a), deletedAt), removed().getValue(a.key).let { listOf(it.destPath, it.atMs) })
        // The next run does not bring the row back, and sends nothing.
        val before = puts("o/")
        val next = engine().run(listOf(a, b))
        assertEquals(listOf(0, 1, before), listOf(next.copied, next.removed, puts("o/")))
        assertEquals(setOf(b.key), copied().keys)
        assertEquals(setOf(a.key), removed().keys)
    }

    @Test
    fun aFileBackedUpAgainIsStoredThoughALookOfThisRunReadItsTombstone() {
        val b = phone.add(1, size = 400)
        val a = phone.add(2, size = 400)
        engine().run(listOf(a, b))
        rig.putSegment(rig.tombstone(rig.idOf(a), later, later + 30 * day))
        // The run that settles the deletion cannot store its segment: the new file's entry waits in the journal.
        val c = phone.add(3, size = 400)
        rig.server.inject(times = 1000, fault = Fault.Status(503, "SlowDown")) { it.method == "PUT" && it.key.startsWith("x/") }
        engine().run(listOf(a, b, c))
        rig.server.clearFaults()
        assertEquals(1, rig.index().pendingCount())
        ledger.recordRemoved(rig.targetId, removed().getValue(a.key).copy(again = true))
        // The next run's first look (for the entry that waits) reads every tombstone, this file's too, before its new copy is sent.
        val r = engine().run(listOf(a, b, c))
        assertEquals(1, r.copied)
        val read = rig.index().read()
        assertEquals("the new copy is listed: its entry was not left out", setOf(rig.idOf(a), rig.idOf(b), rig.idOf(c)), read.entries.map { it.id }.toSet())
        assertTrue(read.deleted.isEmpty())
        assertEquals(0, rig.index().pendingCount())
    }

    @Test
    fun entriesAnEarlierRunLeftInTheJournalAreLookedAtBeforeTheyAreStored() {
        val a = phone.add(1, size = 400)
        val b = phone.add(2, size = 400)
        // The run's segments cannot be stored: both entries wait in the journal.
        rig.server.inject(times = 1000, fault = Fault.Status(503, "SlowDown")) { it.method == "PUT" && it.key.startsWith("x/") }
        engine().run(listOf(a, b))
        assertEquals(2, rig.index().pendingCount())
        rig.server.clearFaults()
        rig.putSegment(rig.tombstone(rig.idOf(a), later, later + 30 * day))
        val c = phone.add(3, size = 400)
        engine().run(listOf(a, b, c))
        assertEquals(setOf(rig.idOf(b), rig.idOf(c)), rig.index().read().entries.map { it.id }.toSet())
        assertEquals(0, rig.index().pendingCount())
    }

    @Test
    fun aSavedListThatWasNotKeptWholeIsNotTrustedForWhatWasDeleted() {
        val a = phone.add(1, size = 400)
        engine().run(listOf(a))
        rig.putSegment(rig.tombstone(rig.idOf(a), later, later + 30 * day))
        // A phone with no room: the library keeps no segment on disk and one byte of them in memory, so its visit ends with segments it could not read.
        val reader = rig.reader().also { readers += it }
        val full = LibraryContents(reader, LibraryIndex(reader, SegmentCache(File(tmp.newFolder(), SegmentCache.ROOT), reader.stamp) { 0L }, inMemoryMax = 1))
        val fresh = MemoryLedger()
        val b = phone.add(2, size = 400)
        val before = puts("o/")
        val r = engine(rig.target(contents = full), fresh).run(listOf(a, b))
        assertEquals("the deleted file is not sent again", before + 1, puts("o/"))
        assertEquals(listOf(1, 1), listOf(r.copied, r.removed))
        assertEquals(setOf(a.key), removed(fresh).keys)
    }

    @Test
    fun aSavedListWhoseListingWasCutIsNotTrustedForWhatWasDeleted() {
        val a = phone.add(1, size = 400)
        engine().run(listOf(a))
        rig.putSegment(rig.tombstone(rig.idOf(a), later, later + 30 * day))
        // A server that ignores the page size sends more names than were asked for: the library reads the first thousand (all strays here) and calls
        // the listing cut. The segments are among the names it did not read.
        for (n in 1..1001) rig.server.objects["x/!%04d".format(n)] = FakeS3Server.Stored(ByteArray(10), emptyMap())
        rig.server.listPageSize = 1_200
        val fresh = MemoryLedger()
        val b = phone.add(2, size = 400)
        val before = puts("o/")
        val r = engine(rig.target(), fresh).run(listOf(a, b))
        rig.server.listPageSize = null
        assertEquals("the deleted file is not sent again", before + 1, puts("o/"))
        assertEquals(listOf(1, 1), listOf(r.copied, r.removed))
        assertEquals(setOf(a.key), removed(fresh).keys)
    }

    @Test
    fun aLookAtTheNewSegmentsThatFailsPartWayMarksNoneAsLookedAt() {
        val first = rig.putSegment(rig.tombstone("ab".repeat(32), later, later + 30 * day))
        val second = rig.putSegment(rig.tombstone("cd".repeat(32), later + 5, later + 30 * day), rig.tombstone("ab".repeat(32), later + 9, later + 30 * day))
        assertTrue(first < second)
        rig.server.inject(times = 1000, fault = Fault.Status(503, "SlowDown")) { it.method == "GET" && it.key == second }
        val seen = HashSet<String>()
        try {
            rig.index().newTombstones(seen)
            org.junit.Assert.fail("a segment could not be read")
        } catch (_: java.io.IOException) {
        }
        assertEquals("nothing is marked: the first segment's deletion would be lost with it", emptySet<String>(), seen)
        rig.server.clearFaults()
        assertEquals(mapOf("ab".repeat(32) to later + 9, "cd".repeat(32) to later + 5), rig.index().newTombstones(seen))
        assertEquals(setOf(first, second).map { it.removePrefix("x/") }.toSet(), seen)
        assertEquals("and a look after that reads nothing again", emptyMap<String, Long>(), rig.index().newTombstones(seen))
    }

    @Test
    fun theBytesOfTheListReadBeforeAFileIsSentAreToldToTheHost() = bothReads { target ->
        val told = ArrayList<Long>()
        val control = com.markfoundry.sealedbucket.backup.BackupControl(listRead = { told += it })
        engine(target()).run(listOf(phone.add(11, size = 400)), control)
        assertEquals("an empty list costs nothing", emptyList<Long>(), told)
        val segments = rig.server.objects.filterKeys { it.startsWith("x/") }.values.sumOf { it.bytes.size.toLong() }
        assertTrue(segments > 0)
        engine(target()).run(listOf(phone.add(12, size = 400)), control)
        assertEquals("the segments it fetched, once", listOf(segments), told)
        // A run with nothing to send reads no list and tells nothing.
        engine(target()).run(emptyList(), control)
        assertEquals(1, told.size)
    }
}

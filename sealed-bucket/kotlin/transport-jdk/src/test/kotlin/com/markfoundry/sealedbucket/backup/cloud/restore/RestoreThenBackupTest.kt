package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.BackupRunning
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.SourceReader
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.library.CloudChunks
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.domain.BackupArrangement
import java.io.ByteArrayInputStream
import java.io.File
import java.time.ZoneId
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Design 3.6, the item the restore exists for: a restored file gets today's modified time (and maybe a new name), so the id a backup gives it is
 * not its object's. The ledger row the restore writes is what makes the **real** backup engine and bucket target see it as backed up: after a
 * restore a backup run uploads nothing and adds no row; after the file is edited, exactly one upload.
 */
class RestoreThenBackupTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val utc = ZoneId.of("UTC")
    private var clock = 1_800_000_000_000L

    @After
    fun stop() = rig.close()

    private fun backup(phone: FakeRestorePhone, ledger: MemoryLedger): BackupResult {
        val read = SourceReader { s -> phone.items[s.mediaId]?.let { ByteArrayInputStream(it.bytes) } }
        // The sources come from the phone's rows through the real selection rule, never from what the restore worked out.
        return BackupEngine(rig.target(), ledger, read, BackupArrangement.BY_DATE, utc) { clock++ }.run(phone.sources())
    }

    private fun objectListings() = rig.server.requests("GET").count { it.has("list-type") && it.param("prefix")?.startsWith("o") == true }

    private fun writes() = rig.server.requests.count { it.method == "PUT" || it.method == "POST" || it.method == "DELETE" }

    @Test
    fun afterARestoreTheNextBackupUploadsNothingAndAnEditIsUploadedOnce() {
        // The first phone backs up three files, then is gone.
        val first = FakeRestorePhone()
        val pa = Random(1).nextBytes(2 * CloudChunks.CHUNK + 300)
        val pb = Random(2).nextBytes(70_000)
        val pc = Random(3).nextBytes(4_000)
        first.add("IMG_1.jpg", pa, modifiedMs = 1_700_000_000_000)
        first.add("VID_2.mp4", pb, modifiedMs = 1_700_000_100_000, mime = "video/mp4")
        first.add("IMG_3.jpg", pc, modifiedMs = 1_700_000_200_000)
        assertEquals(3, backup(first, MemoryLedger()).copied)
        val entries = rig.indexEntries().associateBy { it.id }
        assertEquals(3, entries.size)
        assertTrue(entries.values.all { it.sha256 != null })

        // A new phone, with its own state and ledger. It took a photo of the same name and backed it up; then it got a copy of IMG_3 from a chat.
        rig.stateFile.delete()
        rig.journal.delete()
        val phone = FakeRestorePhone()
        phone.nowMs = 1_850_000_000_000L
        val ledger = MemoryLedger()
        phone.add("IMG_1.jpg", Random(9).nextBytes(500), modifiedMs = 1_840_000_000_000)
        assertEquals(1, backup(phone, ledger).copied)
        phone.add("IMG_3.jpg", pc, folder = "Download/", modifiedMs = 1_845_000_000_000)

        // The restore of all three.
        val reader = rig.reader()
        val bucket = ChunkBucket(reader)
        val queue = RestoreQueueFile(File(tmp.newFolder(), RestoreQueueFile.FILE_NAME), reader.stamp)
        queue.begin(entries.keys.map { it to entries.getValue(it).size }, allowMetered = false)
        val before = writes()
        val end = RestoreEngine(queue, bucket, phone, LedgerOf(ledger, rig.targetId), { entries[it] }, bucket::idOf, running = BackupRunning(), now = { clock++ }).run()
        reader.close()
        assertEquals(RestoreStatus.DONE, end.status)
        assertEquals(2, end.restored)
        assertEquals("IMG_3 is on the phone already, by its bytes", 1, end.alreadyHere)
        assertEquals("a restore writes nothing to the bucket", before, writes())
        // The restored files carry the date they were taken as their time (not the first phone's modified time), and IMG_1 a new name: the ids a
        // backup gives them are not their objects', so only the ledger rows the restore wrote keep the next backup from uploading them.
        val a = phone.copiesOf(pa).single()
        val b = phone.copiesOf(pb).single()
        assertEquals("IMG_1 (1).jpg", a.name)
        for (row in listOf(a, b)) {
            val s = phone.sources().single { it.mediaId == row.mediaId }
            assertEquals(entries.values.single { it.size == row.sizeBytes }.takenMs, s.modifiedMs)
            assertTrue(rig.idOf(s) !in entries)
        }
        val rows = ledger.records(rig.targetId).size
        val objects = rig.objectKeys().size

        // The next backup: nothing to upload, no row added.
        val r = backup(phone, ledger)
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(0, r.copied)
        assertEquals(0, r.alreadyThere)
        assertEquals("no PUT, no POST (a multipart start), no DELETE", before, writes())
        assertEquals(rows, ledger.records(rig.targetId).size)
        assertEquals(objects, rig.objectKeys().size)
        // A week on, the target checks its index against the bucket's objects: the rows the restore wrote still hold.
        val listings = objectListings()
        rig.nowMs += 8L * 24 * 3_600_000
        val weekly = backup(phone, ledger)
        assertTrue("the weekly check ran", objectListings() > listings)
        assertEquals(0, weekly.copied)
        assertEquals(0, weekly.lost)
        assertEquals(before, writes())

        // Edited after the restore: uploaded once, beside the copy it came from.
        phone.edit(a.mediaId, Random(5).nextBytes(2 * CloudChunks.CHUNK + 301), modifiedMs = 1_860_000_000_000)
        val edited = backup(phone, ledger)
        assertEquals(1, edited.copied)
        assertEquals(objects + 1, rig.objectKeys().size)
        assertNotEquals(before, writes())
        assertEquals(0, backup(phone, ledger).copied)
    }

    @Test
    fun aFileEditedAfterItsPublishAndBeforeItsLedgerRowIsUploadedByTheNextBackup() {
        val first = FakeRestorePhone()
        val pa = Random(1).nextBytes(CloudChunks.CHUNK + 300)
        first.add("IMG_1.jpg", pa, modifiedMs = 1_700_000_000_000)
        assertEquals(1, backup(first, MemoryLedger()).copied)
        val entries = rig.indexEntries().associateBy { it.id }
        // The process dies after the publish: before the step is saved, before the ledger row is written, or after it. The user then edits the
        // photo in this app (new bytes and time), and the restore goes on.
        for ((k, killAt) in listOf("the save after the publish", "the ledger row", "the save after the ledger row").withIndex()) {
            rig.stateFile.delete()
            rig.journal.delete()
            val phone = FakeRestorePhone().also { it.nowMs = 1_850_000_000_000L }
            val ledger = MemoryLedger()
            val reader = rig.reader()
            val bucket = ChunkBucket(reader)
            val file = File(tmp.newFolder(), RestoreQueueFile.FILE_NAME)
            RestoreQueueFile(file, reader.stamp).begin(entries.keys.map { it to entries.getValue(it).size }, allowMetered = false)
            var published = false
            var recorded = false
            phone.onEvent = { if (it == "publish") published = true }
            val dyingQueue = RestoreQueueFile(file, reader.stamp, writer = { f, bytes ->
                if ((killAt == "the save after the publish" && published) || (killAt == "the save after the ledger row" && recorded)) throw com.markfoundry.sealedbucket.backup.SimulatedKill()
                RestoreQueueFile.writeSynced(f, bytes)
            }, appender = { f, bytes ->
                if ((killAt == "the save after the publish" && published) || (killAt == "the save after the ledger row" && recorded)) throw com.markfoundry.sealedbucket.backup.SimulatedKill()
                RestoreQueueFile.appendSynced(f, bytes)
            })
            val dyingLedger = object : LedgerSide {
                override fun records() = ledger.records(rig.targetId)

                override fun record(record: com.markfoundry.sealedbucket.domain.BackupRecord) {
                    if (killAt == "the ledger row") throw com.markfoundry.sealedbucket.backup.SimulatedKill()
                    ledger.record(rig.targetId, record)
                    recorded = true
                }
            }
            try {
                RestoreEngine(dyingQueue, bucket, phone, dyingLedger, { entries[it] }, bucket::idOf, running = BackupRunning(), now = { clock++ }).run()
                throw AssertionError("$killAt: the process was to die")
            } catch (_: com.markfoundry.sealedbucket.backup.SimulatedKill) {
            }
            val shown = phone.copiesOf(pa).single()
            // The same size (a turn of a JPEG can keep it): the bucket's own check of lengths cannot tell, only the ledger row can.
            phone.edit(shown.mediaId, Random(7 + k).nextBytes(pa.size), modifiedMs = 1_860_000_000_000 + k * 1000L)
            phone.onEvent = {}
            val end = RestoreEngine(RestoreQueueFile(file, reader.stamp), bucket, phone, LedgerOf(ledger, rig.targetId), { entries[it] }, bucket::idOf, running = BackupRunning(), now = { clock++ }).run()
            reader.close()
            assertEquals(killAt, RestoreStatus.DONE, end.status)
            assertEquals(killAt, 1, end.restored)
            assertEquals("$killAt: no second row", 1, phone.sources().size)
            val objects = rig.objectKeys().size
            assertEquals("$killAt: the edit is uploaded", 1, backup(phone, ledger).copied)
            assertEquals(objects + 1, rig.objectKeys().size)
            assertEquals(killAt, 0, backup(phone, ledger).copied)
        }
    }
}

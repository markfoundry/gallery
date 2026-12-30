@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.BackupRunning
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.library.CloudChunks
import com.markfoundry.sealedbucket.backup.cloud.library.OriginalKit.id
import com.markfoundry.sealedbucket.backup.cloud.library.OriginalKit.seal
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy
import com.markfoundry.sealedbucket.backup.cloud.restore.ChunkBucket
import com.markfoundry.sealedbucket.backup.cloud.restore.LedgerOf
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreEngine
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreQueueFile
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The real engine through the real phone port ([AndroidRestorePhone]) over a fake MediaStore and the fake bucket: what the port adds to the engine's
 * own rules. Only verified bytes are ever shown, a failure leaves no hidden row, a kill at any change resumes to one shown file each (the orphan a
 * kill leaves between a create and the save of its Uri is swept, so the file keeps its name), and every ledger row is keyed as a backup keys the file.
 */
class RestoreThroughThePortTest {
    /** The process is gone: not an exception anything handles (the port makes every RuntimeException an IOException, as it must). */
    private class Killed : Error("killed")

    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val reader by lazy { rig.reader() }
    private val bucket by lazy { ChunkBucket(reader) }
    private var store = FakeRestoreStore()
    private var ledger = MemoryLedger()
    private val entries = HashMap<String, CloudEntry>()
    private val plains = HashMap<String, ByteArray>()
    private var dir: File? = null
    private var clock = 1_850_000_000_000L
    private val c = CloudChunks.CHUNK

    @After
    fun stop() {
        reader.close()
        rig.close()
    }

    private fun queue() = RestoreQueueFile(File(dir ?: tmp.newFolder().also { dir = it }, RestoreQueueFile.FILE_NAME), reader.stamp)

    private fun engine() = RestoreEngine(queue(), bucket, AndroidRestorePhone(store), LedgerOf(ledger, rig.targetId), { entries[it] }, bucket::idOf, running = BackupRunning(), now = { clock++ }, window = 1, syncEvery = c.toLong())

    private fun sha(b: ByteArray) = CloudKeys.hex(MessageDigest.getInstance("SHA-256").digest(b))

    private fun put(n: Int, plain: ByteArray, name: String = "IMG_$n.jpg", folder: String = "DCIM/Camera/", sha: String? = sha(plain), mime: String = "image/jpeg"): CloudEntry {
        rig.server.objects["o/" + id(n)] = Stored(seal(rig.master, id(n), plain), emptyMap())
        return CloudEntry(id(n), name, folder, mime, plain.size.toLong(), 1_700_000_000_000, 1_690_000_000_000 + n, 0, 0, false, sha, true, 1_700_000_000_000)
            .also { entries[it.id] = it; plains[it.id] = plain }
    }

    private fun begin(vararg e: CloudEntry) = queue().begin(e.map { it.id to it.size }, allowMetered = false)!!

    private fun shownOf(e: CloudEntry) = store.shown().filter { it.bytes.contentEquals(plains.getValue(e.id)) }

    private fun hiddenOfOurs() = store.rows.values.filter { it.row.pending && it.row.owner == store.ownPackage }

    @Test
    fun eachFileIsShownOnceVerifiedInItsFolderOrUnderRestoredAndItsLedgerRowIsTheBackupsKey() {
        store.refused = setOf("Android/media/com.chat/")
        val a = put(1, Random(1).nextBytes(2 * c + 9))
        val b = put(2, Random(2).nextBytes(400), name = "VID_2.mp4", folder = "Android/media/com.chat/", mime = "video/mp4")
        // A file of the same name is in DCIM/Camera already (another photo): it stays, and the restored one gets " (1)".
        val other = store.add("IMG_1.jpg", Random(9).nextBytes(77))
        begin(a, b)
        val end = engine().run()
        assertEquals(RestoreStatus.DONE, end.status)
        assertEquals(2, end.restored)
        val ra = shownOf(a).single().row
        val rb = shownOf(b).single().row
        assertEquals("DCIM/Camera/" to "IMG_1 (1).jpg", ra.relativePath to ra.name)
        assertEquals("Pictures/Restored/Android/media/com.chat/" to "VID_2.mp4", rb.relativePath to rb.name)
        assertEquals(77, store.bytesOf(other).size)
        assertTrue(hiddenOfOurs().isEmpty())
        assertTrue("only verified bytes were ever shown", store.published.all { p -> plains.values.any { it.contentEquals(p) } })
        // The ledger rows are what the backup's own rule gives the files now.
        val sources = AndroidRestorePhone.sourcesOf(store.library()).associateBy { it.mediaId }
        for ((e, row) in listOf(a to ra, b to rb)) {
            val r = ledger.records(rig.targetId).values.single { it.destPath == "o/" + e.id }
            val s = sources.getValue(row.id)
            assertEquals(s.key to s.sizeBytes, r.key to r.sizeBytes)
            assertEquals(s.modifiedMs, r.modifiedMs)
        }
    }

    @Test
    fun aFileThatFailsItsChecksIsNeverShownAndLeavesNoHiddenRow() {
        val bad = put(1, Random(1).nextBytes(c + 5), sha = "0".repeat(64))
        val tampered = put(2, Random(2).nextBytes(2 * c))
        val o = rig.server.objects.getValue("o/" + tampered.id)
        rig.server.objects["o/" + tampered.id] = Stored(o.bytes.copyOf().also { it[3000] = (it[3000].toInt() xor 1).toByte() }, o.meta)
        begin(bad, tampered)
        val end = engine().run()
        assertEquals(RestoreStatus.DONE, end.status)
        assertEquals(mapOf(RestoreWhy.DAMAGED to 2), end.failed)
        assertTrue("nothing was shown", store.published.isEmpty() && store.shown().isEmpty())
        assertTrue("no hidden row is left", hiddenOfOurs().isEmpty())
    }

    @Test
    fun aFileAlreadyOnThePhoneIsLeftOutAndGetsItsLedgerRow() {
        val e = put(1, Random(1).nextBytes(5000))
        val id = store.add("copy.jpg", plains.getValue(e.id), folder = "Download/")
        begin(e)
        val end = engine().run()
        assertEquals(1, end.alreadyHere)
        assertTrue(store.inserts.isEmpty())
        assertEquals(AndroidRestorePhone.sourcesOf(store.library()).single { it.mediaId == id }.key, ledger.records(rig.targetId).values.single().key)
    }

    @Test
    fun aKillAtAnyChangeResumesToOneShownFileEachAndAKillBeforeTheUriWasSavedLeavesNoOrphan() {
        var k = 1
        while (true) {
            store = FakeRestoreStore()
            ledger = MemoryLedger()
            dir = null
            entries.clear()
            plains.clear()
            val a = put(1, Random(1).nextBytes(2 * c + 500))
            val b = put(2, Random(2).nextBytes(c + 10), sha = null)
            begin(a, b)
            var calls = 0
            var killedAt = ""
            store.onCall = { what ->
                if (++calls == k) {
                    killedAt = what
                    throw Killed()
                }
            }
            val killed = try {
                engine().run()
                false
            } catch (_: Killed) {
                true
            }
            if (!killed) break
            store.onCall = {}
            // A new process: what this one made is from before it began.
            store.startedMs = (store.clockSec + 60) * 1000
            val end = engine().run()
            val at = "kill at change $k ($killedAt)"
            assertEquals(at, RestoreStatus.DONE, end.status)
            assertEquals(at, 2, end.restored)
            for (e in listOf(a, b)) {
                val shown = shownOf(e)
                assertEquals(at, 1, shown.size)
                assertEquals("$at: the file keeps its own name", e.name, shown.single().row.name)
            }
            assertTrue("$at: a hidden row was left", hiddenOfOurs().isEmpty())
            assertTrue("$at: an unverified file was shown", store.published.all { p -> plains.values.any { it.contentEquals(p) } })
            assertEquals(at, 2, ledger.records(rig.targetId).size)
            k++
        }
        assertTrue("every change was a kill point once", k > 10)
    }
}

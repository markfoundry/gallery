package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.BackupRunning
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.SimulatedKill
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudUnavailable
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.CloudChunks
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryBucket
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryIndex
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryKit
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRestoreList
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.backup.cloud.library.ListUnreachable
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.library.OriginalKit.id
import com.markfoundry.sealedbucket.backup.cloud.library.OriginalKit.seal
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreState
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy
import com.markfoundry.sealedbucket.backup.cloud.library.SegmentCache
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The restore engine (design 3.5) over the real chunk reader and a fake bucket that checks every signature, and a fake phone that keeps every
 * hidden row, every write and every publish: a file is shown only once it passed every check, a failure leaves nothing behind, a kill at any
 * step resumes to one file and one ledger row, and nothing is ever written to the bucket.
 */
class RestoreEngineTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private var link = Link.UNMETERED
    private val reader by lazy { rig.reader(link = { link }) }
    private val bucket by lazy { ChunkBucket(reader) }
    private var phone = FakeRestorePhone()
    private var ledger = MemoryLedger()
    private val running = BackupRunning()
    private val entries = HashMap<String, CloudEntry>()
    private val plains = HashMap<String, ByteArray>()
    private var dir: File? = null
    private var stopWith: RestoreStop? = null
    private var clock = 1_850_000_000_000L
    private val c = CloudChunks.CHUNK

    @After
    fun stop() {
        reader.close()
        rig.close()
    }

    private fun folder(): File = dir ?: tmp.newFolder().also { dir = it }

    private fun queue(writer: (File, ByteArray) -> Unit = RestoreQueueFile::writeSynced, appender: (File, ByteArray) -> Unit = RestoreQueueFile::appendSynced) =
        RestoreQueueFile(File(folder(), RestoreQueueFile.FILE_NAME), reader.stamp, writer, appender)

    private fun ledgerSide(): LedgerSide = LedgerOf(ledger, rig.targetId)

    private fun engine(queue: RestoreQueueFile = queue(), ledger: LedgerSide = ledgerSide(), bucket: BucketReader = this.bucket, onState: (RestoreState) -> Unit = {}) =
        RestoreEngine(queue, bucket, phone, ledger, { entries[it] }, this.bucket::idOf, { stopWith }, running, { clock++ }, onState, window = 1, syncEvery = c.toLong())

    private fun plain(size: Int, seed: Int) = Random(seed).nextBytes(size)

    private fun sha(b: ByteArray) = CloudKeys.hex(MessageDigest.getInstance("SHA-256").digest(b))

    /** An original in the bucket, sealed as a backup seals it, and its entry in the list. */
    private fun put(n: Int, plain: ByteArray, name: String = "IMG_$n.jpg", folder: String = "DCIM/Camera/", hashed: Boolean = true): CloudEntry {
        val id = id(n)
        rig.server.objects["o/$id"] = Stored(seal(rig.master, id, plain), emptyMap())
        val e = CloudEntry(id, name, folder, "image/jpeg", plain.size.toLong(), 1_700_000_000_000, 1_690_000_000_000 + n, 0, 0, false, if (hashed) sha(plain) else null, true, 1_700_000_000_000)
        entries[id] = e
        plains[id] = plain
        return e
    }

    private fun begin(vararg e: CloudEntry, metered: Boolean = false) = queue().begin(e.map { it.id to it.size }, metered)!!

    private fun run() = engine().run()

    private fun again(): RestoreState {
        queue().continueNow()
        return run()
    }

    private fun writesToTheBucket() = rig.server.requests.filter { it.method == "PUT" || it.method == "POST" || it.method == "DELETE" }

    /** Where each ranged read of [e] after its head began (its windows). */
    private fun windowStarts(e: CloudEntry): List<Long> =
        rig.server.requests("GET", "o/" + e.id).mapNotNull { it.headers["range"]?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull() }.filter { it > 0 }

    private fun chunkAt(i: Long) = CloudFormat.chunkStart(CloudFormat.KIND_ORIGINAL, i)

    private fun tamper(e: CloudEntry, chunk: Long) {
        val o = rig.server.objects.getValue("o/" + e.id)
        val b = o.bytes.copyOf()
        val at = (chunkAt(chunk) + 10).toInt()
        b[at] = (b[at].toInt() xor 1).toByte()
        rig.server.objects["o/" + e.id] = Stored(b, o.meta)
    }

    private fun rowsFor(e: CloudEntry) = ledger.records(rig.targetId).values.filter { it.destPath == "o/" + e.id }

    private fun shownOnly(vararg e: CloudEntry) = phone.publishes.all { p -> e.any { plains.getValue(it.id).contentEquals(p) } }

    // ------------------------------------------------------------------------------------------------------------- the path

    @Test
    fun eachFileIsWrittenHiddenAndShownOnlyOnceEveryChunkAndItsHashPassed() {
        val a = put(1, plain(2 * c + 500, 1))
        val b = put(2, plain(300, 2), name = "VID_2.mp4", folder = "Movies/")
        begin(a, b)
        val states = ArrayList<RestoreState>()
        val end = engine(onState = { states += it }).run()
        assertEquals(RestoreStatus.DONE, end.status)
        assertEquals(2, end.restored)
        assertEquals(a.size + b.size, end.bytesDone)
        assertTrue("the card is told as it goes", states.size > 4 && states.map { it.bytesDone }.zipWithNext().all { (x, y) -> y >= x })
        for (e in listOf(a, b)) {
            val row = phone.copiesOf(plains.getValue(e.id)).single()
            assertEquals(e.folder, row.relativePath)
            assertEquals(e.name, row.name)
            assertEquals("DATE_TAKEN is the entry's", e.takenMs, row.takenMs)
            // The ledger row points the new file, as a backup keys it, at the object already in the bucket.
            val s = phone.sources().single { it.mediaId == row.mediaId }
            val r = rowsFor(e).single()
            assertEquals(BackupRecord(s.key, s.sizeBytes, s.modifiedMs, "o/" + e.id, r.atMs), r)
        }
        assertTrue("no hidden row is left", phone.pending.isEmpty())
        // Hidden before a byte is written, shown only after the last one is synced.
        val firstFile = phone.events.takeWhile { it != "publish" }
        assertEquals("create", firstFile.first())
        assertEquals(3, firstFile.count { it == "write" })
        assertEquals("the last sync, then the file's own date", listOf("sync", "date"), firstFile.takeLast(2))
        assertTrue(shownOnly(a, b))
        assertEquals("one ranged read a window: a head, then chunks 1 and 2", listOf(chunkAt(0), chunkAt(1), chunkAt(2)), windowStarts(a))
        assertTrue("a restore writes nothing to the bucket", writesToTheBucket().isEmpty())
    }

    @Test
    fun theQueueKeepsIdsStepsAndCountsButNoNameAndGoesOnWhereItStopped() {
        val a = put(1, plain(3 * c + 7, 3), name = "Holiday.jpg", folder = "DCIM/Trip/")
        begin(a)
        var syncs = 0
        // The steps of the run are lines in the queue's log until the run's end folds them into the file.
        var steps = ""
        phone.onEvent = {
            if (it == "sync" && ++syncs == 2) {
                stopWith = RestoreStop.USER
                steps = File(folder(), RestoreQueueFile.FILE_NAME + ".log").readText()
            }
        }
        val stopped = run()
        assertEquals(RestoreStatus.STOPPED, stopped.status)
        assertEquals(2L * c, stopped.bytesDone)
        assertTrue("a first line and the first synced count", steps.lines().size > 2)
        val text = File(folder(), RestoreQueueFile.FILE_NAME).readText() + steps
        for (word in listOf("Holiday", "Trip", "DCIM", "jpg", "image/")) assertFalse(word, word in text)
        assertEquals("the hidden row is kept with what was synced", 2L * c, (phone.pending.values.single().synced).toLong())
        stopWith = null
        phone.onEvent = {}
        val end = again()
        assertEquals(RestoreStatus.DONE, end.status)
        assertEquals("the second run fetched only what was not synced", listOf(chunkAt(0), chunkAt(1), chunkAt(2), chunkAt(3)), windowStarts(a))
        assertEquals(1, phone.copiesOf(plains.getValue(a.id)).size)
        assertTrue(shownOnly(a))
    }

    // ------------------------------------------------------------------------------------------------------------- already on this phone

    @Test
    fun whatIsOnThePhoneOrInItsTrashIsLeftOutAndAFileWithNoHashIsComparedBeforeItIsShown() {
        val here = put(1, plain(500, 1))
        phone.add("copy.jpg", plains.getValue(here.id), folder = "Download/")
        val trash = put(2, plain(600, 2))
        phone.add(".trashed-1800000000-IMG_2.jpg", plains.getValue(trash.id), trashed = true)
        val noHash = put(3, plain(c + 5, 3), hashed = false)
        phone.add("saved.jpg", plains.getValue(noHash.id), folder = "Pictures/")
        val fresh = put(4, plain(700, 4), hashed = false)
        begin(here, trash, noHash, fresh)
        val end = run()
        assertEquals(RestoreStatus.DONE, end.status)
        assertEquals(1, end.restored)
        assertEquals(2, end.alreadyHere)
        assertEquals(1, end.inTrash)
        assertEquals("only the two with no hash were fetched", 2, phone.events.count { it == "create" })
        assertTrue("the one found after its download was never shown", shownOnly(fresh))
        assertTrue(phone.pending.isEmpty())
        // The files that are the objects' bytes get the ledger rows they lacked; one in Trash gets none.
        assertEquals("Download/copy.jpg", rowsFor(here).single().key)
        assertEquals("Pictures/saved.jpg", rowsFor(noHash).single().key)
        assertTrue(rowsFor(trash).isEmpty())
        assertEquals(1, phone.copiesOf(plains.getValue(here.id)).size)
    }

    @Test
    fun twoEntriesOfTheSameBytesAreRestoredOnce() {
        val bytes = plain(900, 5)
        val a = put(1, bytes)
        val b = put(2, bytes, name = "IMG_1 copy.jpg", folder = "Pictures/")
        begin(a, b)
        val end = run()
        assertEquals(1, end.restored)
        assertEquals(1, end.alreadyHere)
        assertEquals(1, phone.copiesOf(bytes).size)
        assertEquals(1, phone.publishes.size)
    }

    // ------------------------------------------------------------------------------------------------------------- the file's own date

    @Test
    fun eachFileGetsItsOwnDateOnTheHiddenFileJustBeforeItIsShown() {
        val a = put(1, plain(2 * c + 5, 1))
        val noTaken = put(2, plain(400, 2)).let { e -> e.copy(takenMs = 0).also { entries[e.id] = it } }
        val none = put(3, plain(300, 3)).let { e -> e.copy(takenMs = 0, modifiedMs = 0).also { entries[e.id] = it } }
        begin(a, noTaken, none)
        val end = run()
        assertEquals(RestoreStatus.DONE, end.status)
        assertEquals(3, end.restored)
        assertEquals(0, end.datesNotKept)
        // The date it was taken, else when it was last changed; nothing is asked for a file the list gives neither.
        assertEquals(listOf(a.takenMs, noTaken.modifiedMs), phone.dates.map { it.second })
        assertEquals("on the file's own hidden row", phone.published.keys.take(2), phone.dates.map { it.first })
        // DATE_MODIFIED is that date (whole seconds), and the ledger row says the same, so a backup after the restore uploads nothing for it.
        val row = phone.copiesOf(plains.getValue(a.id)).single()
        assertEquals(a.takenMs / 1000 * 1000, row.modifiedMs)
        assertEquals(row.modifiedMs, rowsFor(a).single().modifiedMs)
        assertEquals(noTaken.modifiedMs, phone.copiesOf(plains.getValue(noTaken.id)).single().modifiedMs)
        assertEquals("no date to keep: the phone's own time", phone.nowMs, phone.copiesOf(plains.getValue(none.id)).single().modifiedMs)
        assertEquals(1_690_000_000_001, RestoreEngine.dateOf(a))
    }

    @Test
    fun aPhoneThatWillNotSetTheDateRestoresTheFileAllTheSameAndCountsIt() {
        val a = put(1, plain(500, 1))
        val b = put(2, plain(c + 600, 2))
        phone.dateRefused = true
        begin(a, b)
        val end = run()
        assertEquals(RestoreStatus.DONE, end.status)
        assertEquals(2, end.restored)
        assertTrue("never a failure", end.failed.isEmpty())
        assertEquals(2, end.datesNotKept)
        assertEquals(2, phone.publishes.size)
        assertEquals("the count is in the saved queue", 2, queue().load()!!.state().datesNotKept)
        for (e in listOf(a, b)) {
            val r = phone.copiesOf(plains.getValue(e.id)).single()
            assertEquals("today's time", phone.nowMs, r.modifiedMs)
            assertEquals("and the ledger row says it, so the next backup still uploads nothing", r.modifiedMs, rowsFor(e).single().modifiedMs)
        }
        // A call that throws (it never should) is the same: published, counted, not failed.
        phone = FakeRestorePhone().also { it.dateThrows = true }
        ledger = MemoryLedger()
        dir = null
        begin(a)
        val thrown = run()
        assertEquals(1, thrown.restored)
        assertEquals(1, thrown.datesNotKept)
        assertTrue(thrown.failed.isEmpty())
    }

    @Test
    fun aDateKeptOnAResumeClearsTheCountOfTheTryBefore() {
        val a = put(1, plain(500, 1))
        phone.dateRefused = true
        begin(a)
        // The date is refused, then the process dies at the publish: the step is saved, the file still hidden.
        phone.onEvent = { if (it == "publish") throw SimulatedKill() }
        try {
            run()
            fail("the process was to die")
        } catch (_: SimulatedKill) {
        }
        assertTrue(queue().load()!!.items.single().dateLost)
        phone.onEvent = {}
        phone.dateRefused = false
        val end = run()
        assertEquals(1, end.restored)
        assertEquals(0, end.datesNotKept)
        assertEquals(a.takenMs / 1000 * 1000, phone.copiesOf(plains.getValue(a.id)).single().modifiedMs)
    }

    @Test
    fun aFileShownWithAnotherSizeIsNeverDeletedAndGetsNoLedgerRow() {
        val a = put(1, plain(500, 1))
        phone.shownSizeOff = 1
        begin(a)
        val end = run()
        assertEquals(mapOf(RestoreWhy.NOT_WRITTEN to 1), end.failed)
        assertFalse("a shown file is never asked to be deleted", "delete" in phone.events)
        assertEquals("it stays on the phone", 1, phone.copiesOf(plains.getValue(a.id)).size)
        assertTrue("nothing says it is backed up", rowsFor(a).isEmpty())
        assertTrue("and nothing is left to delete later", queue().load()!!.orphans.isEmpty())
    }

    // ------------------------------------------------------------------------------------------------------------- every reason

    @Test
    fun aDamagedOrMissingObjectFailsAloneAndLeavesNothingBehind() {
        val ok = put(1, plain(2 * c + 10, 1))
        val tampered = put(2, plain(2 * c + 10, 2)).also { tamper(it, 1) }
        val otherBytes = put(3, plain(500, 3)).let { e -> e.copy(sha256 = sha(plain(500, 99))).also { entries[e.id] = it } }
        val short = put(4, plain(c + 100, 4)).also { e ->
            val o = rig.server.objects.getValue("o/" + e.id)
            rig.server.objects["o/" + e.id] = Stored(o.bytes.copyOf(o.bytes.size - 50), o.meta)
        }
        val gone = put(5, plain(400, 5)).also { rig.server.objects.remove("o/" + it.id) }
        val unlisted = put(6, plain(400, 6)).also { entries.remove(it.id) }
        begin(ok, tampered, otherBytes, short, gone, unlisted)
        val end = run()
        assertEquals(RestoreStatus.DONE, end.status)
        assertEquals(1, end.restored)
        assertEquals(mapOf(RestoreWhy.DAMAGED to 3, RestoreWhy.MISSING to 2), end.failed)
        assertEquals(listOf(tampered, otherBytes, short, gone, unlisted).map { it.id }, end.failedIds)
        assertTrue("only the good file was ever shown, though every chunk of the other-bytes one opened", shownOnly(ok))
        assertEquals(1, phone.publishes.size)
        assertTrue(phone.pending.isEmpty())
        assertEquals("a failed file gets no ledger row", 1, ledger.records(rig.targetId).size)
    }

    @Test
    fun aFileThePhoneDoesNotTakeIsNotWrittenAndItsHiddenRowGoes() {
        val a = put(1, plain(2 * c, 1))
        phone.createFails = true
        begin(a)
        assertEquals(mapOf(RestoreWhy.NOT_WRITTEN to 1), run().failed)
        phone.createFails = false
        phone.writeFailsAt = c + 1L
        queue().retryFailed()
        assertEquals(mapOf(RestoreWhy.NOT_WRITTEN to 1), run().failed)
        assertTrue(phone.pending.isEmpty())
        phone.writeFailsAt = null
        phone.publishFails = true
        queue().retryFailed()
        assertEquals(mapOf(RestoreWhy.NOT_WRITTEN to 1), run().failed)
        assertTrue(phone.pending.isEmpty())
        assertTrue(phone.publishes.isEmpty())
        assertTrue(ledger.records(rig.targetId).isEmpty())
    }

    @Test
    fun aPartFailureIsCountedByReasonAndTryAgainQueuesTheFailedOnly() {
        val ok = put(1, plain(500, 1))
        val damaged = put(2, plain(500, 2)).also { tamper(it, 0) }
        val missing = put(3, plain(500, 3)).also { rig.server.objects.remove("o/" + it.id) }
        val unwritten = put(4, plain(2 * c, 4))
        phone.writeFailsAt = c + 1L
        begin(ok, damaged, missing, unwritten)
        val end = run()
        assertEquals(RestoreStatus.DONE, end.status)
        assertEquals(1, end.restored)
        assertEquals(mapOf(RestoreWhy.DAMAGED to 1, RestoreWhy.MISSING to 1, RestoreWhy.NOT_WRITTEN to 1), end.failed)
        assertEquals(0, end.left)
        // The bucket is put right and the phone takes the file: Try again restores the three, and the first one stays one.
        for (e in listOf(damaged, missing)) rig.server.objects["o/" + e.id] = Stored(seal(rig.master, e.id, plains.getValue(e.id)), emptyMap())
        phone.writeFailsAt = null
        queue().retryFailed()
        val after = run()
        assertEquals(RestoreStatus.DONE, after.status)
        assertEquals(4, after.restored)
        assertTrue(after.failed.isEmpty())
        for (e in listOf(ok, damaged, missing, unwritten)) assertEquals(1, phone.copiesOf(plains.getValue(e.id)).size)
        assertEquals(4, phone.publishes.size)
    }

    // ------------------------------------------------------------------------------------------------------------- room, network, refusals

    @Test
    fun aPhoneWithoutRoomStopsBeforeTheFileAndPartWayAndGoesOnAfterContinue() {
        val a = put(1, plain(3 * c, 1))
        begin(a)
        phone.free = a.size + RestoreEngine.RESERVE_BYTES - 1
        val noRoom = run()
        assertEquals(RestoreStatus.NO_ROOM, noRoom.status)
        assertEquals(1L, noRoom.needBytes)
        assertTrue("not failed", noRoom.failed.isEmpty())
        assertTrue("nothing was fetched", rig.server.requests("GET", "o/").isEmpty())
        phone.free = 64L shl 30
        phone.fullAt = c + 1L
        val full = again()
        assertEquals("a full disk part way", RestoreStatus.NO_ROOM, full.status)
        assertTrue(full.needBytes > 0)
        assertEquals("the hidden row and what was synced stay", c, phone.pending.values.single().synced)
        phone.fullAt = null
        val end = again()
        assertEquals(RestoreStatus.DONE, end.status)
        assertEquals(listOf(chunkAt(0), chunkAt(1), chunkAt(1), chunkAt(2)), windowStarts(a))
        assertEquals(1, phone.copiesOf(plains.getValue(a.id)).size)
    }

    @Test
    fun aBucketThatDoesNotAnswerPausesWithTheFileKeptAndGoesOnFromWhereItWas() {
        val a = put(1, plain(3 * c, 1))
        begin(a)
        val second = "bytes=${chunkAt(1)}-"
        rig.server.inject(times = 2, fault = Fault.Status(503, "SlowDown")) { it.method == "GET" && it.headers["range"]?.startsWith(second) == true }
        val paused = run()
        assertEquals(RestoreStatus.PAUSED_NETWORK, paused.status)
        assertTrue("not failed", paused.failed.isEmpty())
        assertEquals(c, phone.pending.values.single().synced)
        val end = again()
        assertEquals(RestoreStatus.DONE, end.status)
        assertEquals("chunk 0 was not fetched again", 1, windowStarts(a).count { it == chunkAt(0) })
        assertTrue(shownOnly(a))
    }

    @Test
    fun offlineOrOnMobileDataWithoutTheSwitchNothingIsFetched() {
        val a = put(1, plain(500, 1))
        begin(a)
        link = Link.NONE
        assertEquals(RestoreStatus.PAUSED_NETWORK, run().status)
        link = Link.METERED
        assertEquals(RestoreStatus.PAUSED_NETWORK, again().status)
        assertTrue("nothing at all is asked, not even the repository check", rig.server.requests.isEmpty())
        queue().delete()
        begin(a, metered = true)
        assertEquals(RestoreStatus.DONE, run().status)
    }

    @Test
    fun aRefusalOrABucketWhoseAnswersCannotBeUsedStopsTheQueueWithItsWords() {
        val a = put(1, plain(3 * c, 1))
        begin(a)
        var syncs = 0
        phone.onEvent = { if (it == "sync" && ++syncs == 1) rig.consent = false }
        val refused = run()
        assertEquals(RestoreStatus.REFUSED, refused.status)
        assertEquals(CloudWhy.NOT_ALLOWED, refused.refused)
        assertTrue("not failed", refused.failed.isEmpty())
        phone.onEvent = {}
        rig.consent = true
        rig.server.ignoresRange = true
        assertEquals(RestoreStatus.BAD_ANSWERS, again().status)
        rig.server.ignoresRange = false
        assertEquals(RestoreStatus.DONE, again().status)
        assertTrue(shownOnly(a))
    }

    @Test
    fun aBucketOfAnotherKeyIsRefusedBeforeAnythingIsMade() {
        val a = put(1, plain(500, 1))
        val foreign = rig.reader(master = CloudRepo.newMaster())
        try {
            val q = RestoreQueueFile(File(folder(), RestoreQueueFile.FILE_NAME), foreign.stamp)
            q.begin(listOf(a.id to a.size), allowMetered = false)
            val other = ChunkBucket(foreign)
            val end = RestoreEngine(q, other, phone, ledgerSide(), { entries[it] }, other::idOf, running = running).run()
            assertEquals(RestoreStatus.REFUSED, end.status)
            assertEquals(CloudWhy.WRONG_CODE, end.refused)
            assertTrue(phone.events.isEmpty())
            assertTrue(rig.server.requests("GET", "o/").isEmpty())
        } finally {
            foreign.close()
        }
    }

    // ------------------------------------------------------------------------------------------------------------- stops

    @Test
    fun theUsersStopAndAndroidsStopAreToldApartAndBothGoOn() {
        val a = put(1, plain(3 * c, 1))
        begin(a)
        phone.onEvent = { if (it == "sync") stopWith = RestoreStop.SYSTEM }
        assertEquals(RestoreStatus.PAUSED_SYSTEM, run().status)
        phone.onEvent = { if (it == "sync") stopWith = RestoreStop.USER }
        stopWith = null
        assertEquals(RestoreStatus.STOPPED, again().status)
        assertEquals("a paused or stopped queue is not run until Continue", RestoreStatus.STOPPED, run().status)
        phone.onEvent = {}
        stopWith = null
        assertEquals(RestoreStatus.DONE, again().status)
        assertEquals(1, phone.copiesOf(plains.getValue(a.id)).size)
    }

    @Test
    fun aPhoneThatCannotTellWhatIsOnItPausesAndJudgesNothing() {
        var lookFails = false
        phone = object : FakeRestorePhone() {
            override fun look(uri: String): RowState {
                if (lookFails) throw java.io.IOException("MediaStore did not answer")
                return super.look(uri)
            }
        }
        val a = put(1, plain(3 * c, 1))
        begin(a)
        for (cannot in listOf<(Boolean) -> Unit>({ phone.everything = !it }, { phone.originals = !it }, { phone.libraryFails = it })) {
            cannot(true)
            assertEquals(RestoreStatus.CANNOT_TELL, again().status)
            cannot(false)
        }
        assertTrue("nothing was made", phone.events.isEmpty())
        assertTrue("nothing of the object was read", rig.server.requests("GET", "o/" + a.id).isEmpty())
        // MediaStore stops answering while a file is part way: its row is not judged, and stays.
        var syncs = 0
        phone.onEvent = { if (it == "sync" && ++syncs == 1) stopWith = RestoreStop.SYSTEM }
        assertEquals(RestoreStatus.PAUSED_SYSTEM, again().status)
        stopWith = null
        phone.onEvent = {}
        lookFails = true
        assertEquals(RestoreStatus.CANNOT_TELL, again().status)
        assertEquals("the hidden row is kept", 1, phone.pending.size)
        lookFails = false
        assertEquals(RestoreStatus.DONE, again().status)
        assertEquals(1, phone.copiesOf(plains.getValue(a.id)).size)
    }

    @Test
    fun aRestoreNeverRunsBesideABackup() {
        val a = put(1, plain(500, 1))
        begin(a)
        running.enter()
        assertEquals("a backup got in first", RestoreStatus.PAUSED_BACKUP, run().status)
        assertTrue(rig.server.requests("GET", "o/").isEmpty())
        running.exit()
        // While the restore runs, a backup cannot get in.
        var backupGotIn: Boolean? = null
        phone.onEvent = { if (backupGotIn == null) backupGotIn = running.tryEnter().also { if (it) running.exit() } }
        assertEquals(RestoreStatus.DONE, again().status)
        assertEquals(false, backupGotIn)
        assertTrue("and it lets go at the end", running.tryEnter())
    }

    @Test
    fun aSessionClosedOrAListThatFailsDuringALookUpEndsTheRunSavedNeverGoing() {
        val a = put(1, plain(500, 1))
        phone.add("other.jpg", plain(300, 2))
        val own = rig.reader()
        val q = RestoreQueueFile(File(folder(), RestoreQueueFile.FILE_NAME), own.stamp)
        q.begin(listOf(a.id to a.size), allowMetered = false)
        val b = ChunkBucket(own)
        // The user's Stop closes the worker's session while the restore works out the ids of the library's files.
        var pressed = false
        val closing = RestoreEngine(q, b, phone, ledgerSide(), { entries[it] }, {
            pressed = true
            own.close()
            b.idOf(it)
        }, stop = { if (pressed) RestoreStop.USER else null }, running = running)
        assertEquals(RestoreStatus.STOPPED, closing.run().status)
        assertEquals(RestoreStatus.STOPPED, q.load()!!.status)
        assertTrue("and it let go", running.tryEnter().also { if (it) running.exit() })
        q.continueNow()
        val failing = RestoreEngine(q, bucket, phone, ledgerSide(), { throw java.io.IOException("the list could not be read") }, bucket::idOf, running = running)
        assertEquals(RestoreStatus.PAUSED_SYSTEM, failing.run().status)
        assertEquals(RestoreStatus.PAUSED_SYSTEM, q.load()!!.status)
        assertTrue(phone.events.isEmpty())
    }

    @Test
    fun theSavedListClearedWhileARestoreRunsPausesItAndKeepsTheHiddenRowNeverMissing() {
        val a = put(1, plain(500, 1))
        val b = put(2, plain(2 * c, 2))
        LibraryBucket.put(rig, LibraryKit.name(1), 1, listOf(a))
        LibraryBucket.put(rig, LibraryKit.name(2), 2, listOf(b))
        val root = File(tmp.newFolder(), SegmentCache.ROOT)
        fun list() = LibraryRestoreList(LibraryIndex(reader, SegmentCache(root, reader.stamp) { 1L shl 40 }), allowMetered = false)
        // b is part way: its hidden row is made, nothing synced yet.
        val uri = phone.create(b)
        begin(a, b)
        queue().save(QueueData(RestoreStatus.GOING, listOf(QueuedItem(a.id, a.size), QueuedItem(b.id, b.size, Step.WRITING, uri, 0))))
        // "Clear saved copies" on the library screen while a is shown: the list this run read is gone from the disk.
        phone.onEvent = { if (it == "publish") LibraryIndex(reader, SegmentCache(root, reader.stamp) { 1L shl 40 }).clear() }
        val run = list()
        val paused = RestoreEngine(queue(), bucket, phone, ledgerSide(), run::entry, bucket::idOf, { stopWith }, running, { clock++ }, window = 1, syncEvery = c.toLong()).run()
        assertTrue("paused, not done: ${paused.status}", paused.status != RestoreStatus.DONE && paused.status != RestoreStatus.GOING)
        assertTrue("b is not failed", paused.failed.isEmpty())
        assertEquals(1, paused.restored)
        assertEquals("b's hidden row is kept", setOf(uri), phone.pending.keys)
        // Continue: the next run reads the list again and b is restored into the same row.
        phone.onEvent = {}
        queue().continueNow()
        val again = list()
        val end = RestoreEngine(queue(), bucket, phone, ledgerSide(), again::entry, bucket::idOf, { stopWith }, running, { clock++ }, window = 1, syncEvery = c.toLong()).run()
        assertEquals(RestoreStatus.DONE, end.status)
        assertEquals(2, end.restored)
        assertEquals(1, phone.copiesOf(plains.getValue(b.id)).size)
        assertTrue(shownOnly(a, b))
    }

    @Test
    fun aDeletedFileBehindAPartThatCannotBeReadFailsAsMissingAndTheRunGoesOnToTheNext() {
        val a = put(1, plain(500, 1))
        val b = put(2, plain(700, 2))
        val late = 4_000_000_000_000L
        LibraryBucket.put(rig, LibraryKit.name(1), 1, listOf(a, b))
        LibraryBucket.put(rig, LibraryKit.name(2), ("""{"seg":1,"seq":2,"replaces":[]}""" + "\n" + rig.tombstone(a.id, late, late)).toByteArray())
        val root = File(tmp.newFolder(), SegmentCache.ROOT)
        fun run(): RestoreState {
            val list = LibraryRestoreList(LibraryIndex(reader, SegmentCache(root, reader.stamp) { 1L shl 40 }), allowMetered = false)
            return RestoreEngine(queue(), bucket, phone, ledgerSide(), list::entry, bucket::idOf, { stopWith }, running, { clock++ }, window = 1, syncEvery = c.toLong(), deletedOnPurpose = list::deleted).run()
        }
        // The list read whole: the tombstone is the last word.
        begin(a, b)
        val whole = run()
        assertEquals(RestoreStatus.DONE, whole.status)
        assertEquals(mapOf(RestoreWhy.DELETED_FROM_BACKUP to 1), whole.failed)
        assertEquals(1, whole.restored)
        // A later part does not open (it may hold the entry that put a back), a's object still held: a is missing, never "deleted", and the run is not paused at it.
        rig.server.objects["x/" + LibraryKit.name(3)] = Stored(ByteArray(64) { 7 }, emptyMap())
        dir = null
        phone = FakeRestorePhone()
        ledger = MemoryLedger()
        begin(a, b)
        val damaged = run()
        assertEquals("the run ends, it does not stop at the item for every Continue", RestoreStatus.DONE, damaged.status)
        assertEquals(mapOf(RestoreWhy.MISSING to 1), damaged.failed)
        assertEquals(listOf(a.id), damaged.failedIds)
        assertEquals("the file after it is restored", 1, damaged.restored)
    }

    @Test
    fun aStopThatCameDuringALongLookWritesNoLedgerRowAndContinueWritesIt() {
        val a = put(1, plain(500, 1))
        begin(a)
        // The stop comes while the file is being shown (as it would during a tier C hash): Stop using may clear the ledger meanwhile.
        phone.onEvent = { if (it == "publish") stopWith = RestoreStop.USER }
        assertEquals(RestoreStatus.STOPPED, run().status)
        assertTrue("no row after the stop", rowsFor(a).isEmpty())
        assertEquals(Step.PUBLISHED, queue().load()!!.items.single().step)
        phone.onEvent = {}
        stopWith = null
        assertEquals(RestoreStatus.DONE, again().status)
        assertEquals("Continue writes it, for the file as shown", 1, rowsFor(a).size)
        assertEquals(1, phone.publishes.size)
    }

    @Test
    fun aQueueRemovedUnderTheRunIsNotMadeAgainAndTheRunSaysNothing() {
        val a = put(1, plain(2 * c, 1))
        val b = put(2, plain(300, 2))
        begin(a, b)
        val file = File(folder(), RestoreQueueFile.FILE_NAME)
        val states = ArrayList<RestoreState>()
        // Clear (or Stop using) while the run waited for a slow phone: the file goes under it.
        phone.onEvent = { if (it == "create") file.delete() }
        val end = engine(onState = { states += it }).run()
        assertEquals("a quiet end, nobody's to show", RestoreState(), end)
        assertFalse("the queue is not made again", file.exists())
        assertTrue(states.isEmpty())
        assertTrue(ledger.records(rig.targetId).isEmpty())
        assertTrue(phone.publishes.isEmpty())
        assertTrue("the hidden row made just before went", phone.pending.isEmpty())
    }

    @Test
    fun aRowWhoseUriCouldNotBeSavedGoesAtOnce() {
        val a = put(1, plain(500, 1))
        begin(a)
        var full = false
        phone.onEvent = { if (it == "create") full = true }
        val q = queue(
            writer = { f, b -> if (full) throw java.io.IOException("no room") else RestoreQueueFile.writeSynced(f, b) },
            appender = { f, b -> if (full) throw java.io.IOException("no room") else RestoreQueueFile.appendSynced(f, b) },
        )
        assertEquals(RestoreStatus.NO_ROOM, engine(queue = q).run().status)
        assertTrue("the hidden row nothing knows of went", phone.pending.isEmpty())
        assertEquals("delete", phone.events.last())
        assertEquals("the queue is as it was", Step.WAITING, queue().load()!!.items.single().step)
    }

    @Test
    fun aRestoredFileDeletedSinceIsNoReasonToSkipTheSameBytesOnTryAgain() {
        val bytes = plain(900, 5)
        val b = put(2, bytes, name = "IMG_1 copy.jpg", folder = "Pictures/")
        val a = put(1, bytes)
        tamper(b, 0)
        begin(b, a)
        val first = run()
        assertEquals(1, first.restored)
        assertEquals(1, first.failedCount)
        // The restored copy is deleted on the phone, and b's object is whole again: Try again must restore b, not count it as here.
        phone.items.remove(phone.copiesOf(bytes).single().mediaId)
        put(2, bytes, name = "IMG_1 copy.jpg", folder = "Pictures/")
        queue().retryFailed()
        val second = run()
        assertEquals(2, second.restored)
        assertEquals(0, second.alreadyHere)
        assertEquals(1, phone.copiesOf(bytes).size)
        assertEquals(2, phone.publishes.size)
    }

    @Test
    fun aListThatRefusesOrThatTheNetworkWithholdsEndsTheRunWithItsOwnReason() {
        val a = put(1, plain(500, 1))
        for ((thrown, status) in listOf(
            CloudUnavailable(CloudWhy.NOT_ALLOWED) to RestoreStatus.REFUSED,
            ListUnreachable(OpenWhy.OFFLINE) to RestoreStatus.PAUSED_NETWORK,
            ListUnreachable(OpenWhy.UNREACHABLE) to RestoreStatus.PAUSED_NETWORK,
            java.io.IOException("a part cannot be read") to RestoreStatus.PAUSED_SYSTEM,
        )) {
            queue().delete()
            begin(a)
            val end = RestoreEngine(queue(), bucket, phone, ledgerSide(), { throw thrown }, bucket::idOf, { stopWith }, running, { clock++ }).run()
            assertEquals("$thrown", status, end.status)
            assertEquals(if (thrown is CloudUnavailable) CloudWhy.NOT_ALLOWED else null, end.refused)
            assertEquals(status, queue().load()!!.status)
            assertTrue(end.failed.isEmpty())
        }
        assertTrue(phone.events.isEmpty())
    }

    // ------------------------------------------------------------------------------------------------------------- kills and resumes

    @Test
    fun aKillAtAnyStepResumesToEachFileOnceVerifiedWithOneLedgerRow() {
        val a = put(1, plain(2 * c + 500, 1))
        val b = put(2, plain(c + 10, 2), hashed = false)
        val here = put(3, plain(700, 3))
        var k = 1
        while (true) {
            phone = FakeRestorePhone().also { it.add("copy.jpg", plains.getValue(here.id), folder = "Download/") }
            ledger = MemoryLedger()
            dir = null
            begin(a, b, here)
            var ticks = 0
            var killedAt = ""
            var before = ""
            var steps = 0
            fun kill(what: String) {
                killedAt = what
                phone.crash()
                throw SimulatedKill()
            }
            phone.onEvent = { what ->
                if (++ticks == k) kill(what)
                before = what
            }
            val dying = queue(writer = { f, bytes ->
                if (++ticks == k) {
                    // Half of the new queue reaches the disk, then the process is gone.
                    FileOutputStream(f).use { it.write(bytes, 0, bytes.size / 2) }
                    kill("save")
                }
                before = "save"
                RestoreQueueFile.writeSynced(f, bytes)
            }, appender = { f, bytes ->
                if (++ticks == k) {
                    // Half of the step's line reaches the log, then the process is gone.
                    FileOutputStream(f, true).use { it.write(bytes, 0, bytes.size / 2) }
                    kill("save")
                }
                before = "save"
                steps++
                RestoreQueueFile.appendSynced(f, bytes)
            })
            val dyingLedger = object : LedgerSide {
                override fun records() = ledger.records(rig.targetId)

                override fun record(record: BackupRecord) {
                    if (++ticks == k) kill("record")
                    before = "record"
                    ledger.record(rig.targetId, record)
                }
            }
            val killed = try {
                engine(queue = dying, ledger = dyingLedger).run()
                false
            } catch (_: SimulatedKill) {
                true
            }
            if (!killed) {
                assertTrue("the saves of a run are steps in the log: $steps", steps > 8)
                break
            }
            phone.onEvent = {}
            val end = run()
            val at = "kill at step $k ($killedAt after $before)"
            assertEquals(at, RestoreStatus.DONE, end.status)
            assertEquals(at, 2, end.restored)
            assertEquals(at, 1, end.alreadyHere)
            assertTrue(at, end.failed.isEmpty())
            assertEquals(at, 0, end.datesNotKept)
            for (e in listOf(a, b, here)) assertEquals(at, 1, phone.copiesOf(plains.getValue(e.id)).size)
            assertTrue("$at: an unverified file was shown", shownOnly(a, b))
            assertEquals(at, 2, phone.publishes.size)
            // A kill after a hidden row was made and before its Uri was saved leaves that row, hidden and never shown.
            val orphan = killedAt == "save" && before == "create"
            assertEquals(at, if (orphan) 1 else 0, phone.pending.size)
            val rows = ledger.records(rig.targetId)
            // A kill after a publish and before its step was saved: what the row holds after it may be an edit, so it gets no ledger row (a second
            // upload, never an edit left out). Every other kill point ends with exactly one row per file.
            val shownUnsaved = killedAt == "save" && before == "publish"
            val paths = rows.values.map { it.destPath }.sorted()
            if (shownUnsaved) {
                assertEquals(at, 2, paths.size)
                assertTrue(at, "o/" + here.id in paths)
            } else {
                assertEquals(at, listOf(a, b, here).map { "o/" + it.id }.sorted(), paths)
            }
            val sources = phone.sources().associateBy { it.key }
            for (r in rows.values) assertTrue(at, sources[r.key]?.let { it.sizeBytes == r.sizeBytes && it.modifiedMs == r.modifiedMs } == true)
            k++
        }
        assertTrue("every step was a kill point: $k", k > 25)
    }

    @Test
    fun aResumeWritesTheLedgerRowOnlyForTheFileExactlyAsItsPublishShowedIt() {
        // A kill between the saved publish and its ledger row; then the row is as shown (a ledger row), or edited since (none).
        for (edited in listOf(false, true)) {
            phone = FakeRestorePhone()
            ledger = MemoryLedger()
            dir = null
            val a = put(1, plain(c + 40, 1))
            begin(a)
            val dyingLedger = object : LedgerSide {
                override fun records() = ledger.records(rig.targetId)

                override fun record(record: BackupRecord) = throw SimulatedKill()
            }
            try {
                engine(ledger = dyingLedger).run()
                fail("the process was to die")
            } catch (_: SimulatedKill) {
            }
            val saved = queue().load()!!.items.single()
            assertEquals(Step.PUBLISHED, saved.step)
            val row = phone.copiesOf(plains.getValue(a.id)).single()
            assertEquals(Shown(row.mediaId, row.sizeBytes, row.modifiedMs), saved.shown)
            // Edited in place, the same size (a change of a few bytes): only the time says it is not the file that was shown.
            if (edited) phone.edit(row.mediaId, plain(c + 40, 9), modifiedMs = 1_860_000_000_000)
            val end = run()
            assertEquals(RestoreStatus.DONE, end.status)
            assertEquals(1, end.restored)
            val s = phone.sources().single()
            if (edited) {
                assertTrue("an edited file is never said to be backed up by the object", rowsFor(a).isEmpty())
            } else {
                assertEquals(BackupRecord(s.key, s.sizeBytes, s.modifiedMs, "o/" + a.id, rowsFor(a).single().atMs), rowsFor(a).single())
            }
        }
    }

    @Test
    fun aKeptPartIsHashedAgainFromThePhoneSoAChangeInItFailsTheFile() {
        val a = put(1, plain(3 * c, 1))
        begin(a)
        phone.onEvent = { if (it == "sync") stopWith = RestoreStop.USER }
        run()
        stopWith = null
        phone.onEvent = {}
        // A byte of the part already written changes on the phone while the restore waits.
        val p = phone.pending.values.single()
        p.bytes[100] = (p.bytes[100].toInt() xor 1).toByte()
        val end = again()
        assertEquals(mapOf(RestoreWhy.DAMAGED to 1), end.failed)
        assertTrue(phone.publishes.isEmpty())
        assertTrue(phone.pending.isEmpty())
    }

    @Test
    fun aHiddenRowThatWentOrLostBytesStartsTheFileAgainAndJunkPastWhatWasSyncedIsCut() {
        val a = put(1, plain(3 * c, 1))
        begin(a)
        phone.onEvent = { if (it == "sync") stopWith = RestoreStop.USER }
        run()
        stopWith = null
        // Android removed the hidden row (it expires after about a week).
        phone.pending.clear()
        assertEquals(RestoreStatus.STOPPED, run().status)
        assertEquals(RestoreStatus.STOPPED, again().status)
        assertEquals(1, phone.pending.size)
        // The row holds less than was synced: the file starts again.
        val p = phone.pending.values.single()
        p.bytes = p.bytes.copyOf(10)
        stopWith = null
        phone.onEvent = {}
        val writesBefore = windowStarts(a).size
        assertEquals(RestoreStatus.DONE, again().status)
        assertEquals("all three windows again", writesBefore + 3, windowStarts(a).size)
        assertTrue(shownOnly(a))
        assertEquals(1, phone.copiesOf(plains.getValue(a.id)).size)
    }

    @Test
    fun junkAKillLeftPastTheSyncedPartIsCutAndAnEntryWithNoHashIsFetchedAgainWhole() {
        // The last chunk is shorter than the junk: a file that kept it would be too long, and fail.
        val a = put(1, plain(2 * c + 500, 1))
        val b = put(2, plain(3 * c, 2), hashed = false)
        begin(a, b)
        var syncs = 0
        phone.onEvent = { if (it == "sync" && ++syncs == 2) stopWith = RestoreStop.SYSTEM }
        run()
        phone.crash()
        stopWith = null
        syncs = 0
        // a ends with one sync; b stops after its second.
        phone.onEvent = { if (it == "sync" && ++syncs == 3) stopWith = RestoreStop.SYSTEM }
        assertEquals(RestoreStatus.PAUSED_SYSTEM, again().status)
        assertEquals("a: chunk 2 only after the junk was cut", listOf(chunkAt(0), chunkAt(1), chunkAt(2)), windowStarts(a))
        phone.crash()
        stopWith = null
        phone.onEvent = {}
        val end = again()
        assertEquals(RestoreStatus.DONE, end.status)
        assertEquals(2, end.restored)
        assertEquals("b: nothing checks a kept part of it, so it came again from the start", 2, windowStarts(b).count { it == chunkAt(0) })
        assertTrue(shownOnly(a, b))
        assertEquals(2, phone.publishes.size)
    }

    @Test
    fun aFileLongerThanTheObjectIsNeverShownEvenWhenEveryWrittenByteHashesRight() {
        // A phone whose cut does nothing: what a kill left past the synced part stays in the file, after the last chunk.
        val a = put(1, plain(2 * c + 500, 1))
        begin(a)
        var syncs = 0
        phone.onEvent = { if (it == "sync" && ++syncs == 2) stopWith = RestoreStop.SYSTEM }
        run()
        phone.crash()
        phone.cutIgnored = true
        stopWith = null
        phone.onEvent = {}
        val end = again()
        assertEquals(mapOf(RestoreWhy.DAMAGED to 1), end.failed)
        assertTrue(phone.publishes.isEmpty())
        assertTrue(phone.pending.isEmpty())
    }

}

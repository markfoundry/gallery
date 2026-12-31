package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.BackupRunning
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.SourceReader
import com.markfoundry.sealedbucket.backup.cloud.library.CloudChunks
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryIndex
import com.markfoundry.sealedbucket.backup.cloud.library.SegmentCache
import com.markfoundry.sealedbucket.backup.cloud.restore.ChunkBucket
import com.markfoundry.sealedbucket.backup.cloud.restore.FakeRestorePhone
import com.markfoundry.sealedbucket.backup.cloud.restore.LedgerOf
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreEngine
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreQueueFile
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.time.ZoneId
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The proof that batches of user data under `u/` (kind 6, docs/USER_DATA_SYNC.md section 2) are invisible to every reader the package has
 * today. A repository made by a real backup run is read the ways a phone reads one (the setup's look, the library's list, the weekly check
 * inside a backup run, a restore to a new phone), then read again with `u/` holding good batches, a stray, an object that is no container
 * and one past the size limit. The answers must be equal, the requests must be equal, and no request may name `u/`.
 *
 * **It can fail**: the last step puts the same objects under `x/`, where readers do look, and requires that the answers change.
 */
class UserDataInvisibleTest {
    @get:Rule val tmp = TemporaryFolder()

    private var prefix = ""
    private val rig by lazy { CloudRig(tmp.newFolder(), prefix = prefix).also { it.writeRepo() } }
    private val utc = ZoneId.of("UTC")
    private var clock = 1_800_000_000_000L
    private val day = 24L * 3_600_000
    private val first = FakeRestorePhone()
    private val ledger = MemoryLedger()

    @After
    fun stop() = rig.close()

    private fun backup() = BackupEngine(rig.target(), ledger, SourceReader { s -> first.items[s.mediaId]?.let { ByteArrayInputStream(it.bytes) } }, BackupArrangement.BY_DATE, utc) { clock++ }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private class Read(val answers: List<String>, val requests: List<String>)

    /** Everything a phone reads of this bucket, as text, and every request that took (sorted: some reads run side by side). */
    private fun readAll(): Read {
        rig.server.requests.clear()
        val out = ArrayList<String>()
        out += "the setup's look: " + CloudSetup.probe(rig.s3()).javaClass.simpleName

        val reader = rig.reader()
        val library = LibraryIndex(reader, SegmentCache(File(tmp.newFolder(), SegmentCache.ROOT), reader.stamp) { Long.MAX_VALUE })
        val visit = runBlocking { library.visit(false) }
        val done = visit as? LibraryIndex.Visit.Done ?: throw AssertionError("the library's visit did not end: ${visit.javaClass.simpleName}")
        out += "the library: ${done.rows.size} rows, ${done.health}, " + (0 until done.rows.size).map { done.rows.id(it) }
        // The list set beside the bucket's own objects (spec/LIBRARY_CHECK.md): o/ is listed, and an object no entry names is read.
        val checked = runBlocking { library.checkObjects(allowMetered = false) } ?: throw AssertionError("the library's check gave nothing")
        out += "the library's check: ${checked.rows.size} rows, ${checked.health}, " + (0 until checked.rows.size).map { checked.rows.id(it) }

        // A week on, so the run checks its index against the bucket's objects.
        rig.nowMs += 8 * day
        val target = rig.target()
        val run = BackupEngine(target, ledger, SourceReader { s -> first.items[s.mediaId]?.let { ByteArrayInputStream(it.bytes) } }, BackupArrangement.BY_DATE, utc) { clock++ }.run(first.sources())
        out += "the run: ${run.end} copied ${run.copied} already there ${run.alreadyThere} failed ${run.failed} lost ${run.lost}"
        out += "the weekly check: ${CoreKit.strays(target)}, damaged ${target.damagedCount()}"
        val entries = rig.indexEntries().associateBy { it.id }
        out += "the index: " + entries.keys.sorted()

        val phone = FakeRestorePhone()
        phone.nowMs = 1_850_000_000_000L
        val bucket = ChunkBucket(reader)
        val queue = RestoreQueueFile(File(tmp.newFolder(), RestoreQueueFile.FILE_NAME), reader.stamp)
        queue.begin(entries.keys.sorted().map { it to entries.getValue(it).size }, allowMetered = false)
        val end = RestoreEngine(queue, bucket, phone, LedgerOf(MemoryLedger(), rig.targetId), { entries[it] }, bucket::idOf, running = BackupRunning(), now = { clock++ }).run()
        reader.close()
        out += "the restore: ${end.status} restored ${end.restored} already here ${end.alreadyHere}, " + phone.items.values.map { it.row.name + " " + sha(it.bytes) }.sorted()
        return Read(out, rig.server.requests.map { it.toString() }.sorted())
    }

    private fun batch(n: Int, size: Int): Pair<String, Stored> {
        val name = "%032x".format(n)
        return name to Stored(CloudSeal.seal(rig.master, CloudFormat.KIND_USER_DATA, CloudIndex.segmentId(name)!!, Random(n).nextBytes(size)), emptyMap())
    }

    /** Under [folder]: three good batches, an object that is no container, one past a batch's size limit, and two strays. */
    private fun put(folder: String) {
        val at = rig.prefix + folder
        for ((name, stored) in listOf(batch(1, 0), batch(2, 900), batch(3, 70_001))) rig.server.objects[at + name] = stored
        rig.server.objects[at + "%032x".format(4)] = Stored(byteArrayOf(1, 2, 3), emptyMap())
        rig.server.objects[at + "%032x".format(5)] = Stored(ByteArray(2 * 1024 * 1024 + 500), emptyMap())
        rig.server.objects[at + "readme.txt"] = Stored(ByteArray(10), emptyMap())
        // Shaped as an original and long enough to be read as one (its first 2,088 bytes), so a reader that took it for an object would ask for it.
        rig.server.objects[at + "o/" + "ab".repeat(32)] = Stored(ByteArray(3_000), emptyMap())
    }

    @Test
    fun aRepositoryReadsTheSameWithBatchesOfUserDataInItAndNoRequestNamesThem() = proof("")

    @Test
    fun theSameInAFolderOfTheBucketWhereTheListingsNameThePrefix() = proof("phone/")

    /** A request names `u/` when its path, or any value of its query once decoded, has the folder `u/` right after the repository's prefix. */
    private fun namesUserData(request: String): Boolean {
        val decoded = java.net.URLDecoder.decode(request, Charsets.UTF_8)
        val under = rig.prefix + "u/"
        return "/${rig.server.bucket}/$under" in decoded || "=$under" in decoded
    }

    private fun proof(folder: String) {
        prefix = folder
        first.add("IMG_1.jpg", Random(1).nextBytes(2 * CloudChunks.CHUNK + 300), modifiedMs = 1_700_000_000_000)
        first.add("VID_2.mp4", Random(2).nextBytes(70_000), modifiedMs = 1_700_000_100_000, mime = "video/mp4")
        first.add("IMG_3.jpg", Random(3).nextBytes(4_000), modifiedMs = 1_700_000_200_000)
        assertEquals(3, backup().run(first.sources()).copied)
        // Once, so that whatever a first week's check settles is settled before the two reads that are compared.
        readAll()
        val keys = rig.server.objects.keys.toSortedSet()

        val plain = readAll()
        assertEquals("reading writes nothing", keys, rig.server.objects.keys.toSortedSet())
        assertTrue("the reads are real ones: ${plain.answers}", plain.answers.any { it.startsWith("the library: 3 rows") } && plain.answers.any { it.startsWith("the restore: DONE restored 3") })
        assertTrue("the weekly check ran", plain.requests.any { "=${rig.prefix}o/" in java.net.URLDecoder.decode(it, Charsets.UTF_8) })

        put("u/")
        val with = readAll()
        assertEquals("every answer is the same with u/ there", plain.answers, with.answers)
        assertEquals("and so is every request", plain.requests, with.requests)
        assertTrue("u/ is never listed or read: ${with.requests}", with.requests.none(::namesUserData))
        // The check itself sees a listing or a read of u/ when there is one, with and without a prefix.
        assertTrue(namesUserData("GET /${rig.server.bucket}?list-type=2&prefix=" + java.net.URLEncoder.encode(rig.prefix + "u/", Charsets.UTF_8)))
        assertTrue(namesUserData("GET /${rig.server.bucket}/${rig.prefix}u/" + "0".repeat(32)))
        assertTrue(plain.requests.none(::namesUserData))
        assertEquals("and nothing under u/ was touched", keys + rig.server.objects.keys.filter { it.startsWith(rig.prefix + "u/") }, rig.server.objects.keys.toSortedSet())
        assertEquals(7, rig.server.objects.keys.count { it.startsWith(rig.prefix + "u/") })

        // So that this test can fail: the same objects where readers do look are seen.
        rig.server.objects.keys.removeAll { it.startsWith(rig.prefix + "u/") }
        put("x/")
        val seen = readAll()
        assertNotEquals("the same objects under x/ change the answers", plain.answers, seen.answers)
        assertNotEquals(plain.requests, seen.requests)
    }

    /** The library's list and its check of `o/`, as ids, and every key a GET named. */
    private fun libraryIds(): Pair<List<String>, List<String>> {
        rig.server.requests.clear()
        val reader = rig.reader()
        val library = LibraryIndex(reader, SegmentCache(File(tmp.newFolder(), SegmentCache.ROOT), reader.stamp) { Long.MAX_VALUE })
        val done = runBlocking { library.visit(false) } as? LibraryIndex.Visit.Done ?: throw AssertionError("the library's visit did not end")
        val checked = runBlocking { library.checkObjects(allowMetered = false) } ?: throw AssertionError("the library's check gave nothing")
        reader.close()
        val ids = (0 until done.rows.size).map { "listed " + done.rows.id(it) } + (0 until checked.rows.size).map { "checked " + checked.rows.id(it) }
        return ids to rig.server.requests("GET").map { it.key }.filter { it.isNotEmpty() }.sorted()
    }

    @Test
    fun aProviderThatIgnoresThePrefixNeverMakesABatchOfUserDataAnObjectOfTheLibrary() {
        first.add("IMG_1.jpg", Random(1).nextBytes(4_000), modifiedMs = 1_700_000_000_000)
        first.add("IMG_2.jpg", Random(2).nextBytes(5_000), modifiedMs = 1_700_000_100_000)
        assertEquals(2, backup().run(first.sources()).copied)
        // One object the list does not name, so the check has something to find and read.
        val lost = rig.segments().last()
        rig.server.objects.remove(lost)
        rig.server.listIgnoresPrefix = true
        val (plainIds, plainGets) = libraryIds()
        assertTrue("the check found the objects the list lost: $plainIds", plainIds.any { it.startsWith("checked ") })
        put("u/")
        val (ids, gets) = libraryIds()
        assertEquals("the same files, listed and found, with u/ named in every listing", plainIds, ids)
        assertTrue("no key under u/ is read as an object, a thumbnail or a segment: $gets", gets.none { it.startsWith("u/") })
        assertEquals(plainGets, gets)
    }

    @Test
    fun aFolderThatHoldsOnlyUserDataIsNotTakenForAnEmptyOneOrForARepository() {
        val empty = CloudRig(tmp.newFolder())
        try {
            assertEquals(CloudSetup.Probe.New, CloudSetup.probe(empty.s3()))
            for ((name, stored) in listOf(batch(1, 10))) empty.server.objects["u/$name"] = stored
            assertEquals(CloudSetup.Probe.NotEmpty, CloudSetup.probe(empty.s3()))
            assertEquals(CloudSetup.Created.Occupied, CloudSetup.create(empty.s3(), empty.code, empty.master))
        } finally {
            empty.close()
        }
    }

    @Test
    fun aRepositoryInAFolderNamedUIsStillReadAndItsObjectsAreStraysToTheFolderAbove() {
        // `u` is not a reserved name (section 2.2): a backup already set up in `phone/u/` keeps working.
        assertTrue("u" !in CloudFormat.TOP_NAMES)
        val inner = CloudRig(tmp.newFolder(), prefix = "phone/u/").also { it.writeRepo() }
        try {
            assertTrue(CloudSetup.probe(inner.s3()) is CloudSetup.Probe.Existing)
        } finally {
            inner.close()
        }
    }
}

package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.KeyedTarget
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.domain.BackupSource
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import java.security.MessageDigest
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Skipping files the bucket holds when the list has **no hash** for them (spec/LIBRARY_CHECK.md section 4, the rebuild drill's third finding): an entry made
 * again from an object's own block says nothing of its bytes, so a file of exactly that size is compared by reading the object back, every chunk
 * checked, and the list is told the hash. The real engine, target, client and library index against the signature-checking fake.
 */
class ReadBackTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val phone = MemoryPhone()
    private val ledger = MemoryLedger()
    private var clock = 1_800_000_000_000L
    private val week = 8L * 24 * 3_600_000

    @After
    fun stop() = rig.close()

    private fun engine(target: KeyedTarget) = BackupEngine(target, ledger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }

    private fun skipping(readBack: Boolean? = true) = rig.target(contents = rig.contents(), readBackHolders = readBack)

    private fun sha(bytes: ByteArray) = CloudKeys.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** The file's time changes and nothing else (a copy tool, a restore of the phone): a new id for the same bytes. */
    private fun touched(s: BackupSource): BackupSource {
        val next = s.copy(modifiedMs = s.modifiedMs + 5_000)
        phone.edit(s.mediaId, phone.content(s.mediaId), next.modifiedMs)
        return next
    }

    /** The newest segment goes from the bucket, and the next run's check (made due) writes its files' entries again from their blocks: no hash. */
    private fun loseTheNewestSegmentAndRebuild(sources: List<BackupSource>) {
        rig.server.objects.remove(rig.segments().maxByOrNull { seqOf(it) }!!)
        rig.nowMs += week
        engine(rig.target(contents = null)).run(sources)
    }

    private fun seqOf(key: String): Int {
        val name = key.removePrefix(rig.prefix + "x/")
        return CloudEntry.parseSegment(CloudSeal.open(rig.master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(name)!!, rig.objectBytes("x/$name")))!!.seq
    }

    private fun uploads() = rig.server.requests("PUT", "o/").size

    /** Ranged reads of an original past its head: a read-back's. */
    private fun chunkReads(id: String) = rig.server.requests("GET", "o/$id").filter { it.headers["range"]?.startsWith("bytes=0-") == false }

    @Test
    fun asAPhoneHasItAFileIsNeverSkippedAgainstARebuiltEntryItIsUploadedAndGetsAFullEntryWithItsHash() {
        val early = (1L..2L).map { phone.add(it, size = 900 + it.toInt()) }
        engine(skipping(readBack = null)).run(early)
        val late = listOf(phone.add(4, size = 777))
        engine(skipping(readBack = null)).run(early + late)
        loseTheNewestSegmentAndRebuild(early + late)
        rig.server.requests.clear()
        val next = (early + late).map(::touched)
        val result = engine(skipping(readBack = null)).run(next)
        assertEquals("the one whose entry was rebuilt is sent again", 1, result.copied)
        assertEquals(2, result.duplicates)
        assertEquals("nothing is read back", 0, chunkReads(rig.idOf(late[0])).size)
        // What the ledger names for it is an object with a full entry and a hash: one a later check of the copy can vouch for.
        val held = ledger.records(rig.targetId).getValue(late[0].key).destPath.removePrefix("o/")
        val entry = rig.indexEntries().last { it.id == held }
        assertEquals(false, entry.rebuilt)
        assertEquals(sha(phone.content(late[0].mediaId)), entry.sha256)
    }

    @Test
    fun aFileWhoseEntryWasRebuiltIsNotUploadedAgainWhenItsTimeChangesAndTheListLearnsItsHash() {
        // Two runs, two segments: the big file (three chunks and a bit) and a small one are in the second.
        val early = (1L..3L).map { phone.add(it, size = 900 + it.toInt()) }
        engine(skipping()).run(early)
        val late = listOf(phone.add(4, size = 3 * 1024 * 1024 + 5), phone.add(5, size = 777))
        engine(skipping()).run(early + late)
        assertEquals(2, rig.segments().size)
        loseTheNewestSegmentAndRebuild(early + late)
        val rebuilt = rig.indexEntries().filter { it.rebuilt }
        assertEquals(late.map(rig::idOf).toSet(), rebuilt.map { it.id }.toSet())
        assertTrue("an entry made from a block has no hash", rebuilt.all { it.sha256 == null })

        // Every file's time changes. Before: the two with rebuilt entries were uploaded again. Now none is.
        val before = uploads()
        rig.server.requests.clear()
        val next = (early + late).map(::touched)
        val result = engine(skipping()).run(next)
        assertEquals(0, result.copied)
        assertEquals(5, result.duplicates)
        assertEquals("no byte of a file is sent again", 0, uploads())
        assertTrue(before > 0)
        assertEquals("the big one is read back in windows of two chunks", 2, chunkReads(rig.idOf(late[0])).size)
        assertEquals(1, chunkReads(rig.idOf(late[1])).size)
        assertEquals("a file the list has a hash for is never read back", 0, early.sumOf { chunkReads(rig.idOf(it)).size })
        // The ledger names the old objects, and the list now says what they hold.
        for (s in late) {
            assertEquals("o/" + rig.idOf(s), ledger.records(rig.targetId).getValue(s.key).destPath)
            assertEquals(sha(phone.content(s.mediaId)), rig.indexEntries().single { it.id == rig.idOf(s) }.sha256)
        }

        // The next change of time: the list has the hash, on an entry still marked rebuilt, and the map of what the bucket holds leaves
        // every rebuilt entry out (a file is never skipped against one on the list's word). So with read-back on the two are sent now.
        // Turning read-back on for the app means letting that map name them again (spec/LIBRARY_CHECK.md section 4).
        rig.server.requests.clear()
        val third = engine(skipping()).run(next.map(::touched))
        assertEquals(3, third.duplicates)
        assertEquals(2, third.copied)
    }

    @Test
    fun anotherFileOfTheSameSizeIsUploadedAndTheObjectReadBackGetsItsOwnHash() {
        val old = phone.add(1, size = 5000)
        engine(skipping()).run(listOf(old))
        loseTheNewestSegmentAndRebuild(listOf(old))
        // Another photo of exactly that size: other bytes.
        val other = phone.add(2, name = "other.jpg", size = 5000)
        rig.server.requests.clear()
        val result = engine(skipping()).run(listOf(old, other))
        assertEquals("the bytes differ: it is uploaded", 1, result.copied)
        assertEquals(0, result.duplicates)
        assertEquals(1, chunkReads(rig.idOf(old)).size)
        assertEquals(sha(phone.content(1)), rig.indexEntries().single { it.id == rig.idOf(old) }.sha256)
        assertEquals(sha(phone.content(2)), rig.indexEntries().single { it.id == rig.idOf(other) }.sha256)
    }

    @Test
    fun anObjectThatDoesNotOpenIsNeverTakenForACopyAndGetsNoHash() {
        val old = phone.add(1, size = 5000)
        engine(skipping()).run(listOf(old))
        loseTheNewestSegmentAndRebuild(listOf(old))
        // One byte of its content changes in the bucket: same length, and its chunk no longer passes its check.
        val name = rig.prefix + "o/" + rig.idOf(old)
        val bytes = rig.server.objects.getValue(name).bytes.copyOf()
        bytes[CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL) + 100] = (bytes[CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL) + 100] + 1).toByte()
        rig.server.objects[name] = Stored(bytes, rig.server.objects.getValue(name).meta)
        val next = touched(old)
        val result = engine(skipping()).run(listOf(next))
        assertEquals("nothing proves the object holds these bytes: the file is uploaded", 1, result.copied)
        assertEquals(0, result.duplicates)
        assertNull(rig.indexEntries().single { it.id == rig.idOf(old) }.sha256)
    }

    @Test
    fun aFileOverTheReadBackLimitOrOfAnotherSizeIsUploadedAsBefore() {
        val old = phone.add(1, size = 5000)
        engine(skipping()).run(listOf(old))
        loseTheNewestSegmentAndRebuild(listOf(old))
        rig.server.requests.clear()
        val other = phone.add(2, name = "other.jpg", size = 5001)
        assertEquals(1, engine(skipping()).run(listOf(old, other)).copied)
        assertEquals("another size: nothing is read back", 0, chunkReads(rig.idOf(old)).size)
        assertTrue(BucketBackupTarget.READ_BACK_MAX >= 64L * 1024 * 1024)
    }
}

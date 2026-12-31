package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.cloud.library.CloudReader
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.net.FakeS3Server
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The marker of a bucket that holds a deletion (spec/CLOUD_DELETE.md section 4): `"gcb":2` is read as ours, only above 2 is a newer format, a marker is never lowered
 * by a repair, and **nothing here raises one**: a valid marker of version 1 stays as it is, and a new repository is made with 1.
 */
class MarkerFormat2Test {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val phone = MemoryPhone()
    private var clock = 1_800_000_000_000L
    private val later = 1_900_000_000_000L
    private var n = 0L

    @After
    fun stop() = rig.close()

    private fun run() = BackupEngine(rig.target(), MemoryLedger(), phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(phone.add(++n, size = 200)))

    private fun marker(text: String?) {
        if (text == null) rig.server.objects.remove("repo.json") else rig.server.objects["repo.json"] = FakeS3Server.Stored(text.toByteArray(), emptyMap())
    }

    private fun markerPuts() = rig.server.requests.count { it.method == "PUT" && it.key == "repo.json" }

    private fun version() = CloudRepo.parseRepo(rig.objectBytes("repo.json"))!!.also { assertTrue("it is this code's marker", it.isFor(rig.code)) }.version

    private fun two() = """{"gcb":2,"check":"${CloudRepo.check(rig.code)}","r":1800000000000}"""

    @Test
    fun aBucketWhoseMarkerSaysTwoIsOursAndItsMarkerIsNeverWritten() {
        marker(two())
        val before = rig.objectBytes("repo.json")
        val r = run()
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.copied)
        assertEquals(CloudSetup.Probe.Existing(CloudRepo.check(rig.code)), CloudSetup.probe(rig.s3()))
        assertEquals(CloudSetup.Created.Done, CloudSetup.writeMarker(rig.s3(), rig.code, rig.master))
        assertEquals(CloudSetup.Created.Done, CloudSetup.create(rig.s3(), rig.code, rig.master))
        rig.reader().use { assertEquals(CloudReader.RepoCheck.Ok(keyObjectMissing = false), it.check()) }
        assertEquals("no run, probe or setup wrote the marker", 0, markerPuts())
        assertArrayEquals(before, rig.objectBytes("repo.json"))
    }

    @Test
    fun onlyAVersionAboveTwoIsANewerFormat() {
        assertFalse(CloudRepo.isNewer("""{"gcb":2}""".toByteArray()))
        assertFalse(CloudRepo.isNewer("﻿{\"gcb\":\"2\"}".toByteArray()))
        assertTrue(CloudRepo.isNewer("""{"gcb":3}""".toByteArray()))
        assertTrue(CloudRepo.Repo(2, CloudRepo.check(rig.code)).isFor(rig.code))
        assertFalse(CloudRepo.Repo(3, CloudRepo.check(rig.code)).isFor(rig.code))
        assertFalse(CloudRepo.Repo(0, CloudRepo.check(rig.code)).isFor(rig.code))
        marker("""{"gcb":3,"check":"${CloudRepo.check(rig.code)}"}""")
        assertEquals(BackupEnd.Cloud(CloudWhy.NEWER_FORMAT), run().end)
        assertEquals(0, markerPuts())
    }

    @Test
    fun aDamagedMarkerThatSaidTwoIsRepairedToTwoAndNeverToOne() {
        for (text in listOf("""{"gcb":"2"}""", "﻿{\"gcb\":2}", """{"gcb":2,"gcb":2}""", """{"gcb":2}""", """{"gcb":2,"check":"another"}""", """{"gcb":2.5}""")) {
            marker(text)
            assertEquals(text, BackupEnd.Complete, run().end)
            assertEquals(text, 2, version())
        }
    }

    @Test
    fun aMissingMarkerOverADeletionIsWrittenAsTwoAfterTheIndexWasReadAndBeforeAnyOtherWrite() {
        val segment = rig.putSegment(rig.tombstone("ab".repeat(32), later, later + 1))
        marker(null)
        val from = rig.server.requests.size
        assertEquals(BackupEnd.Complete, run().end)
        assertEquals(2, version())
        val mine = rig.server.requests.drop(from)
        val put = mine.indexOfFirst { it.method == "PUT" }
        assertEquals("the marker is the run's first write", "repo.json", mine[put].key)
        assertTrue("and the segment was read before it", mine.take(put).any { it.method == "GET" && it.key == segment })
        // A line of a later format raises it as well; an index of plain entries does not.
        marker(null)
        rig.server.objects.remove(segment)
        assertEquals(BackupEnd.Complete, run().end)
        assertEquals("this phone saw 2 here: it never writes less", 2, version())
        rig.stateFile.delete()
        marker(null)
        assertEquals(BackupEnd.Complete, run().end)
        assertEquals(1, version())
        rig.putSegment("""{"v":3,"k":"later"}""")
        marker("garbage")
        assertEquals(BackupEnd.Complete, run().end)
        assertEquals(2, version())
    }

    @Test
    fun aGoodMarkerOfVersionOneOverADeletionIsRaisedByARunAfterTheIndexWasRead() {
        val segment = rig.putSegment(rig.tombstone("ab".repeat(32), later, later + 1))
        val from = rig.server.requests.size
        assertEquals(BackupEnd.Complete, run().end)
        assertEquals(1, markerPuts())
        assertEquals(2, version())
        val mine = rig.server.requests.drop(from)
        val put = mine.indexOfFirst { it.method == "PUT" && it.key == "repo.json" }
        assertTrue("the segment was read before it", mine.take(put).any { it.method == "GET" && it.key == segment })
        assertTrue("with the time of the raise", String(rig.objectBytes("repo.json")).contains("\"r\":"))
        // Raised once: the next run finds 2 and leaves it.
        assertEquals(BackupEnd.Complete, run().end)
        assertEquals(1, markerPuts())
    }

    @Test
    fun aGoodMarkerOfVersionOneOverPlainEntriesIsLeftAsItIs() {
        val before = rig.objectBytes("repo.json")
        assertEquals(BackupEnd.Complete, run().end)
        assertEquals(BackupEnd.Complete, run().end)
        assertEquals(0, markerPuts())
        assertArrayEquals(before, rig.objectBytes("repo.json"))
    }

    @Test
    fun aSetupWritesAMissingMarkerNoLowerThanTheBucketSaidAndANewRepositoryIsMadeWithOne() {
        marker(null)
        assertEquals(CloudSetup.Created.Done, CloudSetup.writeMarker(rig.s3(), rig.code, rig.master))
        assertEquals(1, version())
        rig.putSegment(rig.tombstone("ab".repeat(32), later, later + 1))
        marker(null)
        assertEquals(CloudSetup.Created.Done, CloudSetup.writeMarker(rig.s3(), rig.code, rig.master))
        assertEquals(2, version())
        marker("""{"gcb":"2"}""")
        rig.server.objects.keys.filter { it.startsWith("x/") }.forEach { rig.server.objects.remove(it) }
        assertEquals(CloudSetup.Created.Done, CloudSetup.writeMarker(rig.s3(), rig.code, rig.master))
        assertEquals(2, version())
        // A new repository, and the text itself.
        rig.server.objects.clear()
        assertEquals(CloudSetup.Created.Done, CloudSetup.create(rig.s3(), rig.code, rig.master))
        assertEquals(1, version())
        assertThrows(IllegalArgumentException::class.java) { CloudRepo.repoJson(rig.code, 3) }
        assertThrows(IllegalArgumentException::class.java) { CloudRepo.repoJson(rig.code, 0) }
    }

    /** Another device writes [text] as the marker while this one reads the index (as its segment is fetched). */
    private fun writtenMeanwhile(text: String) {
        rig.putSegment(rig.tombstone("ab".repeat(32), later, later + 1))
        marker(null)
        var done = false
        rig.server.onRequest = {
            if (!done && it.method == "GET" && it.key.startsWith("x/")) {
                done = true
                marker(text)
            }
        }
    }

    @Test
    fun aMarkerAnotherDeviceWroteWhileTheIndexWasReadIsNotWrittenOverByARun() {
        writtenMeanwhile("""{"gcb":3,"check":"theirs"}""")
        assertEquals("this run goes on: its key object opened", BackupEnd.Complete, run().end)
        assertEquals(0, markerPuts())
        assertEquals("""{"gcb":3,"check":"theirs"}""", String(rig.objectBytes("repo.json")))
    }

    @Test
    fun aMarkerAnotherDeviceWroteWhileTheIndexWasReadIsNotWrittenOverByASetup() {
        writtenMeanwhile(two())
        assertEquals("it is this repository's by now", CloudSetup.Created.Done, CloudSetup.writeMarker(rig.s3(), rig.code, rig.master))
        writtenMeanwhile("""{"gcb":3}""")
        assertEquals(CloudWhy.NEWER_FORMAT, (CloudSetup.writeMarker(rig.s3(), rig.code, rig.master) as CloudSetup.Created.Failed).why)
        writtenMeanwhile("""{"gcb":2,"check":"another"}""")
        assertTrue(CloudSetup.writeMarker(rig.s3(), rig.code, rig.master) is CloudSetup.Created.Failed)
        assertEquals("""{"gcb":2,"check":"another"}""", String(rig.objectBytes("repo.json")))
        assertEquals(0, markerPuts())
    }
}

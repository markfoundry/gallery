package com.markfoundry.gallery.backup.cloud

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CloudIndexTest {
    @get:Rule val tmp = TemporaryFolder()
    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }

    @After
    fun stop() = rig.close()

    private fun entry(n: Int, at: Long = n.toLong()) = CloudEntry(CloudKeys.hex(rig.keys.id("k$n", 1, 1)), "IMG_$n.jpg", "DCIM/", "image/jpeg", 100, 1, 1, 10, 10, false, "ab".repeat(32), true, at)

    @Test
    fun entriesAreSealedInTheJournalAndComeBackAfterARestart() {
        val index = rig.index()
        for (n in 1..3) index.add(entry(n))
        assertFalse(String(rig.journal.readBytes(), Charsets.ISO_8859_1).contains("IMG_"))
        val again = rig.index()
        assertEquals(3, again.pendingCount())
        again.flush()
        assertEquals(0L, rig.journal.length().coerceAtLeast(0))
        assertEquals(3, rig.indexEntries().size)
    }

    @Test
    fun aRecordCutShortByAKillIsIgnoredAndTheRestAreKept() {
        val index = rig.index()
        for (n in 1..3) index.add(entry(n))
        val all = rig.journal.readBytes()
        rig.journal.writeBytes(all.copyOf(all.size - 10))
        assertEquals(2, rig.index().pendingCount())
    }

    @Test
    fun aChangedJournalByteEndsTheReadingThereAndFlushStillWorks() {
        val index = rig.index()
        for (n in 1..3) index.add(entry(n))
        val bytes = rig.journal.readBytes()
        val second = 4 + java.nio.ByteBuffer.wrap(bytes, 0, 4).int
        bytes[second + 20] = (bytes[second + 20].toInt() xor 1).toByte()
        rig.journal.writeBytes(bytes)
        val again = rig.index()
        assertEquals(1, again.pendingCount())
        again.flush()
        assertEquals(1, rig.indexEntries().size)
    }

    @Test
    fun aSegmentHoldsAtMost256EntriesAndAFailedUploadKeepsTheRestInTheJournal() {
        val index = rig.index()
        for (n in 1..300) index.add(entry(n))
        index.flush()
        assertEquals(2, rig.segments().size)
        assertEquals(300, rig.indexEntries().size)
        for (n in 301..310) index.add(entry(n))
        rig.server.inject(times = 100, fault = com.markfoundry.gallery.net.FakeS3Server.Fault.Status(403, "AccessDenied")) { it.method == "PUT" }
        try {
            index.flush()
        } catch (_: java.io.IOException) {
        }
        assertEquals(10, rig.index().pendingCount())
    }

    @Test
    fun theSameFileWrittenTwiceIsOneEntryAndTheLatestWins() {
        val index = rig.index()
        index.add(entry(1, at = 5))
        index.flush()
        index.add(entry(1, at = 9).copy(name = "later.jpg"))
        index.flush()
        val read = rig.indexEntries()
        assertEquals(1, read.size)
        assertEquals("later.jpg", read.single().name)
    }

    @Test
    fun ensureIndexedAddsAnEntryOnlyWhenTheBucketsIndexLacksIt() {
        val index = rig.index()
        index.add(entry(1))
        index.flush()
        val puts = rig.server.requests("PUT").size
        val fresh = rig.index()
        fresh.ensureIndexed(entry(1))
        fresh.flush()
        assertEquals("it was there: nothing new", puts, rig.server.requests("PUT").size)
        fresh.ensureIndexed(entry(2))
        fresh.ensureIndexed(entry(2))
        fresh.flush()
        assertEquals(2, rig.indexEntries().size)
    }

    @Test
    fun aSegmentThatDoesNotOpenIsSkippedByAReader() {
        rig.index().also { it.add(entry(1)); it.flush() }
        rig.server.objects["x/" + "0".repeat(32)] = com.markfoundry.gallery.net.FakeS3Server.Stored(ByteArray(100), emptyMap())
        assertEquals(1, rig.indexEntries().size)
    }

    @Test
    fun aGapIsASequenceNumberNoSegmentCarriesUnlessAnotherSegmentSaysItStandsInForIt() {
        fun put(seq: Int, replaces: List<Int> = emptyList()) {
            val sealed = CloudSeal.seal(rig.master, CloudFormat.KIND_INDEX, CloudFormat.NO_ID, CloudEntry.segment(seq, listOf(entry(seq)), replaces))
            rig.server.objects["x/" + "%032x".format(seq)] = com.markfoundry.gallery.net.FakeS3Server.Stored(sealed, emptyMap())
        }
        put(1)
        put(3)
        val gap = rig.index().read()
        assertEquals(listOf(2), gap.gaps)
        assertEquals(3, gap.maxSeq)
        put(4, replaces = listOf(2))
        val covered = rig.index().read()
        assertEquals("a later segment says it stands in for number 2", emptyList<Int>(), covered.gaps)
        assertEquals(4, covered.maxSeq)
        assertEquals(0, covered.unreadable)
        assertEquals(3, covered.entries.size)
    }

    @Test
    fun theStateKeepsOurUploadIdsTheLastCheckAndTheSegmentNumberAcrossARestart() {
        val f = File(tmp.root, "s.json")
        val state = CloudState(f)
        state.add("o/a", "id1")
        state.add("o/b", "id2")
        state.setReconciled(1234, 7, listOf("a".repeat(64)), 2)
        assertEquals(listOf("o/a" to "id1", "o/b" to "id2"), CloudState(f).all())
        assertEquals(1234L, CloudState(f).reconciledAtMs())
        assertEquals(7, CloudState(f).nextSeq())
        assertEquals(setOf("a".repeat(64)), CloudState(f).lostIds())
        assertEquals(2, CloudState(f).damagedSegments())
        state.setLoss(emptyList(), 0)
        assertEquals(emptySet<String>(), CloudState(f).lostIds())
        state.remove("o/a", "id1")
        assertEquals(listOf("o/b" to "id2"), CloudState(f).all())
        // The number only goes up, and a state that was never saved does not know the bucket's numbers.
        state.setNextSeq(3)
        assertEquals(7, CloudState(f).nextSeq())
        assertTrue(CloudState(f).seqKnown())
        assertFalse(CloudState(File(tmp.root, "none.json")).seqKnown())
        assertTrue(CloudState(null).all().isEmpty())
        assertEquals(0L, CloudState(null).reconciledAtMs())
    }

    @Test
    fun aDamagedStateFileIsAFreshOneAndNeverACrash() {
        val f = File(tmp.root, "bad.json").also { it.writeText("{not json") }
        val state = CloudState(f)
        assertTrue(state.all().isEmpty())
        assertEquals(0L, state.reconciledAtMs())
        assertFalse(state.seqKnown())
    }
}

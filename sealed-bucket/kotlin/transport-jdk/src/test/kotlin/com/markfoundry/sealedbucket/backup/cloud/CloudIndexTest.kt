package com.markfoundry.sealedbucket.backup.cloud

import java.io.File
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeFalse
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
    fun aJournalThatCannotBeReadIsNeverTakenForAnEmptyOneAndItsEntriesAreStoredOnceItCanBe() {
        rig.index().apply { for (n in 1..3) add(entry(n)) }
        assertTrue(rig.journal.setReadable(false))
        // Where the file can be read whatever its mode says (a build that runs as root) there is nothing to see here.
        assumeFalse(rig.journal.canRead())
        val index = rig.index()
        try {
            for (ask in 1..2) {
                try {
                    val n = index.pendingCount()
                    fail("ask $ask: an unread journal answered $n entries waiting")
                } catch (_: IOException) {
                }
            }
            try {
                index.flush()
                fail("a flush went on over a journal that was not read")
            } catch (_: IOException) {
            }
        } finally {
            assertTrue(rig.journal.setReadable(true))
        }
        assertEquals("the same index, once the file can be read", 3, index.pendingCount())
        index.flush()
        assertEquals(setOf(entry(1).id, entry(2).id, entry(3).id), rig.indexEntries().map { it.id }.toSet())
        assertEquals(0, rig.index().pendingCount())
    }

    @Test
    fun aJournalWhoseReadingDidNotGetToItsEndIsReadAgainAtEveryQuestion() {
        rig.index().apply { for (n in 1..3) add(entry(n)) }
        // The file is read, and the key to open its records cannot be made (keys that were wiped): the reading ends before any record.
        val keys = CloudKeys(rig.keys.master())
        val index = CloudIndex(rig.s3(), keys, rig.journal, CloudState(null))
        keys.wipe()
        for (ask in 1..3) {
            try {
                val n = index.pendingCount()
                fail("ask $ask: a journal that was not gone through answered $n entries waiting")
            } catch (_: IllegalStateException) {
            }
        }
        assertEquals("and nothing of it was lost", 3, rig.index().pendingCount())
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
    fun recordsWrittenAfterACutOneAreReadAndOnlyTheCutOneIsLost() {
        val index = rig.index()
        for (n in 1..3) index.add(entry(n))
        val all = rig.journal.readBytes()
        // A kill in the middle of the third write; the next run appends its own records after the cut one, whose length would swallow them.
        rig.journal.writeBytes(all.copyOf(all.size - 10))
        val next = rig.index()
        next.add(entry(4))
        next.add(entry(5))
        val again = rig.index()
        assertEquals("1, 2, 4 and 5", 4, again.pendingCount())
        again.flush()
        assertEquals(setOf(entry(1).id, entry(2).id, entry(4).id, entry(5).id), rig.indexEntries().map { it.id }.toSet())
    }

    @Test
    fun bytesThatAreNoRecordAreSkippedWhateverLengthTheyClaim() {
        val index = rig.index()
        for (n in 1..3) index.add(entry(n))
        val bytes = rig.journal.readBytes()
        val first = 4 + java.nio.ByteBuffer.wrap(bytes, 0, 4).int
        // Between the first record and the others: a length that is far too large, and then some bytes.
        val junk = byteArrayOf(0x7F, -1, -1, -1) + ByteArray(37) { 9 }
        rig.journal.writeBytes(bytes.copyOf(first) + junk + bytes.copyOfRange(first, bytes.size))
        assertEquals("all three", 3, rig.index().pendingCount())
    }

    @Test
    fun aChangedJournalByteLeavesThatRecordOutAndTheOnesAfterItAreStillRead() {
        val index = rig.index()
        for (n in 1..3) index.add(entry(n))
        val bytes = rig.journal.readBytes()
        val second = 4 + java.nio.ByteBuffer.wrap(bytes, 0, 4).int
        bytes[second + 20] = (bytes[second + 20].toInt() xor 1).toByte()
        rig.journal.writeBytes(bytes)
        val again = rig.index()
        assertEquals("the first and the third", 2, again.pendingCount())
        again.flush()
        assertEquals(setOf(entry(1).id, entry(3).id), rig.indexEntries().map { it.id }.toSet())
    }

    @Test
    fun recordsWrittenForAnotherPlaceOrKeyAreNotReadAndTheOnesAroundThemAre() {
        val here = rig.keys.stamp("cloud:127.0.0.1/photos/phone/")
        val elsewhere = rig.keys.stamp("cloud:127.0.0.1/photos/other/")
        val otherKey = CloudKeys(CloudRepo.newMaster()).stamp("cloud:127.0.0.1/photos/phone/")
        assertEquals(32, here.length)
        assertTrue("a place and a key each change the stamp", setOf(here, elsewhere, otherKey).size == 3)
        // One journal file, three writers: a destination that was changed under a run that was still going.
        CloudIndex(rig.s3(), rig.keys, rig.journal, CloudState(null), stamp = here).add(entry(1))
        CloudIndex(rig.s3(), rig.keys, rig.journal, CloudState(null), stamp = elsewhere).add(entry(2))
        CloudIndex(rig.s3(), rig.keys, rig.journal, CloudState(null), stamp = here).add(entry(3))
        assertEquals(setOf(entry(1).id, entry(3).id), CloudIndex(rig.s3(), rig.keys, rig.journal, CloudState(null), stamp = here).also { it.flush() }.readAll().map { it.id }.toSet())
        assertEquals("the other place's record stays unread", 0, CloudIndex(rig.s3(), rig.keys, rig.journal, CloudState(null), stamp = otherKey).pendingCount())
    }

    @Test
    fun aStateFileWrittenForAnotherPlaceOrKeyIsAFreshOneAndOnlyItsOwnIsKept() {
        val f = File(tmp.root, "stamped.json")
        val mine = CloudState(f, "stamp-a")
        mine.add("o/a", "id1")
        mine.setReconciled(1234, 7, listOf("a".repeat(64)), 2)
        assertEquals(1234L, CloudState(f, "stamp-a").reconciledAtMs())
        assertEquals(listOf("o/a" to "id1"), CloudState(f, "stamp-a").all())
        val other = CloudState(f, "stamp-b")
        assertTrue(other.all().isEmpty())
        assertEquals(0L, other.reconciledAtMs())
        assertFalse(other.seqKnown())
        assertTrue(other.lostIds().isEmpty())
        // A file with no stamp at all (written before the stamp, or by a stale writer) is not this one's either.
        val old = File(tmp.root, "old.json").also { CloudState(it).add("o/b", "id9") }
        assertTrue(CloudState(old, "stamp-a").all().isEmpty())
    }

    @Test
    fun aSegmentHoldsAtMost256EntriesAndAFailedUploadKeepsTheRestInTheJournal() {
        val index = rig.index()
        for (n in 1..300) index.add(entry(n))
        index.flush()
        assertEquals(2, rig.segments().size)
        assertEquals(300, rig.indexEntries().size)
        for (n in 301..310) index.add(entry(n))
        rig.server.inject(times = 100, fault = com.markfoundry.sealedbucket.net.FakeS3Server.Fault.Status(403, "AccessDenied")) { it.method == "PUT" }
        try {
            index.flush()
        } catch (_: java.io.IOException) {
        }
        assertEquals(10, rig.index().pendingCount())
    }

    /** A journal file that fails the test if anything deletes it: the entries in it are the only record of objects already in the bucket. */
    private class NeverDeleted(path: String) : java.io.File(path) {
        override fun delete(): Boolean = throw AssertionError("the journal was deleted before its replacement was in place")
    }

    @Test
    fun theJournalIsReplacedWholeNeverDeletedFirstAndALeftoverTempFileIsNotRead() {
        val journal = NeverDeleted(rig.journal.path)
        val index = CloudIndex(rig.s3(), rig.keys, journal, CloudState(null))
        for (n in 1..300) index.add(entry(n))
        // A kill in the middle of an earlier rewrite left a half-written temp file beside the journal.
        java.io.File(journal.path + ".tmp").writeBytes(ByteArray(40) { 7 })
        index.flush()
        assertEquals(2, rig.segments().size)
        assertEquals("everything was stored and nothing is kept twice", 0, CloudIndex(rig.s3(), rig.keys, rig.journal, CloudState(null)).pendingCount())
        // The second segment of the next flush cannot be stored: the journal was replaced after the first, and holds exactly what is left.
        for (n in 301..600) index.add(entry(n))
        var puts = 0
        rig.server.inject(times = 100, fault = com.markfoundry.sealedbucket.net.FakeS3Server.Fault.Status(403, "AccessDenied")) { it.method == "PUT" && ++puts >= 2 }
        try {
            index.flush()
            fail("the second segment was stored")
        } catch (_: java.io.IOException) {
        }
        val left = CloudIndex(rig.s3(), rig.keys, rig.journal, CloudState(null))
        assertEquals("the 44 that were not stored are all in the journal, and only they", 44, left.pendingCount())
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

    private fun rebuilt(n: Int) = entry(n).copy(name = "IMG_", folder = "", sha256 = null, rebuilt = true)

    @Test
    fun aFileFoundAgainGetsItsFullEntryEvenWhenItsObjectWasAdoptedAsARebuiltOneThisRun() {
        val index = rig.index()
        // The set of ids the run has already settled is built first (by an entry that has nothing to do with this one), then the object is adopted.
        index.ensureIndexed(entry(9))
        index.add(rebuilt(1))
        index.ensureIndexed(entry(1))
        index.flush()
        val found = rig.indexEntries().single { it.id == entry(1).id }
        assertFalse("the full entry stands over the cut one", found.rebuilt)
        assertEquals("IMG_1.jpg", found.name)
        assertEquals("ab".repeat(32), found.sha256)
    }

    @Test
    fun aRebuiltEntryOfTheJournalOrOfTheSeedDoesNotCountAsIndexed() {
        val index = rig.index()
        index.add(rebuilt(1))
        index.flush()
        // A later run: the rebuilt entry is in the bucket's index, a reader's seed names the full ones only, and the file is found again.
        val later = rig.index()
        later.add(rebuilt(2))
        later.seed(emptyList())
        later.ensureIndexed(entry(2))
        later.ensureIndexed(entry(1))
        later.flush()
        // The first call of a run is the one that settles what is indexed (nothing was seeded): the rebuilt entry in the journal is not "indexed" either.
        val third = rig.index()
        third.add(rebuilt(3))
        third.ensureIndexed(entry(3))
        third.flush()
        val read = rig.indexEntries().associateBy { it.id }
        assertFalse(read.getValue(entry(1).id).rebuilt)
        assertFalse(read.getValue(entry(2).id).rebuilt)
        assertFalse(read.getValue(entry(3).id).rebuilt)
    }

    @Test
    fun aSegmentThatDoesNotOpenIsSkippedByAReader() {
        rig.index().also { it.add(entry(1)); it.flush() }
        rig.server.objects["x/" + "0".repeat(32)] = com.markfoundry.sealedbucket.net.FakeS3Server.Stored(ByteArray(100), emptyMap())
        assertEquals(1, rig.indexEntries().size)
    }

    @Test
    fun segmentsSwappedOrMovedToAnotherNameDoNotOpenAndAreCounted() {
        val index = rig.index()
        index.add(entry(1))
        index.flush()
        index.add(entry(2))
        index.flush()
        val (first, second) = rig.segments()
        assertEquals(2, rig.indexEntries().size)
        // Swapped: each name now holds the other's bytes.
        val a = rig.server.objects.getValue(first)
        val b = rig.server.objects.getValue(second)
        rig.server.objects[first] = b
        rig.server.objects[second] = a
        val swapped = rig.index().read()
        assertEquals("neither opens under the name it is at", 2, swapped.unreadable)
        assertTrue(swapped.entries.isEmpty())
        // Put back, then copy one to a name of its own: the copy does not open, the original still does.
        rig.server.objects[first] = a
        rig.server.objects[second] = b
        rig.server.objects["x/" + "ab".repeat(16)] = a
        val copied = rig.index().read()
        assertEquals(1, copied.unreadable)
        assertEquals(2, copied.entries.size)
        // An object under x/ that has no segment's name (not 16 bytes in hex) is a warning of its own: counted apart, not read, and not damage.
        rig.server.objects["x/readme.txt"] = a
        val stray = rig.index().read()
        assertEquals(1, stray.unreadable)
        assertEquals(1, stray.strays)
    }

    @Test
    fun aLineThatIsNotAnEntryIsDamageCountedByItsLinesAndOneOfANewerFormatIsNot() {
        fun put(seq: Int, vararg extra: String) {
            val name = "%032x".format(seq)
            val plain = CloudEntry.segment(seq, listOf(entry(seq))) + extra.joinToString("") { "\n$it" }.toByteArray()
            rig.server.objects["x/$name"] = com.markfoundry.sealedbucket.net.FakeS3Server.Stored(CloudSeal.seal(rig.master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(name)!!, plain), emptyMap())
        }
        // A line of a later format, and a format 2 line of a kind this reader does not know: skipped on purpose, counted apart from damage.
        put(1, """{"v":3,"id":"future","n":"x","s":1}""", """{"v":2,"k":"later","id":"future"}""")
        val newerOnly = rig.index().read()
        assertEquals("a line of a newer format is skipped on purpose", 0, newerOnly.unreadable)
        assertEquals(0, newerOnly.badLines)
        assertEquals("and counted: this reader cannot say what it does", 2, newerOnly.newer)
        assertEquals(1, newerOnly.entries.size)
        put(2, "this is not json", """{"id":"no-name-and-size"}""")
        val damaged = rig.index().read()
        assertEquals("a segment that opens is not an unreadable one", 0, damaged.unreadable)
        assertEquals("each damaged line is counted: a segment with two lost entries has lost two", 2, damaged.badLines)
        assertEquals("the lines that are entries are kept", 2, damaged.entries.size)
    }

    @Test
    fun aGapIsASequenceNumberNoSegmentCarriesUnlessAnotherSegmentSaysItStandsInForIt() {
        fun put(seq: Int, replaces: List<Int> = emptyList()) {
            val name = "%032x".format(seq)
            val sealed = CloudSeal.seal(rig.master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(name)!!, CloudEntry.segment(seq, listOf(entry(seq)), replaces))
            rig.server.objects["x/$name"] = com.markfoundry.sealedbucket.net.FakeS3Server.Stored(sealed, emptyMap())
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

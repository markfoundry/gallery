package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.KeyedTarget
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.cloud.BucketBackupTarget
import com.markfoundry.sealedbucket.backup.cloud.CloudDestination
import com.markfoundry.sealedbucket.backup.cloud.CloudIndex
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudState
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import com.markfoundry.sealedbucket.backup.cloud.ThumbnailMaker
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.domain.BackupSource
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import com.markfoundry.sealedbucket.net.FakeS3Server.Seen
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What is in the bucket is in the list (spec/LIBRARY_CHECK.md): the real engine, target, client and library index against the
 * signature-checking fake. A file whose object is stored and whose entry is in no segment (a run killed before it stored one, a segment that is
 * gone) must be shown and restorable from the object's own record, and a look that could not be finished must never be called complete.
 */
class LibraryObjectsCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val phone = MemoryPhone()
    private val ledger = MemoryLedger()
    private var clock = 1_800_000_000_000L
    @Volatile private var link = Link.UNMETERED
    private val readers = ArrayList<CloudReader>()
    private val caches = ArrayList<SegmentCache>()

    @After
    fun stop() {
        readers.forEach { it.close() }
        rig.close()
    }

    private fun engine(target: KeyedTarget, ledger: MemoryLedger = this.ledger, phone: MemoryPhone = this.phone) =
        BackupEngine(target, ledger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }

    /** A library on a phone that kept nothing ([root] new), or on the same one again ([root] given). */
    private fun library(root: File = File(tmp.newFolder(), SegmentCache.ROOT), headsAtMost: Int = LibraryIndex.MAX_HEADS): LibraryIndex {
        val reader = rig.reader(link = { link }).also { readers += it }
        // The phone's clock is the rig's, as the backup run's is.
        return LibraryIndex(reader, SegmentCache(root, reader.stamp) { 10L shl 30 }.also { caches += it }, now = { rig.nowMs }, headsAtMost = headsAtMost)
    }

    private fun visited(i: LibraryIndex) = runBlocking { i.visit(allowMetered = false) } as LibraryIndex.Visit.Done

    private fun checked(i: LibraryIndex) = runBlocking { i.checkObjects(allowMetered = false) }!!

    private fun ids(rows: LibraryRows) = (0 until rows.size).map { rows.id(it) }.toSet()

    private fun isObjectList(r: Seen) = r.method == "GET" && r.key.isEmpty() && r.param("list-type") == "2" && r.param("prefix") == "o%2F"

    private fun headReads() = rig.server.requests("GET", "o/")

    private fun writes() = LibraryBucket.writes(rig)

    /** A run that uploads [sources] and cannot store a segment (the network goes as it ends, or it is killed): the objects are there, no entry is. */
    private fun runWithoutASegment(sources: List<BackupSource>, target: KeyedTarget = rig.target()) {
        rig.server.inject(times = 1000, fault = Fault.Status(503, "SlowDown")) { it.method == "PUT" && it.key.startsWith("x/") }
        engine(target).run(sources)
        assertEquals("no segment was stored", emptyList<String>(), rig.segments())
        assertEquals(sources.size, rig.objectKeys().size)
    }

    // ------------------------------------------------------------------------------------------------------------- G1: uploaded, not listed

    @Test
    fun filesUploadedByARunThatStoredNoSegmentAreShownFromTheirOwnRecordsOnANewPhone() {
        val sources = (1L..3L).map { phone.add(it, size = 1000 + it.toInt()) }
        runWithoutASegment(sources)
        rig.server.requests.clear()
        // The new phone: nothing saved, only the bucket and the key.
        val lib = library()
        val v = visited(lib)
        assertEquals("the list itself names nothing", 0, v.rows.size)
        assertFalse("a list nobody set beside the objects is never complete", v.health.complete)
        assertEquals(ObjectsCheck.NOT_CHECKED, v.health.objects)

        val c = checked(lib)
        assertEquals(sources.map(rig::idOf).toSet(), ids(c.rows))
        assertEquals(LibraryHealth(objects = ObjectsCheck.CHECKED, unlisted = 3), c.health)
        assertTrue(c.health.complete)
        assertEquals("one listing of o/ for under 1,000 objects", 1, rig.server.requests.count(::isObjectList))
        assertEquals("one small ranged read an object", 3, headReads().size)
        assertTrue(headReads().all { it.headers["range"] == "bytes=0-${CloudChunks.HEAD - 1}" })
        assertEquals("the library never writes", emptyList<Seen>(), writes())
        // The name and the folder come from the object's own block; no hash, and marked rebuilt.
        val e = runBlocking { lib.entry(rig.idOf(sources[0])) }!!
        assertEquals(listOf(sources[0].name, sources[0].relativePath, sources[0].sizeBytes), listOf(e.name, e.folder, e.size))
        assertTrue(e.rebuilt)
        assertNull(e.sha256)
    }

    @Test
    fun aSecondLookReadsTheSavedRecordsAndAsksForNoneAgain() {
        runWithoutASegment((1L..4L).map { phone.add(it) })
        val root = File(tmp.newFolder(), SegmentCache.ROOT)
        val first = library(root)
        visited(first)
        assertEquals(4, checked(first).rows.size)
        rig.server.requests.clear()
        val again = library(root)
        visited(again)
        val c = checked(again)
        assertEquals(4, c.rows.size)
        assertEquals(4, c.health.unlisted)
        assertEquals("the records are on the phone, still sealed", 0, headReads().size)
        assertEquals(1, rig.server.requests.count(::isObjectList))
    }

    @Test
    fun aRestoreNamesAFileNoSegmentHoldsFromItsOwnRecordAndSaysMissingOnlyForWhatTheBucketDoesNotHold() {
        val sources = (1L..2L).map { phone.add(it) }
        runWithoutASegment(sources)
        rig.server.requests.clear()
        val list = LibraryRestoreList(library(), allowMetered = false)
        assertEquals(sources[1].name, list.entry(rig.idOf(sources[1]))!!.name)
        assertNull("every object was compared, and none has this id", list.entry(LibraryKit.id(99)))
        assertEquals(emptyList<Seen>(), writes())
    }

    @Test
    fun twoPhonesOnOneBucketSeeEachOthersFilesBeforeEitherStoredASegment() {
        // Phone A backs up three files and stores its segment.
        val a = (1L..3L).map { phone.add(it) }
        engine(rig.target()).run(a)
        assertEquals(1, rig.segments().size)
        // Phone B (its own journal, state, ledger and library) uploads two more and is killed before its segment.
        val dirB = tmp.newFolder()
        val phoneB = MemoryPhone()
        val b = (11L..12L).map { phoneB.add(it, path = "Pictures/B/") }
        val s3 = rig.s3()
        val stateB = CloudState(File(dirB, "cloud-state.json"))
        val targetB = BucketBackupTarget(
            s3, rig.keys, rig.code, CloudIndex(s3, rig.keys, File(dirB, "cloud-index.journal"), stateB), stateB, ThumbnailMaker { null }, { false },
            CloudDestination("127.0.0.1", rig.server.bucket, rig.prefix), { rig.nowMs },
        )
        rig.server.inject(times = 1000, fault = Fault.Status(503, "SlowDown")) { it.method == "PUT" && it.key.startsWith("x/") }
        engine(targetB, MemoryLedger(), phoneB).run(b)
        assertEquals("B's entries are only in B's journal", 1, rig.segments().size)
        // Phone A's library: its own three from the list, B's two from their records.
        val lib = library()
        assertEquals(a.map(rig::idOf).toSet(), ids(visited(lib).rows))
        val c = checked(lib)
        assertEquals((a + b).map(rig::idOf).toSet(), ids(c.rows))
        assertEquals(2, c.health.unlisted)
        assertTrue(c.health.complete)
        assertEquals("Pictures/B/", runBlocking { lib.entry(rig.idOf(b[0])) }!!.folder)
    }

    // ------------------------------------------------------------------------------------------------------------- bounds and failures

    @Test
    fun manyUnnamedObjectsAreReadABoundedNumberALookAndTheListIsCompleteOnlyOnceAllAreShown() {
        val n = 2_300
        for (k in 1..n) rig.putObject(LibraryKit.entry(k, size = 16L + k % 7, sha = null))
        val root = File(tmp.newFolder(), SegmentCache.ROOT)
        val lib = library(root, headsAtMost = 1_000)
        visited(lib)
        var progress = 0 to 0
        val first = runBlocking { lib.checkObjects(false) { d, t -> progress = d to t } }!!
        assertEquals("three pages of 1,000 names", 3, rig.server.requests.count(::isObjectList))
        assertEquals(1_000, first.rows.size)
        assertEquals(LibraryHealth(objects = ObjectsCheck.CHECKED, unlisted = 1_000, hidden = 1_300, moreToRead = true), first.health)
        assertFalse("1,300 files of the bucket are not shown yet", first.health.complete)
        assertEquals(1_000 to 1_000, progress)
        assertEquals(1_000, headReads().size)
        // The next looks go on from the saved records, a thousand more each.
        val second = checked(lib)
        assertEquals(2_000, second.rows.size)
        assertEquals(300, second.health.hidden)
        val third = checked(lib)
        assertEquals(n, third.rows.size)
        assertEquals(LibraryHealth(objects = ObjectsCheck.CHECKED, unlisted = n), third.health)
        assertTrue(third.health.complete)
        assertEquals("each record was asked for once", n, headReads().size)
        assertEquals(emptyList<Seen>(), writes())
    }

    @Test
    fun aListingThatFailsPartWayIsAPartialLookAndNeverACompleteList() {
        for (k in 1..1_200) rig.putObject(LibraryKit.entry(k, size = 16, sha = null))
        LibraryBucket.put(rig, LibraryKit.name(1), 1, listOf(LibraryKit.entry(5_000)))
        val lib = library()
        assertEquals(1, visited(lib).rows.size)
        // The second page of o/ does not come.
        var broken = true
        rig.server.inject(times = 100, fault = Fault.Status(503, "SlowDown")) { broken && isObjectList(it) && it.has("continuation-token") }
        val c = checked(lib)
        assertEquals(ObjectsCheck.PARTIAL, c.health.objects)
        assertFalse(c.health.complete)
        assertEquals("what the first page found unnamed is counted, and more may be", 1_000, c.health.hidden)
        assertEquals("the rows stay what the list named", 1, c.rows.size)
        // The bucket answers again: the same library completes its look.
        broken = false
        val again = checked(lib)
        assertEquals(1_201, again.rows.size)
        assertTrue(again.health.complete)
    }

    @Test
    fun aRecordThatCannotBeReadNowLeavesItsFileOutAndTheListIncomplete() {
        val sources = (1L..6L).map { phone.add(it) }
        runWithoutASegment(sources)
        val lost = rig.idOf(sources[2])
        rig.server.inject(times = 100, fault = Fault.Status(503, "SlowDown")) { it.method == "GET" && it.key == "o/$lost" }
        val lib = library()
        visited(lib)
        val c = checked(lib)
        assertEquals(ObjectsCheck.PARTIAL, c.health.objects)
        assertFalse(c.health.complete)
        assertTrue("at least the file whose record did not come is counted as not shown", c.health.hidden >= 1)
        assertFalse(lost in ids(c.rows))
        assertEquals(6, c.rows.size + c.health.hidden)
    }

    @Test
    fun offlineOrOnMobileDataNothingIsAskedAndTheListIsNotCalledComplete() {
        runWithoutASegment((1L..2L).map { phone.add(it) })
        val lib = library()
        visited(lib)
        rig.server.requests.clear()
        for (now in listOf(Link.METERED, Link.NONE)) {
            link = now
            val c = checked(lib)
            assertEquals(ObjectsCheck.PARTIAL, c.health.objects)
            assertFalse(c.health.complete)
        }
        assertEquals("no request without a network the visit may use", 0, rig.server.requests.size)
        link = Link.METERED
        assertTrue("the visit's tap for mobile data is the look's too", runBlocking { lib.checkObjects(allowMetered = true) }!!.health.complete)
    }

    @Test
    fun objectsThatAreNotOursOrDoNotOpenAreLeftAloneAndDoNotKeepTheListIncomplete() {
        val real = rig.putObject(LibraryKit.entry(1, size = 40, sha = null))
        // A stray name, an object too short to be an original, one of another key, and one whose record names another object.
        rig.server.objects["o/notes.txt"] = Stored(ByteArray(5000), emptyMap())
        rig.server.objects["o/" + LibraryKit.id(2)] = Stored(ByteArray(100), emptyMap())
        rig.server.objects["o/" + LibraryKit.id(3)] = Stored(ByteArray(5000) { 9 }, emptyMap())
        rig.server.objects["o/" + LibraryKit.id(4)] = rig.server.objects.getValue("o/$real")
        val lib = library()
        visited(lib)
        val c = checked(lib)
        assertEquals(setOf(real), ids(c.rows))
        assertEquals(LibraryHealth(objects = ObjectsCheck.CHECKED, unlisted = 1), c.health)
        assertEquals("the stray and the short one are not read at all", setOf("o/$real", "o/" + LibraryKit.id(3), "o/" + LibraryKit.id(4)), headReads().map { it.key }.toSet())
    }

    @Test
    fun aSavedPartOfTheListThatIsGoneWhenTheLookMergesAgainNeverLeavesTheListComplete() {
        // One segment names three files; two more objects are in no segment.
        val named = (1..3).map { rig.putObject(LibraryKit.entry(it, size = 20, sha = null)) }
        LibraryBucket.put(rig, LibraryKit.name(1), 1, (1..3).map { LibraryKit.entry(it, size = 20, sha = null) })
        (4..5).forEach { rig.putObject(LibraryKit.entry(it, size = 20, sha = null)) }
        val lib = library()
        assertEquals(named.toSet(), ids(visited(lib).rows))
        // Another reader's whole listing (a restore's, the duplicate check's) or a disk error takes the saved copy before the look merges again.
        caches.last().drop(LibraryKit.name(1))
        val c = checked(lib)
        assertFalse("three files the look counted as named are not in the rows", c.health.complete)
        assertEquals(ObjectsCheck.PARTIAL, c.health.objects)
        assertTrue(c.health.damaged)
    }

    @Test
    fun onePartOfTheListLostWhileAnotherBecomesReadableIsStillALookThatLostFiles() {
        // S1 names three files, S2 two more; two objects are in no segment. At the visit S2 does not open (its bytes are damaged).
        val s1 = (1..3).map { LibraryKit.entry(it, size = 20, sha = null) }
        val s2 = (4..5).map { LibraryKit.entry(it, size = 20, sha = null) }
        (1..7).forEach { rig.putObject(LibraryKit.entry(it, size = 20, sha = null)) }
        LibraryBucket.put(rig, LibraryKit.name(1), 1, s1)
        val good = LibraryBucket.put(rig, LibraryKit.name(2), 2, s2)
        rig.server.objects[rig.prefix + "x/" + LibraryKit.name(2)] = Stored(good.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }, emptyMap())
        val lib = library()
        val v = visited(lib)
        assertEquals(s1.map { it.id }.toSet(), ids(v.rows))
        assertEquals(1, v.health.unreadable)
        // Before the look merges again the saved copy of S2 is whole and the one of S1 is gone: one part cannot be read, as before, and it is another one.
        assertTrue(caches.last().save(LibraryKit.name(2), good))
        caches.last().drop(LibraryKit.name(1))
        val c = checked(lib)
        assertFalse("the three files of S1 are not in the rows", s1.any { it.id in ids(c.rows) })
        assertEquals("the count of unreadable parts did not change, the files did", 1, c.health.unreadable)
        assertEquals(ObjectsCheck.PARTIAL, c.health.objects)
        assertFalse(c.health.complete)
    }

    @Test
    fun aNotFoundThatDoesNotSayTheKeyIsGoneIsAFailedReadAndOnlyNoSuchKeyIsAnObjectThatWent() {
        val sources = (1L..3L).map { phone.add(it) }
        runWithoutASegment(sources)
        val one = rig.idOf(sources[1])
        var how = "bare"
        rig.server.inject(times = 100, fault = Fault.Status(404)) { how == "bare" && it.method == "GET" && it.key == "o/$one" }
        rig.server.inject(times = 100, fault = Fault.Status(404, "NoSuchKey")) { how == "gone" && it.method == "GET" && it.key == "o/$one" }
        val lib = library()
        visited(lib)
        val bare = checked(lib)
        assertEquals("a 404 a proxy or a gateway made says nothing of the object", ObjectsCheck.PARTIAL, bare.health.objects)
        assertFalse(bare.health.complete)
        assertFalse(one in ids(bare.rows))
        // The bucket itself says the key is not there: deleted since the listing, nothing to show.
        how = "gone"
        val gone = checked(lib)
        assertEquals(ObjectsCheck.CHECKED, gone.health.objects)
        assertEquals(2, gone.rows.size)
        how = "there"
        assertEquals(3, checked(lib).rows.size)
    }

    @Test
    fun aRecordAnsweredWithTheWholeObjectOrAnotherRangeIsAFailedReadNotAnObjectLeftAlone() {
        val sources = (1L..3L).map { phone.add(it) }
        runWithoutASegment(sources)
        for (bad in listOf<() -> Unit>({ rig.server.ignoresRange = true }, { rig.server.rangeShift = 1 }, { rig.server.contentRangeTotal = { "*" } })) {
            val lib = library()
            visited(lib)
            bad()
            val c = checked(lib)
            assertEquals("an answer that is not the range asked says nothing of the object", ObjectsCheck.PARTIAL, c.health.objects)
            assertFalse(c.health.complete)
            assertEquals(3, c.rows.size + c.health.hidden)
            rig.server.ignoresRange = false
            rig.server.rangeShift = 0
            rig.server.contentRangeTotal = { null }
        }
        // An object of another length than the listing says is that object's damage: left alone, and the look is whole.
        rig.server.contentRangeTotalShift = 7
        val lib = library()
        visited(lib)
        val c = checked(lib)
        assertEquals(ObjectsCheck.CHECKED, c.health.objects)
        assertEquals(0, c.rows.size)
    }

    @Test
    fun aListingOfObjectsThatGoesRoundOrSendsATokenTooLongIsCutAndThePartialLookSaysSo() {
        for (k in 1..1_500) rig.putObject(LibraryKit.entry(k, size = 16, sha = null))
        // A token seen before is not sent again, one too long is not sent at all, and pages that never end stop at the cap.
        val cases = listOf<Pair<Int, () -> Unit>>(
            2 to { rig.server.listGoesRound = true }, 1 to { rig.server.listTokenPadding = 2 * CoreKit.MAX_TOKEN }, CoreKit.MAX_OBJECT_PAGES to { rig.server.listEmptyForever = true },
        )
        for ((pages, bad) in cases) {
            val lib = library(headsAtMost = 0)
            visited(lib)
            rig.server.requests.clear()
            bad()
            val c = checked(lib)
            assertEquals(ObjectsCheck.PARTIAL, c.health.objects)
            assertFalse(c.health.complete)
            assertEquals(pages, rig.server.requests.count(::isObjectList))
            rig.server.listGoesRound = false
            rig.server.listTokenPadding = 0
            rig.server.listEmptyForever = false
        }
    }

    @Test
    fun aListingOfObjectsThatSaysMoreFollowAndGivesNoTokenIsNeverAWholeLook() {
        runWithoutASegment((1L..3L).map { phone.add(it) })
        val lib = library()
        visited(lib)
        rig.server.listPageSize = 2
        rig.server.listDropsToken = true
        val c = checked(lib)
        assertEquals(ObjectsCheck.PARTIAL, c.health.objects)
        assertFalse("two of three objects seen, and the bucket said more follow", c.health.complete)
    }

    @Test
    fun theBackupsCheckDecidesNothingFromAListingOfObjectsThatWasNotReadToItsEnd() {
        val sources = (1L..12L).map { phone.add(it, size = 2000 + it.toInt()) }
        engine(rig.target(contents = null)).run(sources)
        val checkedAt = rig.state().reconciledAtMs()
        assertTrue(checkedAt > 0)
        rig.nowMs += 60_000
        // Five names a page and no token for the next: seven of the twelve objects are not in what the bucket sends.
        rig.server.listPageSize = 5
        rig.server.listDropsToken = true
        rig.server.requests.clear()
        val target = rig.target(contents = null, unlistedAt = { rig.nowMs })
        val result = engine(target).run(sources)
        assertEquals("no file is called lost from a short listing", 0, target.lostCount())
        assertEquals("and none is uploaded again", 0, rig.server.requests("PUT", "o/").size)
        assertEquals(0, result.copied)
        assertEquals("the check was not made: it is due again at the next run", checkedAt, rig.state().reconciledAtMs())
    }

    @Test
    fun aHeldObjectOfADeletedIdKeepsTheDamageSaidWhileAPartOfTheListCannotBeRead() {
        val sources = (1L..4L).map { phone.add(it, size = 2000 + it.toInt()) }
        engine(rig.target(contents = null)).run(sources)
        val id = rig.idOf(sources[0])
        val late = 4_000_000_000_000L
        LibraryBucket.put(rig, LibraryKit.name(2), ("""{"seg":1,"seq":2,"replaces":[]}""" + "\n" + rig.tombstone(id, late, late)).toByteArray())
        // A part that does not open: it may hold the entry that put the file back, and the file's object is still in the bucket.
        rig.server.objects[rig.prefix + "x/" + LibraryKit.name(3)] = Stored(ByteArray(64) { 7 }, emptyMap())
        rig.nowMs += 60_000
        val target = rig.target(contents = null, unlistedAt = { rig.nowMs })
        engine(target).run(sources.drop(1))
        assertEquals("named by a tombstone alone: a file may be missing from the list", 1, target.damagedCount())
        // The object is gone (erased): every object the bucket holds has an entry, and the part that cannot be read is not said for ever.
        rig.server.objects.remove(rig.prefix + "o/" + id)
        rig.nowMs += 60_000
        val after = rig.target(contents = null, unlistedAt = { rig.nowMs })
        engine(after).run(sources.drop(1))
        assertEquals(0, after.damagedCount())
    }

    @Test
    fun unnamedObjectsPastTheNamesOneLookKeepsAreCountedAsNotShown() {
        // The same bytes under many names: nothing is read of them here (no record a look), only the listing counts.
        val one = Stored(ByteArray(CloudChunks.HEAD + 32), emptyMap())
        val n = CoreKit.MAX_UNLISTED + 150
        for (k in 1..n) rig.server.objects["o/" + LibraryKit.id(k)] = one
        val lib = library(headsAtMost = 0)
        visited(lib)
        val c = checked(lib)
        assertEquals("every unnamed object is counted, the ones past the cap too", n, c.health.hidden)
        assertFalse(c.health.complete)
        assertFalse("a phone that keeps no record would read the same ones again", c.health.moreToRead)
    }

    @Test
    fun pastTheNamesOneLookKeepsEveryKeptRecordIsShownAndNoFurtherLookIsOffered() {
        val n = CoreKit.MAX_UNLISTED + 150
        for (k in 1..n) rig.putObject(LibraryKit.entry(k, size = 16, sha = null))
        val root = File(tmp.newFolder(), SegmentCache.ROOT)
        val lib = library(root, headsAtMost = 8_000)
        visited(lib)
        val first = checked(lib)
        assertEquals(8_000, first.rows.size)
        assertTrue("records were kept: the next look goes on", first.health.moreToRead)
        assertTrue(checked(lib).health.moreToRead)
        val third = checked(lib)
        assertEquals(CoreKit.MAX_UNLISTED, third.rows.size)
        assertEquals(LibraryHealth(objects = ObjectsCheck.CHECKED, unlisted = CoreKit.MAX_UNLISTED, hidden = 150), third.health)
        assertFalse("the 150 past the cap are never read by a look", third.health.moreToRead)
        assertFalse(third.health.complete)
        rig.server.requests.clear()
        checked(lib)
        assertEquals("and a further look reads no record again", 0, headReads().size)
    }

    @Test
    fun aLookBeforeAnyVisitOrAfterTheScreenWasLeftAnswersNothing() {
        val lib = library()
        assertNull(runBlocking { lib.checkObjects(false) })
        visited(lib)
        readers.last().close()
        assertNull(runBlocking { lib.checkObjects(false) })
    }

    // ------------------------------------------------------------------------------------------------------------- a lost segment (the drill)

    @Test
    fun aLostNewestSegmentIsSeenAtOnceShownWholeAndWrittenBackByTheNextBackupRunWithNoDamageLeft() {
        // 12 files in three segments of four.
        val sources = (1L..12L).map { phone.add(it, size = 2000 + it.toInt()) }
        for (part in sources.chunked(4)) {
            engine(rig.target(contents = null)).run(part)
            rig.nowMs += 60_000
        }
        assertEquals(3, rig.segments().size)
        // The middle one goes (a gap) and so does the newest (no gap says it was there).
        val doomed = rig.segments().filter { segmentSeq(it) != 1 }
        assertEquals(2, doomed.size)
        doomed.forEach { rig.server.objects.remove(it) }

        val root = File(rig.dir, SegmentCache.ROOT)
        val lib = library(root)
        val v = visited(lib)
        assertEquals("the list names four of the twelve", 4, v.rows.size)
        assertFalse("and is not called complete on its own word", v.health.complete)
        val c = checked(lib)
        assertEquals(sources.map(rig::idOf).toSet(), ids(c.rows))
        assertEquals(8, c.health.unlisted)
        assertTrue(c.health.complete)

        // The next backup run, a minute later: its own check was made three runs ago and is not due for a week. The library's note makes it due now.
        val cache = SegmentCache(root, readers.last().stamp) { 10L shl 30 }
        assertEquals(rig.nowMs, cache.manifest()!!.unlistedAtMs)
        assertTrue("the run's last check is older than the library's look", rig.state().reconciledAtMs() in 1 until rig.nowMs)
        rig.server.requests.clear()
        rig.nowMs += 60_000
        val target = rig.target(contents = null, unlistedAt = { cache.manifest()?.unlistedAtMs ?: 0 })
        val result = engine(target).run(sources)
        assertEquals("nothing is uploaded again", 0, rig.server.requests("PUT", "o/").size)
        assertEquals(0, result.copied)
        assertEquals("the eight entries are written back as a segment", 1, rig.server.requests("PUT", "x/").size)
        assertEquals("every object has an entry again: nothing is called damaged", 0, target.damagedCount())
        assertEquals(0, result.damaged)
        assertEquals(12, rig.indexEntries().size)

        // The library again: everything from the list, nothing left to repair, and the note is gone.
        val after = library(root)
        assertEquals(12, visited(after).rows.size)
        val done = checked(after)
        assertEquals(0, done.health.unlisted)
        assertTrue(done.health.complete)
        assertEquals(0L, cache.manifest()!!.unlistedAtMs)
        // A run after that has no check to make.
        rig.server.requests.clear()
        engine(rig.target(contents = null, unlistedAt = { cache.manifest()?.unlistedAtMs ?: 0 })).run(sources)
        assertEquals(0, rig.server.requests.count { it.key.startsWith("x/") || isObjectList(it) })
    }

    private fun segmentSeq(key: String): Int {
        val name = key.removePrefix(rig.prefix + "x/")
        val plain = com.markfoundry.sealedbucket.backup.cloud.CloudSeal.open(rig.master, com.markfoundry.sealedbucket.backup.cloud.CloudFormat.KIND_INDEX, CloudIndex.segmentId(name)!!, rig.objectBytes("x/$name"))
        return com.markfoundry.sealedbucket.backup.cloud.CloudEntry.parseSegment(plain)!!.seq
    }

    @Test
    fun withoutTheLibrarysNoteARunInsideTheWeekStillAsksNothing() {
        val sources = (1L..3L).map { phone.add(it) }
        engine(rig.target(contents = null)).run(sources)
        rig.server.requests.clear()
        engine(rig.target(contents = null)).run(sources)
        assertEquals("a run with nothing new and no note makes no request", 0, rig.server.requests.size)
    }

    // ------------------------------------------------------------------------------------------------------------- G2 against the bucket

    @Test
    fun twoDifferentPhotosWithOneNameInOneFolderUploadedAtDifferentTimesAreBothRows() {
        // IMG_0001.jpg, backed up; later the counter starts again and another photo gets that name (the first was freed from the phone).
        val first = phone.add(1, name = "IMG_0001.jpg", size = 3000, modifiedMs = 1_700_000_000_000L)
        engine(rig.target()).run(listOf(first))
        val second = phone.add(2, name = "IMG_0001.jpg", size = 4000, modifiedMs = 1_750_000_000_000L)
        engine(rig.target()).run(listOf(second))
        assertEquals(2, rig.objectKeys().size)
        val lib = library()
        val rows = visited(lib).rows
        assertEquals("neither photo is hidden behind the other", setOf(rig.idOf(first), rig.idOf(second)), ids(rows))
        assertEquals(listOf(0, 0), listOf(rows.olderCount(0), rows.olderCount(1)))
        // The same bytes sent again under another time are one file with an older copy.
        val again = first.copy(modifiedMs = 1_760_000_000_000L)
        phone.edit(1, phone.content(1), again.modifiedMs)
        engine(rig.target(contents = null)).run(listOf(again))
        val folded = visited(library()).rows
        assertEquals(setOf(rig.idOf(again), rig.idOf(second)), ids(folded))
        assertEquals(1, folded.olderCount(folded.indexOf(rig.idOf(again))))
    }
}

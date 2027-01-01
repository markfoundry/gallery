package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The library's list of the bucket (design section 3.1): what a visit asks for and keeps, what a second one skips, what goes when a name vanishes, what a damaged
 * or missing segment, the network, the consent and Stop do to it, and what the packed rows weigh at 100,000 items.
 */
class LibraryIndexTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    @Volatile private var link = Link.UNMETERED
    private val reader by lazy { rig.reader(link = { link }) }
    private var free = 10L shl 30
    private val root by lazy { File(tmp.newFolder(), SegmentCache.ROOT) }

    @After
    fun stop() {
        reader.close()
        rig.close()
    }

    private fun cache() = SegmentCache(root, reader.stamp) { free }

    private fun index(c: SegmentCache = cache(), privateFolder: (String) -> Boolean = { false }) = LibraryIndex(reader, c, privateFolder)

    private fun visit(i: LibraryIndex, allowMetered: Boolean = false, partial: ((PackedRows) -> Unit)? = null) = runBlocking { i.visit(allowMetered, partial = partial) }

    private fun done(v: LibraryIndex.Visit) = v as? LibraryIndex.Visit.Done ?: throw AssertionError("not done: ${v.javaClass.simpleName}")

    /** [segments] segments of [per] files each, numbered from [from]; the files of one segment are not in any other. */
    private fun fill(segments: Int, per: Int = 3, from: Int = 1) {
        for (k in from until from + segments) LibraryBucket.put(rig, LibraryKit.name(k), k, (0 until per).map { j -> LibraryKit.entry((k - 1) * per + j + 1) })
    }

    private fun gets() = LibraryBucket.segmentGets(rig)

    private fun lists() = LibraryBucket.lists(rig)

    private fun listedOnDisk(): Set<String> = File(root, "x").listFiles()?.map { it.name }?.toSet() ?: emptySet()

    private fun waitUntil(ms: Long = 10_000, what: String = "the condition", cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            if (System.currentTimeMillis() > end) fail("timed out waiting for $what")
            Thread.sleep(10)
        }
    }

    private fun isList(r: com.markfoundry.sealedbucket.net.FakeS3Server.Seen) = r.method == "GET" && r.key.isEmpty() && r.param("list-type") == "2"

    @Test
    fun aSecondVisitIsTheListingPlusOnlyTheSegmentsThatAreNew() {
        fill(6)
        val first = done(visit(index()))
        assertEquals(18, first.rows.size)
        assertEquals(6, gets().size)
        assertEquals("one listing page for under 1,000 names", 1, lists().size)
        assertEquals(LibraryHealth(), first.health)
        rig.server.requests.clear()
        // The next visit (a new index, as after a restart of the app) asks for the listing and for nothing else.
        val second = done(visit(index()))
        assertEquals(18, second.rows.size)
        assertEquals(0, gets().size)
        assertEquals(1, lists().size)
        assertEquals((0 until 18).map { first.rows.id(it) }, (0 until 18).map { second.rows.id(it) })
        // Two new segments: those two, and the list grows.
        fill(2, from = 7)
        rig.server.requests.clear()
        val third = done(visit(index()))
        assertEquals(24, third.rows.size)
        assertEquals(setOf("x/" + LibraryKit.name(7), "x/" + LibraryKit.name(8)), gets().map { it.key }.toSet())
        assertEquals(emptyList<Any>(), LibraryBucket.writes(rig))
    }

    @Test
    fun aNameTheBucketNoLongerListsLeavesTheListAndTheDisk() {
        fill(5)
        val idx = index()
        assertEquals(15, done(visit(idx)).rows.size)
        assertTrue(File(root, "x/" + LibraryKit.name(3)).exists())
        LibraryBucket.remove(rig, LibraryKit.name(3))
        rig.server.requests.clear()
        val again = done(visit(idx))
        assertEquals(12, again.rows.size)
        assertEquals("the number is a gap now", 1, again.health.gaps)
        assertFalse("gone from the disk, not only from the list", File(root, "x/" + LibraryKit.name(3)).exists())
        assertEquals(setOf(1, 2, 4, 5).map { LibraryKit.name(it) }.toSet(), listedOnDisk())
        assertEquals(0, gets().size)
        assertNull(runBlocking { idx.entry(LibraryKit.id(7)) })
    }

    @Test
    fun aSegmentThatChangedSizeIsFetchedAgain() {
        fill(3)
        val idx = index()
        done(visit(idx))
        LibraryBucket.put(rig, LibraryKit.name(2), 2, (100..105).map { LibraryKit.entry(it) })
        rig.server.requests.clear()
        val again = done(visit(idx))
        assertEquals(listOf("x/" + LibraryKit.name(2)), gets().map { it.key })
        assertEquals(3 + 6 + 3, again.rows.size)
        assertArrayEquals("the new copy, as the bucket holds it", LibraryBucket.bytesOf(rig, LibraryKit.name(2)), File(root, "x/" + LibraryKit.name(2)).readBytes())
    }

    @Test
    fun aDamagedSegmentIsCountedKeptAsFetchedAndNotAskedForAgain() {
        fill(4)
        val damaged = LibraryBucket.bytesOf(rig, LibraryKit.name(2)).copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        rig.server.objects["x/" + LibraryKit.name(2)] = Stored(damaged, emptyMap())
        val idx = index()
        val first = done(visit(idx))
        assertEquals(9, first.rows.size)
        assertEquals(LibraryHealth(unreadable = 1, gaps = 1), first.health)
        assertTrue(first.health.damaged)
        assertArrayEquals("kept exactly as it came", damaged, File(root, "x/" + LibraryKit.name(2)).readBytes())
        rig.server.requests.clear()
        val second = done(visit(index()))
        assertEquals("it is not fetched on every visit", 0, gets().size)
        assertEquals(first.health, second.health)
        assertEquals(9, second.rows.size)
    }

    @Test
    fun aSegmentThatIsGoneWhenAskedForIsUnreadableAndAskedForAgainNextTime() {
        fill(3)
        val gone = LibraryKit.name(2)
        val kept = LibraryBucket.bytesOf(rig, gone)
        rig.server.onRequest = { if (it.method == "GET" && it.key == "x/$gone") LibraryBucket.remove(rig, gone) }
        val idx = index()
        val first = done(visit(idx))
        assertEquals(6, first.rows.size)
        assertEquals(1, first.health.unreadable)
        assertFalse("nothing to keep", File(root, "x/$gone").exists())
        rig.server.onRequest = null
        rig.server.objects["x/$gone"] = Stored(kept, emptyMap())
        rig.server.requests.clear()
        val second = done(visit(idx))
        assertEquals(listOf("x/$gone"), gets().map { it.key })
        assertEquals(9, second.rows.size)
        assertEquals(LibraryHealth(), second.health)
    }

    @Test
    fun aThousandAndOneStraysAreTwoListingPagesAndNeverFetched() {
        fill(3)
        for (n in 1..1001) rig.server.objects["x/stray%04d".format(n)] = Stored(ByteArray(10), emptyMap())
        val v = done(visit(index()))
        assertEquals("one request per 1,000 names", 2, lists().size)
        assertEquals(1001, v.stats.strays)
        assertEquals(1004, v.stats.segments)
        assertEquals(9, v.rows.size)
        assertEquals(3, gets().size)
        assertTrue(gets().all { it.key.removePrefix("x/") in (1..3).map { n -> LibraryKit.name(n) } })
    }

    @Test
    fun aSegmentOverTheCapIsNotOursAndIsNotFetched() {
        fill(2)
        val big = LibraryKit.name(9)
        rig.server.objects["x/$big"] = Stored(ByteArray(SegmentCache.MAX_SEGMENT + 1), emptyMap())
        val v = done(visit(index()))
        assertEquals(6, v.rows.size)
        assertEquals(1, v.health.unreadable)
        assertEquals(setOf(LibraryKit.name(1), LibraryKit.name(2)), gets().map { it.key.removePrefix("x/") }.toSet())
        assertFalse(File(root, "x/$big").exists())
    }

    @Test
    fun aListingThatGoesRoundIsCutTheListIsNotWholeAndNoSavedCopyIsDropped() {
        fill(4)
        done(visit(index()))
        // The bucket no longer lists segment 4, and its listing never ends (every page is the first one, with the same token).
        LibraryBucket.remove(rig, LibraryKit.name(4))
        for (n in 1..1001) rig.server.objects["x/stray%04d".format(n)] = Stored(ByteArray(10), emptyMap())
        rig.server.listGoesRound = true
        rig.server.requests.clear()
        val v = done(visit(index()))
        assertEquals("cut at the token it gave before", 2, lists().size)
        assertTrue("not whole", v.health.damaged)
        assertEquals(9, v.rows.size)
        assertTrue("a listing cut short drops no saved copy", File(root, "x/" + LibraryKit.name(4)).exists())
        // Offline, the saved list says the same.
        link = Link.NONE
        val saved = (visit(index()) as LibraryIndex.Visit.Offline).saved!!
        assertTrue(saved.health.damaged)
    }

    @Test
    fun moreSegmentsThanAListOfOursCanHaveAreNotReadAndTheListIsNotWhole() {
        // Names of segments with no bytes: none is fetched (no sealed segment is that small).
        for (n in 1..CoreKit.MAX_SEGMENTS + 1_500) rig.server.objects["x/" + LibraryKit.name(n)] = Stored(ByteArray(0), emptyMap())
        val v = done(visit(index()))
        assertEquals("every page up to the cap, and no page after it", CoreKit.MAX_SEGMENTS / 1000 + 1, lists().size)
        assertEquals("nothing fetched", 0, gets().size)
        assertEquals("no more names than the cap", CoreKit.MAX_SEGMENTS, v.stats.segments)
        assertEquals("the ones listed, and one more for the rest", CoreKit.MAX_SEGMENTS + 1, v.health.unreadable)
    }

    @Test
    fun aListingOfMoreObjectsThanAListOfOursCanHaveIsNotReadToItsEnd() {
        fill(2)
        for (n in 1..CoreKit.MAX_LISTED + 1) rig.server.objects["x/stray%06d".format(n)] = Stored(ByteArray(1), emptyMap())
        val v = done(visit(index()))
        assertEquals(CoreKit.MAX_LISTED / 1000, lists().size)
        assertTrue("not whole", v.health.damaged)
        assertEquals(6, v.rows.size)
    }

    @Test
    fun aListingThatSaysMoreFollowAndGivesNoTokenIsNotWholeAndNoSavedCopyIsDropped() {
        fill(4)
        done(visit(index()))
        // Two names a page and no token for the next: segments 1 and 2 alone read as a list with no gap.
        rig.server.listPageSize = 2
        rig.server.listDropsToken = true
        val i = index()
        val v = done(visit(i))
        assertTrue("not whole", v.health.damaged)
        assertEquals(false, i.readWhole())
        assertEquals(6, v.rows.size)
        assertTrue("a listing cut short drops no saved copy", File(root, "x/" + LibraryKit.name(4)).exists())
    }

    @Test
    fun aServerThatSendsMoreThanAskedIsReadOnlyAsFarAsAsked() {
        fill(2)
        for (n in 1..4_000) rig.server.objects["x/stray%06d".format(n)] = Stored(ByteArray(1), emptyMap())
        // max-keys ignored: one page of everything.
        rig.server.listPageSize = 5_000
        val v = done(visit(index()))
        assertEquals(1, lists().size)
        assertTrue("what was past the 1,000 asked for was not read: not whole", v.health.damaged)
        assertEquals("strays are only counted, and only the ones read", 998, v.stats.strays)
        assertEquals(6, v.rows.size)
    }

    @Test
    fun aProviderOfSmallPagesStillListsALongBucketWhole() {
        // Ten years of a run a day, served ten names a page: 370 pages, and nothing is cut.
        for (n in 1..3_700) rig.server.objects["x/" + LibraryKit.name(n)] = Stored(ByteArray(0), emptyMap())
        rig.server.listPageSize = 10
        val v = done(visit(index()))
        assertEquals(370, lists().size)
        assertEquals(3_700, v.stats.segments)
        assertEquals("each name listed (none of them opens), and nothing for a cut", 3_700, v.health.unreadable)
    }

    @Test
    fun aTokenTooLongToBeOneEndsTheListing() {
        fill(2)
        for (n in 1..1_500) rig.server.objects["x/stray%06d".format(n)] = Stored(ByteArray(1), emptyMap())
        rig.server.listTokenPadding = 2 * CoreKit.MAX_TOKEN
        val v = done(visit(index()))
        assertEquals("not sent back", 1, lists().size)
        assertTrue(v.health.damaged)
        assertEquals(6, v.rows.size)
    }

    @Test
    fun aListingOfEmptyPagesThatNeverEndsIsCut() {
        rig.server.listEmptyForever = true
        val v = done(visit(index()))
        assertEquals(CoreKit.MAX_LIST_PAGES, lists().size)
        assertTrue(v.health.damaged)
        assertEquals(0, v.rows.size)
    }

    @Test
    fun aFullPhoneKeepsOnlyItsShareOfSegmentsInMemory() {
        fill(4)
        val sizes = (1..4).map { rig.server.objects.getValue("x/" + LibraryKit.name(it)).bytes.size.toLong() }
        // Room for two, never three.
        val cap = 2 * sizes.max() + sizes.min() / 2
        assertTrue(cap < 3 * sizes.min())
        free = 0
        val v = done(visit(LibraryIndex(reader, cache(), inMemoryMax = cap)))
        assertEquals("nothing saved on a full phone", emptySet<String>(), listedOnDisk())
        assertEquals("two segments read from memory", 6, v.rows.size)
        assertEquals("the rest cannot be read, so the list is not whole", 2, v.health.unreadable)
        assertEquals("every segment was fetched", 4, gets().size)
    }

    @Test
    fun aSegmentOfASizeNoSealedSegmentHasIsNotFetchedAndCountedUnreadable() {
        fill(2)
        for ((k, size) in listOf(0, 1, 17, 2_000).withIndex()) rig.server.objects["x/" + LibraryKit.name(10 + k)] = Stored(ByteArray(size) { 9 }, emptyMap())
        val v = done(visit(index()))
        assertEquals(6, v.rows.size)
        val possible = listOf(0L, 1, 17, 2_000).count { CloudFormat.plainLength(CloudFormat.KIND_INDEX, it) >= 0 }
        assertEquals(4, v.health.unreadable)
        assertEquals("only names of a size a segment can have are asked for", 2 + possible, gets().size)
        // A segment saved before that the bucket now lists with such a size: the saved copy is of another object, and is not read for it.
        LibraryBucket.put(rig, LibraryKit.name(20), 20, listOf(LibraryKit.entry(60)))
        assertEquals(7, done(visit(index())).rows.size)
        rig.server.objects["x/" + LibraryKit.name(20)] = Stored(ByteArray(17), emptyMap())
        val after = done(visit(index()))
        assertEquals(6, after.rows.size)
        assertEquals(5, after.health.unreadable)
    }

    @Test
    fun aBodyBiggerThanItsListingSaidIsUnreadableAndNotAskedForAgain() {
        fill(2)
        val big = LibraryKit.name(9)
        rig.server.objects["x/$big"] = Stored(ByteArray(SegmentCache.MAX_SEGMENT + 1), emptyMap())
        val listed = CloudFormat.objectLength(CloudFormat.KIND_INDEX, 100)
        rig.server.listedSize = { if (it == "x/$big") listed else null }
        val first = done(visit(index()))
        assertEquals(1, first.health.unreadable)
        assertEquals(1, gets().count { it.key == "x/$big" })
        rig.server.requests.clear()
        val second = done(visit(index()))
        assertEquals(1, second.health.unreadable)
        assertEquals("not fetched on every visit", 0, gets().size)
        // Listed with another size: another object, asked for again.
        rig.server.listedSize = { if (it == "x/$big") listed + 32 else null }
        done(visit(index()))
        assertEquals(1, gets().count { it.key == "x/$big" })
    }

    @Test
    fun aVisitThatFailsPartWayLeavesTheLastWholeListSoAnOfflineVisitShowsNoDamage() {
        fill(3)
        done(visit(index()))
        // Three new segments; one of them cannot be had now; segment 2 left the bucket.
        fill(3, from = 4)
        LibraryBucket.remove(rig, LibraryKit.name(2))
        rig.server.inject(times = 2, fault = Fault.Status(503)) { it.method == "GET" && it.key == "x/" + LibraryKit.name(5) }
        val failed = visit(index())
        val unreachable = failed as? LibraryIndex.Visit.Unreachable ?: throw AssertionError("not unreachable: ${failed.javaClass.simpleName}")
        assertEquals("the last whole list", 9, unreachable.saved!!.rows.size)
        assertEquals(LibraryHealth(), unreachable.saved!!.health)
        link = Link.NONE
        val offline = (visit(index()) as LibraryIndex.Visit.Offline).saved!!
        assertEquals(9, offline.rows.size)
        assertEquals("a segment never fetched is no damage", LibraryHealth(), offline.health)
        // Back online and whole: the new list, and segment 2's copy goes.
        link = Link.UNMETERED
        val whole = done(visit(index()))
        assertEquals(15, whole.rows.size)
        assertFalse(File(root, "x/" + LibraryKit.name(2)).exists())
    }

    @Test
    fun aDamagedListFileKeepsTheSavedCopiesAndTheNextVisitFetchesNothingAgain() {
        fill(4)
        done(visit(index()))
        File(root, "list.json").writeText("{ not a list")
        assertNull("no list to show until the next visit", runBlocking { index().saved() })
        rig.server.requests.clear()
        val v = done(visit(index()))
        assertEquals(12, v.rows.size)
        assertEquals(LibraryHealth(), v.health)
        assertEquals("the copies were kept", 0, gets().size)
    }

    @Test
    fun atMostFourSegmentsAreAskedForAtOnceAndFourAreReached() {
        fill(16)
        val inFlight = AtomicInteger()
        val most = AtomicInteger()
        rig.server.onRequest = {
            if (it.method == "GET" && it.key.startsWith("x/")) {
                most.accumulateAndGet(inFlight.incrementAndGet()) { a, b -> maxOf(a, b) }
                Thread.sleep(120)
                inFlight.decrementAndGet()
            }
        }
        done(visit(index()))
        assertEquals("four at a time, and no more", 4, most.get())
        assertEquals(16, gets().size)
    }

    @Test
    fun leavingTheScreenMidwayKeepsWhatCameAndTheNextVisitAsksForTheRest() {
        fill(12)
        rig.server.onRequest = { if (it.method == "GET" && it.key.startsWith("x/")) Thread.sleep(250) }
        val idx = index()
        runBlocking {
            val job = async(Dispatchers.Default) { idx.visit(false) }
            waitUntil(what = "four segments in flight") { gets().size >= 4 }
            job.cancel()
            try {
                withTimeout(5000) { job.await() }
                fail("a cancelled visit gave an answer")
            } catch (_: CancellationException) {
                // expected
            }
        }
        val kept = listedOnDisk().size
        assertTrue("some came, not all: $kept", kept in 1..11)
        rig.server.onRequest = null
        rig.server.requests.clear()
        val again = done(visit(index()))
        assertEquals(36, again.rows.size)
        assertEquals("only the rest is asked for", 12 - kept, gets().size)
    }

    @Test
    fun consentWithdrawnMidwayEndsTheVisitWithItsWordsAndKeepsWhatCame() {
        fill(12)
        val seen = AtomicInteger()
        rig.server.onRequest = {
            if (it.method == "GET" && it.key.startsWith("x/")) {
                if (seen.incrementAndGet() == 3) rig.consent = false
                Thread.sleep(100)
            }
        }
        val v = visit(index())
        assertEquals(CloudWhy.NOT_ALLOWED, (v as? LibraryIndex.Visit.Refused)?.why)
        assertTrue("no more than the ones in flight: ${gets().size}", gets().size <= 3 + LibraryIndex.LANES)
        assertEquals(emptyList<Any>(), LibraryBucket.writes(rig))
        // Allowed again: the visit goes on from what is saved.
        rig.consent = true
        rig.server.onRequest = null
        val kept = listedOnDisk().size
        rig.server.requests.clear()
        assertEquals(36, done(visit(index())).rows.size)
        assertEquals(12 - kept, gets().size)
    }

    @Test
    fun aNetworkThatChangesMidwayStopsTheVisitWithTheNetworkRule() {
        fill(12)
        val seen = AtomicInteger()
        rig.server.onRequest = {
            if (it.method == "GET" && it.key.startsWith("x/")) {
                if (seen.incrementAndGet() == 3) link = Link.METERED
                Thread.sleep(80)
            }
        }
        val metered = visit(index()) as LibraryIndex.Visit.NeedsMetered
        assertNull("nothing was saved as a list yet", metered.saved)
        assertTrue("only the ones already in flight: ${gets().size}", gets().size <= 3 + LibraryIndex.LANES)
        val kept = listedOnDisk().size
        // The Wi-Fi is back for a visit of twelve more, and goes away in the middle of that one.
        link = Link.UNMETERED
        fill(12, from = 13)
        seen.set(0)
        rig.server.onRequest = {
            if (it.method == "GET" && it.key.startsWith("x/")) {
                if (seen.incrementAndGet() == 3) link = Link.NONE
                Thread.sleep(80)
            }
        }
        val off = visit(index())
        assertTrue(off.javaClass.simpleName, off is LibraryIndex.Visit.Offline)
        link = Link.UNMETERED
        rig.server.onRequest = null
        rig.server.requests.clear()
        assertEquals(72, done(visit(index())).rows.size)
        assertEquals("everything is saved in the end", 24, listedOnDisk().size)
        assertTrue("the first visit kept what came before the rule changed: $kept", kept in 1..11)
    }

    @Test
    fun stopEndsTheRequestsInFlightAtOnceAndTheVisitIsClosed() {
        fill(8)
        rig.server.onRequest = { if (it.method == "GET" && it.key.startsWith("x/")) Thread.sleep(4000) }
        val idx = index()
        runBlocking {
            val job = async(Dispatchers.Default) { idx.visit(false) }
            waitUntil(what = "four segments in flight") { gets().size >= 4 }
            val started = System.currentTimeMillis()
            reader.close()
            val v = withTimeout(3000) { job.await() }
            assertTrue("it did not wait for the bucket: ${System.currentTimeMillis() - started} ms", System.currentTimeMillis() - started < 2500)
            assertEquals(LibraryIndex.Visit.Closed, v)
        }
        // A reader that is closed asks for nothing at all.
        rig.server.requests.clear()
        assertEquals(LibraryIndex.Visit.Closed, visit(index()))
        assertEquals(0, rig.server.requests.size)
    }

    @Test
    fun offlineTheSavedListIsShownWithItsAgeAndNothingIsAsked() {
        fill(4)
        val first = done(visit(index()))
        link = Link.NONE
        rig.server.requests.clear()
        val v = visit(index()) as LibraryIndex.Visit.Offline
        assertEquals(12, v.saved!!.rows.size)
        assertEquals(first.savedAtMs, v.saved!!.savedAtMs)
        assertEquals(first.health, v.saved!!.health)
        assertEquals((0 until 12).map { first.rows.id(it) }, (0 until 12).map { v.saved!!.rows.id(it) })
        assertEquals("no request of any kind", 0, rig.server.requests.size)
        // No saved list: nothing to show.
        val fresh = LibraryIndex(reader, SegmentCache(File(tmp.newFolder(), SegmentCache.ROOT), reader.stamp) { free })
        assertNull((visit(fresh) as LibraryIndex.Visit.Offline).saved)
        assertNull(runBlocking { fresh.saved() })
    }

    @Test
    fun onMobileDataNothingIsAskedUntilItIsAllowedForTheVisit() {
        fill(4)
        link = Link.METERED
        val none = visit(index()) as LibraryIndex.Visit.NeedsMetered
        assertNull(none.saved)
        assertEquals(0L, none.estimateBytes)
        assertEquals(0, rig.server.requests.size)
        val first = done(visit(index(), allowMetered = true))
        assertEquals(12, first.rows.size)
        rig.server.requests.clear()
        val again = visit(index()) as LibraryIndex.Visit.NeedsMetered
        assertEquals(12, again.saved!!.rows.size)
        assertEquals("about what the visit weighs: what is saved of the list, and one page of the bucket's own listing for its few files", LibraryBucket.segments(rig).values.sumOf { it.size.toLong() } + 300_000L, again.estimateBytes)
        assertEquals(0, rig.server.requests.size)
    }

    @Test
    fun aBucketThatIsAnotherBackupOrANewerFormatGivesNoListAndAsksForNothingMore() {
        fill(3)
        done(visit(index()))
        rig.server.objects["k"] = Stored(CloudRepo.wrapMaster(CloudCode.generate(), rig.master), emptyMap())
        rig.server.requests.clear()
        val other = rig.reader(link = { link })
        try {
            val v = visit(LibraryIndex(other, cache()))
            assertEquals(CloudWhy.WRONG_CODE, (v as LibraryIndex.Visit.Refused).why)
            assertEquals("nothing under x/ was asked for", 0, rig.server.requests.count { it.key.startsWith("x/") || it.key.isEmpty() })
        } finally {
            other.close()
        }
        rig.writeRepo()
        rig.server.objects["repo.json"] = Stored("""{"gcb":3}""".toByteArray(), emptyMap())
        val newer = rig.reader(link = { link })
        try {
            assertEquals(CloudWhy.NEWER_FORMAT, (visit(LibraryIndex(newer, cache())) as LibraryIndex.Visit.Refused).why)
        } finally {
            newer.close()
        }
    }

    @Test
    fun aListThatCannotBeReadKeepsEverythingSavedAndAFailedSegmentIsTheOnlyOneAskedForAgain() {
        fill(6)
        val firstDone = done(visit(index()))
        val before = listedOnDisk()
        fill(2, from = 7)
        // The listing fails after the tries: the saved copies are untouched, and the saved list is what is shown.
        rig.server.inject(2, Fault.Status(503)) { isList(it) }
        val unreachable = visit(index()) as LibraryIndex.Visit.Unreachable
        assertEquals(18, unreachable.saved!!.rows.size)
        assertEquals("a list that is whole as it was, with the age it had", LibraryHealth(), unreachable.saved!!.health)
        assertEquals(firstDone.savedAtMs, unreachable.saved!!.savedAtMs)
        assertEquals(before, listedOnDisk())
        // One segment keeps dropping: the others are saved, and the next visit asks for that one alone.
        val flaky = LibraryKit.name(8)
        var flakyNow = true
        rig.server.inject(100, Fault.Drop) { flakyNow && it.method == "GET" && it.key == "x/$flaky" }
        val second = visit(index()) as LibraryIndex.Visit.Unreachable
        // The one before it in the listing was asked for first and is saved; the list shown is still the last whole one (a segment that never
        // came is not counted as damage).
        assertEquals(18, second.saved!!.rows.size)
        assertEquals(LibraryHealth(), second.saved!!.health)
        assertEquals(firstDone.savedAtMs, second.saved!!.savedAtMs)
        assertTrue(File(root, "x/" + LibraryKit.name(7)).exists())
        assertFalse(File(root, "x/$flaky").exists())
        flakyNow = false
        rig.server.requests.clear()
        assertEquals(24, done(visit(index())).rows.size)
        assertEquals(listOf("x/$flaky"), gets().map { it.key })
    }

    @Test
    fun noSavedListUntilAVisitHasBeenCompleteAndTheListedSegmentsThatCameAreKept() {
        fill(8)
        val idx = index()
        assertNull(runBlocking { idx.saved() })
        var flakyNow = true
        rig.server.inject(100, Fault.Drop) { flakyNow && it.method == "GET" && it.key == "x/" + LibraryKit.name(8) }
        val v = visit(idx) as LibraryIndex.Visit.Unreachable
        assertNull("it never completed: no list to show", v.saved)
        assertNull(runBlocking { idx.saved() })
        assertTrue(listedOnDisk().size >= 7)
        flakyNow = false
        done(visit(idx))
        assertEquals(24, runBlocking { idx.saved() }!!.rows.size)
    }

    @Test
    fun whatIsOnTheDiskIsTheBucketsOwnSealedBytesAndNothingOfAPhotoIsReadableThere() {
        fill(4)
        val rows = done(visit(index()))
        assertEquals(12, rows.rows.size)
        val files = root.walkTopDown().filter { it.isFile }.toList()
        assertTrue(files.isNotEmpty())
        for (f in files.filter { it.parentFile.name == "x" }) assertArrayEquals("${f.length()} bytes as the bucket holds them", LibraryBucket.bytesOf(rig, f.name), f.readBytes())
        for (f in files) {
            val text = String(f.readBytes(), Charsets.ISO_8859_1)
            for (marker in listOf("IMG_", "DCIM", "image/jpeg", "\"seg\"", "\"seq\"", "h256", "\"mod\"")) assertFalse("${f.name} holds $marker", marker in text)
        }
        assertEquals(setOf("x", "list.json", "stamp"), root.listFiles()!!.map { it.name }.toSet())
    }

    @Test
    fun aCopyThatCannotBeKeptOnAFullPhoneIsReadFromMemoryForTheVisit() {
        fill(4)
        free = 0
        val idx = index()
        val v = done(visit(idx))
        assertEquals(12, v.rows.size)
        assertEquals(emptySet<String>(), listedOnDisk())
        assertEquals("the entry is read from the copy held in memory", "IMG_5.jpg", runBlocking { idx.entry(LibraryKit.id(5)) }!!.name)
    }

    @Test
    fun namesAndFoldersAreReadOnDemandAndTheOlderCopiesAreListedNewestFirst() {
        // The same bytes written three times (the file's time changed and it was sent again): one file, two older copies.
        val bytes = LibraryKit.sha("A")
        val a1 = LibraryKit.entry(1, name = "A.jpg", mod = 5, at = 1, sha = bytes, size = 700)
        val a2 = LibraryKit.entry(2, name = "A.jpg", mod = 9, at = 2, sha = bytes, size = 700)
        val a3 = LibraryKit.entry(3, name = "A.jpg", mod = 7, at = 3, sha = bytes, size = 700)
        val b = LibraryKit.entry(4, name = "B.jpg", folder = "Pictures/", taken = 0)
        LibraryBucket.put(rig, LibraryKit.name(1), 1, listOf(a1, b))
        LibraryBucket.put(rig, LibraryKit.name(2), 2, listOf(a2, a3))
        val idx = index()
        assertNull("nothing yet", runBlocking { idx.entry(a2.id) })
        val v = done(visit(idx))
        assertEquals(2, v.rows.size)
        assertEquals(listOf(a2.id, b.id), (0 until 2).map { v.rows.id(it) })
        assertEquals(2, v.rows.olderCount(0))
        assertEquals(4, v.rows.entryCount)
        assertEquals(a2, runBlocking { idx.entry(a2.id) })
        assertEquals(b, runBlocking { idx.entry(b.id) })
        assertEquals(listOf(a3, a1), runBlocking { idx.olderCopies(a2.id) })
        assertEquals(a1, runBlocking { idx.entry(a1.id) })
        assertEquals(emptyList<Any>(), runBlocking { idx.olderCopies(b.id) })
        assertNull(runBlocking { idx.entry(LibraryKit.id(99)) })
        assertNull(runBlocking { idx.entry("nope") })
    }

    @Test
    fun theMarksTheListCarriesAreTheBackupChecksLostIdsTheMissingKeyObjectAndThePrivateFolders() {
        LibraryBucket.put(rig, LibraryKit.name(1), 1, listOf(LibraryKit.entry(1, folder = "Secret/"), LibraryKit.entry(2), LibraryKit.entry(3, name = "IMG_2.jpg", mod = 1, sha = LibraryKit.sha("h2"), size = 1002)))
        rig.server.objects.remove("k")
        val lostIds = setOf(LibraryKit.id(2), LibraryKit.id(3), LibraryKit.id(50))
        val marked = rig.reader(lostIds = lostIds)
        try {
            val v = done(visit(LibraryIndex(marked, cache(), privateFolder = { it == "Secret/" })))
            val rows = v.rows
            assertEquals(2, rows.size)
            assertTrue(rows.isPrivate(rows.indexOf(LibraryKit.id(1))))
            assertFalse(rows.isPrivate(rows.indexOf(LibraryKit.id(2))))
            assertTrue(rows.lost(rows.indexOf(LibraryKit.id(2))))
            assertFalse(rows.lost(rows.indexOf(LibraryKit.id(1))))
            assertEquals("two of the three ids are in the list (one is an older copy)", 2, v.health.lost)
            assertTrue("the next backup writes k again", v.health.keyObjectMissing)
            assertFalse(v.health.damaged)
        } finally {
            marked.close()
        }
    }

    @Test
    fun theRowsOfWhatHasArrivedAreHandedOutAtGrowingIntervalsWithTheirMarksAndTheEndIsTheWholeList() {
        // The first file of every segment is in a folder that is private now, the second is one the backup check found lost: a part of the list marks them as the whole does.
        for (k in 1..48) LibraryBucket.put(rig, LibraryKit.name(k), k, (0 until 3).map { j -> LibraryKit.entry((k - 1) * 3 + j + 1, folder = if (j == 0) "Secret/" else "DCIM/Camera/") })
        rig.server.onRequest = { if (it.method == "GET" && it.key.startsWith("x/")) Thread.sleep(15) }
        val secret = (1..48).map { LibraryKit.id((it - 1) * 3 + 1) }.toSet()
        val lost = (1..48).map { LibraryKit.id((it - 1) * 3 + 2) }.toSet()
        val sizes = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val unmarked = java.util.concurrent.CopyOnWriteArrayList<String>()
        val progressSeen = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val marked = rig.reader(link = { link }, lostIds = lost)
        try {
            val v = done(
                runBlocking {
                    LibraryIndex(marked, cache(), privateFolder = { it == "Secret/" }).visit(
                        false,
                        progress = { d, _ -> progressSeen += d },
                        partial = { rows ->
                            sizes += rows.size
                            for (i in 0 until rows.size) {
                                if (rows.id(i) in secret && !rows.isPrivate(i)) unmarked += "not private"
                                if (rows.id(i) in lost && !rows.lost(i)) unmarked += "not lost"
                            }
                        },
                    )
                },
            )
            assertEquals(144, v.rows.size)
            assertEquals(48, (0 until v.rows.size).count { v.rows.isPrivate(it) })
            assertEquals(48, v.health.lost)
            assertTrue("some partial lists: $sizes", sizes.size in 2..14)
            assertEquals("growing", sizes.sorted(), sizes.toList())
            assertTrue("each is a part of the whole: $sizes", sizes.all { it in 1..144 })
            assertEquals("a part of the list marks what the whole list marks", emptyList<String>(), unmarked.toList())
            assertEquals("what is reported never goes down, and ends at the whole", progressSeen.sorted(), progressSeen.toList())
            assertEquals(48, progressSeen.last())
        } finally {
            marked.close()
        }
    }

    @Test
    fun aCountThatIsReportedOnlyGoesUpWhateverOrderTheLanesFinishIn() {
        val seen = ArrayList<Int>()
        val c = CoreKit.climbing(2) { seen += it }
        for (n in listOf(1, 3, 2, 5, 5, 4, 6)) c(n)
        assertEquals(listOf(3, 5, 6), seen)
    }

    @Test
    fun aSavedListIsTheFreshOneAndAHundredThousandRowsAreUnderSixteenMegabytes() {
        // 100,000 entries in 391 segments (390 of 256 and one of 160), sealed here as a backup run seals them.
        val per = 256
        val total = 100_000
        val count = (total + per - 1) / per
        for (k in 1..count) LibraryBucket.put(rig, LibraryKit.name(k), k, ((k - 1) * per until minOf(total, k * per)).map { LibraryKit.entry(it + 1, taken = 1_600_000_000_000L + it * 1000L) })
        assertEquals(391, count)
        val idx = index()
        val started = System.nanoTime()
        val v = done(visit(idx))
        val seconds = (System.nanoTime() - started) / 1e9
        assertEquals(total, v.rows.size)
        assertEquals(total, v.rows.entryCount)
        assertEquals("one listing page", 1, lists().size)
        assertEquals("one request a segment", count, gets().size)
        assertTrue("the rows weigh ${v.rows.memoryBytes} bytes", v.rows.memoryBytes < 16L * 1024 * 1024)
        assertEquals(LibraryHealth(), v.health)
        // The same list again from the saved segments alone: no request, the same rows.
        rig.server.requests.clear()
        val saved = runBlocking { index().saved() }!!
        assertEquals(0, rig.server.requests.size)
        assertEquals(total, saved.rows.size)
        assertEquals((0 until total step 997).map { v.rows.id(it) }, (0 until total step 997).map { saved.rows.id(it) })
        assertEquals(v.savedAtMs, saved.savedAtMs)
        assertTrue("a whole read of 100,000 took $seconds s", seconds < 120)
    }
}

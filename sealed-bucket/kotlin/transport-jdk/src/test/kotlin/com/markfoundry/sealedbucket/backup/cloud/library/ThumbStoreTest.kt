package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudSeal
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The thumbnails of the library (design section 3.2): opened in memory only, kept sealed as fetched, trimmed, refused when they do not open. */
class ThumbStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val root by lazy { File(tmp.newFolder(), "cache/cloud-thumbs") }
    private var clock = 1_800_000_000_000L
    private var free = 10L * 1024 * 1024 * 1024
    private var link = Link.UNMETERED
    private val reader by lazy { rig.reader(link = { link }) }

    @After
    fun stop() {
        reader.close()
        rig.close()
    }

    private fun store(cap: Long = ThumbStore.CAP_BYTES) = ThumbStore(reader, root, cap, freeBytes = { free }, now = { clock += 1000; clock })

    private fun id(n: Int) = "%064x".format(n)

    /** A JPEG-looking thumbnail of [n] (it starts with the JPEG marker, as every real one does), sealed into the bucket as a backup writes it. */
    private fun putThumb(n: Int, size: Int = 3000): ByteArray {
        val plain = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + Random(n).nextBytes(size) + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        rig.server.objects["t/" + id(n)] = Stored(CloudSeal.seal(rig.master, CloudFormat.KIND_THUMB, CloudKeys.fromHex(id(n))!!, plain), emptyMap())
        return plain
    }

    private fun sealedOf(n: Int) = rig.server.objects.getValue("t/" + id(n)).bytes

    private fun kept(): Map<String, ByteArray> = root.walkTopDown().filter { it.isFile }.associate { it.name to it.readBytes() }

    private fun gets() = rig.server.requests("GET", "t/").size

    private fun jpeg(s: ThumbStore, n: Int, allowMetered: Boolean = false) = runBlocking { s.jpeg(id(n), allowMetered) }

    private fun assertJpeg(plain: ByteArray, result: ThumbResult) {
        assertTrue("$result", result is ThumbResult.Jpeg)
        assertArrayEquals(plain, (result as ThumbResult.Jpeg).bytes)
    }

    @Test
    fun aThumbnailIsOpenedInMemoryAndKeptSealedByteForByteAsFetched() {
        val s = store()
        val plains = (1..5).associateWith { putThumb(it) }
        for ((n, plain) in plains) assertJpeg(plain, jpeg(s, n))
        val files = kept()
        assertEquals(plains.keys.map(::id).toSet(), files.keys)
        for ((n, _) in plains) assertArrayEquals("kept exactly as the bucket holds it", sealedOf(n), files.getValue(id(n)))
        assertTrue("nothing on the disk is a picture", files.values.none { it.size >= 2 && it[0] == 0xFF.toByte() && it[1] == 0xD8.toByte() })
        // A later look, offline even, opens the kept copy and asks nothing.
        val asked = gets()
        link = Link.NONE
        for ((n, plain) in plains) assertJpeg(plain, jpeg(store(), n))
        assertEquals(asked, gets())
    }

    @Test
    fun theKeptCopiesAreTrimmedLeastRecentlyUsedFirstToTheCap() {
        for (n in 1..5) putThumb(n)
        val one = sealedOf(1).size.toLong()
        // Three copies and a half: a trim to 90% of it keeps three.
        val s = store(cap = 3 * one + one / 2)
        jpeg(s, 1)
        jpeg(s, 2)
        jpeg(s, 3)
        jpeg(s, 1) // used again: now the most recent
        jpeg(s, 4)
        assertEquals("the least recently used went", setOf(id(1), id(3), id(4)), kept().keys)
        jpeg(s, 5)
        assertEquals(setOf(id(1), id(4), id(5)), kept().keys)
        // A store with a smaller cap over the same folder trims it at first use.
        jpeg(store(cap = one), 5)
        assertEquals(setOf(id(5)), kept().keys)
    }

    @Test
    fun aTrimLeavesRoomSoTheNextCopiesDeleteNothing() {
        for (n in 1..12) putThumb(n)
        val one = sealedOf(1).size.toLong()
        val s = store(cap = 10 * one)
        for (n in 1..10) jpeg(s, n)
        assertEquals(10, kept().size)
        jpeg(s, 11)
        assertEquals("a trim goes down to 90% of the cap", (3..11).map(::id).toSet(), kept().keys)
        jpeg(s, 12)
        assertEquals("the next copy deletes nothing", (3..12).map(::id).toSet(), kept().keys)
    }

    @Test
    fun aThumbnailThatDoesNotOpenIsDamagedAndNeverKept() {
        val s = store()
        putThumb(1)
        val sealed = sealedOf(1)
        val flipped = sealed.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        rig.server.objects["t/" + id(1)] = Stored(flipped, emptyMap())
        assertEquals(ThumbResult.Damaged, jpeg(s, 1))
        // Another thumbnail's bytes under this name: they are sealed for the other id.
        putThumb(2)
        rig.server.objects["t/" + id(3)] = rig.server.objects.getValue("t/" + id(2))
        assertEquals(ThumbResult.Damaged, jpeg(s, 3))
        // Cut short.
        rig.server.objects["t/" + id(4)] = Stored(sealed.copyOf(sealed.size - 1), emptyMap())
        assertEquals(ThumbResult.Damaged, jpeg(s, 4))
        assertEquals("nothing that did not open was kept", emptySet<String>(), kept().keys)
    }

    @Test
    fun aThumbnailTooBigToBeOursIsDamagedAndNotKept() {
        // Sealed with this phone's key, so it would open: only its size refuses it.
        putThumb(1, size = ThumbStore.MAX_SEALED.toInt())
        assertTrue(sealedOf(1).size > ThumbStore.MAX_SEALED)
        assertEquals(ThumbResult.Damaged, jpeg(store(), 1))
        assertTrue(kept().isEmpty())
        // At the cap itself it is read (and then fails its check, as these bytes are no thumbnail).
        rig.server.objects["t/" + id(2)] = Stored(ByteArray(ThumbStore.MAX_SEALED.toInt()), emptyMap())
        assertEquals(ThumbResult.Damaged, jpeg(store(), 2))
        val plain = putThumb(3, size = 200_000)
        assertJpeg(plain, jpeg(store(), 3))
    }

    @Test
    fun aMissingThumbnailIsNoneForTheRestOfTheVisit() {
        val s = store()
        assertEquals(ThumbResult.None, jpeg(s, 7))
        assertEquals(ThumbResult.None, jpeg(s, 7))
        assertEquals("asked once", 1, gets())
        // An id that is not an id's own form is never used as a file name or sent.
        for (bad in listOf("../" + id(1).drop(3), id(0xabcdef).uppercase(), id(1) + "0", id(1).drop(2), "")) assertEquals(bad, ThumbResult.None, runBlocking { s.jpeg(bad, false) })
        assertEquals(1, gets())
    }

    @Test
    fun aKeptCopyThatNoLongerOpensIsAskedForAgain() {
        val plain = putThumb(1)
        jpeg(store(), 1)
        val file = root.walkTopDown().first { it.isFile }
        file.writeBytes(file.readBytes().also { it[40] = (it[40].toInt() xor 1).toByte() })
        assertJpeg(plain, jpeg(store(), 1))
        assertEquals("fetched again", 2, gets())
        assertArrayEquals(sealedOf(1), file.readBytes())
    }

    @Test
    fun nothingIsFetchedOfflineOrOnMobileDataUnlessAllowed() {
        val plain = putThumb(1)
        val s = store()
        link = Link.NONE
        assertEquals(ThumbResult.Unavailable(OpenWhy.OFFLINE), jpeg(s, 1, allowMetered = true))
        link = Link.METERED
        assertEquals(ThumbResult.Unavailable(OpenWhy.NEEDS_METERED), jpeg(s, 1))
        assertEquals(0, gets())
        assertJpeg(plain, jpeg(s, 1, allowMetered = true))
        assertEquals(1, gets())
    }

    @Test
    fun consentWithdrawnRefusesTheNextThumbnailWithoutARequest() {
        val plain = putThumb(1)
        putThumb(2)
        val s = store()
        jpeg(s, 1)
        rig.consent = false
        val asked = rig.server.requests.size
        assertEquals(ThumbResult.Unavailable(OpenWhy.REFUSED, CloudWhy.NOT_ALLOWED), jpeg(s, 2))
        assertEquals(asked, rig.server.requests.size)
        assertJpeg("a kept copy needs no request", plain, jpeg(s, 1))
    }

    private fun assertJpeg(what: String, plain: ByteArray, result: ThumbResult) {
        assertTrue("$what: $result", result is ThumbResult.Jpeg)
        assertArrayEquals(what, plain, (result as ThumbResult.Jpeg).bytes)
    }

    @Test
    fun leavingTheScreenEndsAFetchInFlightAndEveryLaterOne() {
        putThumb(1)
        putThumb(2)
        rig.server.inject(fault = Fault.Slow(20_000)) { it.key == "t/" + id(1) }
        val s = store()
        val result = runBlocking {
            val pending = async(Dispatchers.Default) { s.jpeg(id(1), false) }
            waitUntil("the thumbnail was asked for") { gets() == 1 }
            reader.close()
            withTimeout(5_000) { pending.await() }
        }
        assertEquals(ThumbResult.Unavailable(OpenWhy.CLOSED), result)
        assertEquals(ThumbResult.Unavailable(OpenWhy.CLOSED), jpeg(s, 2))
        assertEquals(1, gets())
        assertTrue(kept().isEmpty())
    }

    @Test
    fun atMostFourThumbnailsAreAskedForAtOnceAndTwoOnMobileData() {
        val plains = (1..24).associateWith { putThumb(it, size = 500) }
        val inFlight = AtomicInteger()
        val most = AtomicInteger()
        rig.server.onRequest = { seen ->
            if (seen.key.startsWith("t/")) {
                most.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
                Thread.sleep(120)
                inFlight.decrementAndGet()
            }
        }
        val s = store()
        val first = runBlocking { (1..12).map { n -> async(Dispatchers.IO) { s.jpeg(id(n), false) } }.awaitAll() }
        assertTrue(first.all { it is ThumbResult.Jpeg })
        assertTrue("at most four lanes: ${most.get()}", most.get() in 2..ThumbStore.LANES)
        most.set(0)
        link = Link.METERED
        val second = runBlocking { (13..24).map { n -> async(Dispatchers.IO) { s.jpeg(id(n), true) } }.awaitAll() }
        assertEquals((13..24).map { plains.getValue(it).size }, second.map { (it as ThumbResult.Jpeg).bytes.size })
        assertTrue("two on mobile data: ${most.get()}", most.get() in 1..ThumbStore.METERED_LANES)
    }

    @Test
    fun anotherBackupOrANewerFormatSaysSoBeforeAnyThumbnailIsAsked() {
        putThumb(1)
        val cases = listOf<Pair<CloudWhy, () -> Unit>>(
            CloudWhy.WRONG_CODE to { rig.server.objects["k"] = Stored(CloudRepo.wrapMaster(CloudCode.generate(), rig.master), emptyMap()) },
            CloudWhy.NEWER_FORMAT to { rig.server.objects["repo.json"] = Stored("""{"gcb":3}""".toByteArray(), emptyMap()) },
        )
        for ((why, make) in cases) {
            rig.writeRepo()
            make()
            rig.reader(link = { link }).use { other ->
                val s = ThumbStore(other, root, freeBytes = { free })
                assertEquals(ThumbResult.Unavailable(OpenWhy.REFUSED, why), runBlocking { s.jpeg(id(1), false) })
                assertEquals("$why: no thumbnail was asked for", 0, gets())
            }
        }
        rig.writeRepo()
        // A bucket that does not answer the check: Try again, and nothing asked of t/.
        var broken = true
        rig.server.inject(10, Fault.Status(503)) { broken && it.key == "repo.json" }
        val s = store()
        assertEquals(ThumbResult.Unavailable(OpenWhy.UNREACHABLE), jpeg(s, 1))
        assertEquals(0, gets())
        broken = false
        // This phone's backup: the thumbnail comes, and the check is not asked again for the next one.
        val two = putThumb(2)
        assertTrue(jpeg(s, 1) is ThumbResult.Jpeg)
        val checks = rig.server.requests.count { it.key == "repo.json" }
        assertJpeg(two, jpeg(s, 2))
        assertEquals("the check is kept for the session", checks, rig.server.requests.count { it.key == "repo.json" })
    }

    @Test
    fun tilesThatScrolledAwayWhileTheCheckWaitedAskNothing() {
        val held = java.util.concurrent.CountDownLatch(1)
        rig.server.onRequest = { if (it.key == "repo.json") held.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        rig.server.inject(100, Fault.Status(503)) { it.key == "repo.json" }
        val s = store()
        runBlocking {
            val tiles = (1..12).map { n -> async(Dispatchers.IO) { s.jpeg(id(n), false) } }
            waitUntil("the check was asked") { rig.server.requests.any { it.key == "repo.json" } }
            Thread.sleep(300)
            // Scrolled away: every tile is cancelled while the first check hangs.
            tiles.forEach { it.cancel() }
            held.countDown()
            tiles.forEach { runCatching { it.await() } }
        }
        rig.server.onRequest = null
        val checks = rig.server.requests.count { it.key == "repo.json" }
        assertTrue("at most a lane's worth of checks ($checks requests)", checks <= ThumbStore.LANES * CloudReader.INTERACTIVE_TRIES)
        assertEquals(0, gets())
    }

    @Test
    fun nothingNewIsKeptWhenThePhoneIsLowOnSpace() {
        val plain = putThumb(1)
        free = ThumbStore.MIN_FREE_BYTES - 1
        assertJpeg(plain, jpeg(store(), 1))
        assertTrue(kept().isEmpty())
    }

    @Test
    fun theCopiesOfAnotherKeyOrPlaceGoAtFirstUseAndClearRemovesEveryOne() {
        val other = File(root, "0".repeat(32)).also { it.mkdirs() }
        File(other, id(9)).writeBytes(ByteArray(10))
        putThumb(1)
        val s = store()
        jpeg(s, 1)
        assertFalse("another stamp's folder is gone", other.exists())
        assertEquals(setOf(id(1)), kept().keys)
        File(root, reader.stamp + "/" + id(2) + ".7.tmp").writeBytes(ByteArray(5))
        s.clear()
        assertFalse(root.exists())
    }

    @Test
    fun theCapIsAQuarterOfAGigabyte() {
        assertEquals("256 MB as Android counts it", 256_000_000L, ThumbStore.CAP_BYTES)
    }

    @Test
    fun thumbnailsOfTheLastWeekAreTrimmedLastEvenByAProcessThatHasNoListYet() {
        for (n in 1..6) putThumb(n)
        val one = sealedOf(1).size.toLong()
        val cap = 3 * one + one / 2
        val week = setOf(id(1), id(2))
        val dates = { i: String -> if (i in week) clock - CachePolicy.DAY_MS else clock - 400 * CachePolicy.DAY_MS }
        val s = ThumbStore(reader, root, cap, freeBytes = { free }, now = { clock += 1000; clock }, takenOf = dates)
        for (n in 1..4) jpeg(s, n)
        assertEquals("the old one used longest ago went, not the two of the last week", setOf(id(1), id(2), id(4)), kept().keys - ThumbStore.RECENT)
        // Beside them, the dates of the week's copies: ids and numbers only.
        val recent = File(File(root, reader.stamp), ThumbStore.RECENT).readText()
        assertEquals(setOf(id(1), id(2)), recent.lines().filter { it.isNotEmpty() }.map { it.substringBefore(' ') }.toSet())
        assertTrue(recent.lines().filter { it.isNotEmpty() }.all { Regex("[0-9a-f]{64} [0-9]+").matches(it) })
        // The next process, before its list is read: the week's copies still go last.
        val cold = ThumbStore(reader, root, cap, freeBytes = { free }, now = { clock += 1000; clock })
        jpeg(cold, 5)
        assertEquals(setOf(id(1), id(2), id(5)), kept().keys - ThumbStore.RECENT)
        // A week later they are old ones: the least recently used goes, whatever its date, and its date is dropped.
        clock += 8 * CachePolicy.DAY_MS
        val later = ThumbStore(reader, root, cap, freeBytes = { free }, now = { clock += 1000; clock })
        jpeg(later, 6)
        assertEquals(setOf(id(2), id(5), id(6)), kept().keys - ThumbStore.RECENT)
        assertEquals("", File(File(root, reader.stamp), ThumbStore.RECENT).readText())
    }

    @Test
    fun aCopyKeptBeforeItsDateWasKnownLearnsItWhenItIsSeenAgain() {
        for (n in 1..7) putThumb(n)
        val one = sealedOf(1).size.toLong()
        val cap = 3 * one + one / 2
        jpeg(ThumbStore(reader, root, cap, freeBytes = { free }, now = { clock += 1000; clock }), 1)
        // Seen again once the list says it is of the last week: its date is kept beside it from then on.
        val s = ThumbStore(reader, root, cap, freeBytes = { free }, now = { clock += 1000; clock }, takenOf = { if (it == id(1)) clock - CachePolicy.HOUR_MS else 0L })
        jpeg(s, 1)
        // A later process with no list: the copies it adds push out the old ones, not that one.
        val cold = ThumbStore(reader, root, cap, freeBytes = { free }, now = { clock += 1000; clock })
        for (n in 2..7) jpeg(cold, n)
        assertEquals(setOf(id(1), id(6), id(7)), kept().keys - ThumbStore.RECENT)
    }

    @Test
    fun aFileOnThisPhoneIsItsOwnThumbnailWithNoRequest() {
        val bucket = NoBucket(rig)
        val r = bucket.reader(reader.stamp)
        try {
            val s = ThumbStore(r, root, freeBytes = { free }, phone = LocalCopies { "content://media/external/images/media/" + it.take(4) })
            assertEquals("content://media/external/images/media/" + id(5).take(4), runBlocking { s.onPhone(id(5)) })
            for (bad in listOf("../" + id(1).drop(3), id(0xabcdef).uppercase(), id(1) + "0", "")) assertEquals(bad, null, runBlocking { s.onPhone(bad) })
            assertEquals(null, runBlocking { ThumbStore(r, root, freeBytes = { free }).onPhone(id(5)) })
        } finally {
            r.close()
        }
        assertEquals(0, bucket.calls.get())
    }

    @Test
    fun aKeptThumbnailOpensOfflineWithNoRequestAtAll() {
        val plain = putThumb(1)
        putThumb(2)
        assertJpeg(plain, jpeg(store(), 1))
        val bucket = NoBucket(rig)
        for (link in listOf(Link.NONE, Link.METERED)) {
            val r = bucket.reader(reader.stamp) { link }
            try {
                val s = ThumbStore(r, root, freeBytes = { free })
                assertJpeg(plain, runBlocking { s.jpeg(id(1), false) })
                // One not kept says why, and asks nothing either.
                val why = if (link == Link.NONE) OpenWhy.OFFLINE else OpenWhy.NEEDS_METERED
                assertEquals(ThumbResult.Unavailable(why), runBlocking { s.jpeg(id(2), false) })
            } finally {
                r.close()
            }
        }
        assertEquals(0, bucket.calls.get())
    }

    private fun waitUntil(what: String, ms: Long = 5_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) {
            if (System.currentTimeMillis() > end) fail("never happened: $what")
            Thread.sleep(10)
        }
    }
}

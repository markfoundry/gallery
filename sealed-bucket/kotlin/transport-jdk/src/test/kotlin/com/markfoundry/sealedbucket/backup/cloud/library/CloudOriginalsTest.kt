package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import com.markfoundry.sealedbucket.backup.cloud.library.OriginalKit.id
import com.markfoundry.sealedbucket.backup.cloud.library.OriginalKit.seal
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InterruptedIOException
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Opening originals (design section 3.3): a photo whole or not at all, in memory or in a folder of its own that goes on close; a video through a
 * chunk source that reads any position, keeps one window ahead, abandons a window far from a seek, and ends at a damaged chunk; nothing on mobile data
 * without the tap; a 4 GiB video within its cache cap.
 */
class CloudOriginalsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private var link = Link.UNMETERED
    private val reader by lazy { rig.reader(link = { link }) }
    private val openRoot by lazy { File(tmp.newFolder(), "cache/cloud-open") }
    private var free = 50L * 1024 * 1024 * 1024
    private val sizes = HashMap<String, Long>()
    private val c = CloudChunks.CHUNK
    private val handles = ArrayList<VideoHandle>()

    @After
    fun stop() {
        handles.forEach { it.close() }
        reader.close()
        rig.close()
    }

    private fun originals(inMemoryMax: Long = CloudOriginals.IN_MEMORY_MAX) = CloudOriginals(reader, openRoot, { sizes[it] }, { free }, inMemoryMax)

    private fun put(n: Int, plain: ByteArray): String {
        rig.server.objects["o/" + id(n)] = Stored(seal(rig.master, id(n), plain), emptyMap())
        sizes[id(n)] = plain.size.toLong()
        return id(n)
    }

    private fun plain(size: Int, seed: Int = size) = Random(seed).nextBytes(size)

    private fun video(o: CloudOriginals, id: String, allowMetered: Boolean = false) = o.video(id, allowMetered).also { handles += it }

    private fun photo(o: CloudOriginals, id: String, allowMetered: Boolean = false, progress: (Long, Long) -> Unit = { _, _ -> }) = runBlocking { o.photo(id, allowMetered, progress) }

    /** Everything [source] gives from [position] to the end, in reads of at most [step] bytes. */
    private fun readFrom(source: ChunkSource, position: Long, step: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(step)
        var at = position
        while (true) {
            val n = source.read(at, buf, 0, step)
            if (n < 0) break
            assertTrue("a read gives at least a byte", n > 0)
            out.write(buf, 0, n)
            at += n
        }
        return out.toByteArray()
    }

    private fun windowStarts(): List<Long> = rig.server.requests("GET", "o/").mapNotNull { it.headers["range"]?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull() }

    private fun chunkAt(i: Long) = CloudFormat.chunkStart(CloudFormat.KIND_ORIGINAL, i)

    private fun files() = if (openRoot.exists()) openRoot.walkTopDown().filter { it.isFile }.toList() else emptyList()

    private fun waitUntil(what: String, ms: Long = 5_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) {
            if (System.currentTimeMillis() > end) fail("never happened: $what")
            Thread.sleep(10)
        }
    }

    private fun failure(block: () -> Unit): ChunkSourceException? = try {
        block()
        null
    } catch (e: ChunkSourceException) {
        e
    }

    @Test
    fun aFileABackupRunUploadedOpensWholeWithItsProgress() {
        val phone = MemoryPhone()
        val a = phone.add(1, size = 9 * c + 3)
        BackupEngine(rig.target(), MemoryLedger(), phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { 1_800_000_000_000L }.run(listOf(a))
        val id = rig.idOf(a)
        sizes[id] = a.sizeBytes
        val seen = ArrayList<Pair<Long, Long>>()
        val result = photo(originals(), id) { done, total -> seen += done to total }
        assertArrayEquals(phone.content(1), (result as OpenResult.InMemory).bytes)
        assertEquals(0L to a.sizeBytes, seen.first())
        assertEquals(a.sizeBytes to a.sizeBytes, seen.last())
        assertEquals("never back", seen.map { it.first }.sorted(), seen.map { it.first })
        assertEquals("one window per 8 chunks after the head", listOf(0L, chunkAt(0), chunkAt(8)), windowStarts())
        // And as a video.
        assertArrayEquals(phone.content(1), readFrom(video(originals(), id).source.also { assertEquals(a.sizeBytes, it.open()) }, 0, 300_001))
    }

    @Test
    fun everySizeAroundAChunkBoundaryOpensAsAPhotoAndPlaysAsAVideo() {
        for ((k, size) in listOf(0, 1, c - 1, c, c + 1, 4 * c - 1, 4 * c, 4 * c + 1, 9 * c + 7).withIndex()) {
            val p = plain(size)
            val id = put(k, p)
            assertArrayEquals("photo of $size", p, (photo(originals(), id) as OpenResult.InMemory).bytes)
            val source = video(originals(), id).source
            assertEquals(size.toLong(), source.open())
            assertArrayEquals("video of $size", p, readFrom(source, 0, 300_001))
            assertEquals(-1, source.read(size.toLong(), ByteArray(4), 0, 4))
        }
    }

    @Test
    fun aVideoReadsTheRightBytesAtAnyPosition() {
        val p = plain(3 * c + 17)
        val source = video(originals(), put(1, p)).source
        source.open()
        val positions = listOf(0L, 1, c - 2L, c - 1L, c.toLong(), c + 1L, 2L * c, 3L * c - 1, 3L * c, 3L * c + 16) + List(60) { Random(it).nextLong(p.size.toLong()) }
        val buf = ByteArray(5000)
        for (at in positions) {
            val n = source.read(at, buf, 7, 4000)
            assertTrue("at $at", n in 1..4000)
            assertArrayEquals("at $at", p.copyOfRange(at.toInt(), at.toInt() + n), buf.copyOfRange(7, 7 + n))
            assertTrue("a read never crosses into the next chunk", (at % c) + n <= c)
        }
        assertEquals(0, source.read(5, buf, 0, 0))
        assertEquals(-1, source.read(p.size.toLong(), buf, 0, 10))
    }

    @Test
    fun aBigPhotoGoesToAFolderOfItsOwnThatItsCloseRemoves() {
        val p = plain(3 * c + 9)
        val id = put(1, p)
        val result = photo(originals(inMemoryMax = 2L * c), id) as OpenResult.InCache
        assertArrayEquals(p, result.file.readBytes())
        assertEquals(openRoot, result.file.parentFile.parentFile)
        result.close()
        assertEquals(emptyList<File>(), files())
        free = ChunkCache.RESERVE_BYTES + p.size - 1
        assertEquals(OpenResult.Failed(OpenWhy.NO_ROOM, needBytes = 1), photo(originals(inMemoryMax = 2L * c), id))
    }

    @Test
    fun aPhotoThatFailsOrIsCancelledLeavesNothingBehind() {
        val p = plain(10 * c)
        val sealed = seal(rig.master, id(1), p)
        val at = chunkAt(9).toInt() + 5
        rig.server.objects["o/" + id(1)] = Stored(sealed.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }, emptyMap())
        sizes[id(1)] = p.size.toLong()
        assertEquals(OpenResult.Failed(OpenWhy.DAMAGED), photo(originals(inMemoryMax = 2L * c), id(1)))
        assertEquals("not even the part that opened", emptyList<File>(), files())
        assertEquals(OpenResult.Failed(OpenWhy.DAMAGED), photo(originals(), id(1)))
        // Cancelled while its second window is on the way.
        rig.server.objects["o/" + id(1)] = Stored(sealed, emptyMap())
        rig.server.requests.clear()
        rig.server.inject(fault = Fault.Slow(1_500)) { it.headers["range"]?.startsWith("bytes=${chunkAt(8)}-") == true }
        runBlocking {
            val job = async(Dispatchers.Default) { originals(inMemoryMax = 2L * c).photo(id(1), false) { _, _ -> } }
            waitUntil("the second window was asked for") { chunkAt(8) in windowStarts() }
            job.cancelAndJoin()
        }
        assertEquals(emptyList<File>(), files())
    }

    @Test
    fun nothingOpensThatIsMissingOrUnlistedNorOfflineNorOnMobileDataWithoutTheTap() {
        val p = plain(c + 1)
        val id = put(1, p)
        assertEquals(OpenResult.Failed(OpenWhy.MISSING), photo(originals(), id(2)))
        sizes[id(3)] = 100
        assertEquals("listed and not in the bucket", OpenResult.Failed(OpenWhy.MISSING), photo(originals(), id(3)))
        val asked = rig.server.requests.size
        link = Link.NONE
        assertEquals(OpenResult.Failed(OpenWhy.OFFLINE), photo(originals(), id, allowMetered = true))
        link = Link.METERED
        assertEquals(OpenResult.Failed(OpenWhy.NEEDS_METERED), photo(originals(), id))
        assertEquals(OpenWhy.NEEDS_METERED, failure { video(originals(), id).source.open() }?.why)
        assertEquals("nothing was asked", asked, rig.server.requests.size)
        assertArrayEquals(p, (photo(originals(), id, allowMetered = true) as OpenResult.InMemory).bytes)
        assertEquals(p.size.toLong(), video(originals(), id, allowMetered = true).source.open())
        link = Link.UNMETERED
        rig.consent = false
        assertEquals(OpenResult.Failed(OpenWhy.REFUSED, CloudWhy.NOT_ALLOWED), photo(originals(), id))
        rig.consent = true
        reader.close()
        assertEquals(OpenResult.Failed(OpenWhy.CLOSED), photo(originals(), id))
        assertEquals(OpenWhy.CLOSED, failure { video(originals(), id).source.open() }?.why)
    }

    @Test
    fun aPhotoOpenedOnWiFiStopsAtTheNextWindowWhenThePhoneMovesToMobileDataOrLosesTheNetwork() {
        val p = plain(10 * c)
        val id = put(1, p)
        for ((to, why) in listOf(Link.METERED to OpenWhy.NEEDS_METERED, Link.NONE to OpenWhy.OFFLINE)) {
            link = Link.UNMETERED
            rig.server.requests.clear()
            val result = photo(originals(), id) { done, _ -> if (done > 0) link = to }
            assertEquals(OpenResult.Failed(why), result)
            assertEquals("the head and the first window only", listOf(0L, chunkAt(0)), windowStarts())
        }
        // With the file's own tap, mobile data goes on.
        link = Link.UNMETERED
        assertArrayEquals(p, (photo(originals(), id, allowMetered = true) { done, _ -> if (done > 0) link = Link.METERED } as OpenResult.InMemory).bytes)
    }

    @Test
    fun aVideoOpenedOnWiFiAsksForNoWindowOverMobileDataAfterASwitch() {
        val p = plain(16 * c)
        val source = video(originals(), put(1, p)).source
        source.open()
        assertEquals(10, source.read(0, ByteArray(10), 0, 10))
        waitUntil("the window ahead came") { chunkAt(4) in windowStarts() && CoreKit.fetchIdle(source) }
        link = Link.METERED
        // What came already plays; the next read asks for nothing ahead, and a window not here is refused with its reason.
        assertEquals(10, source.read(4L * c, ByteArray(10), 0, 10))
        assertEquals(OpenWhy.NEEDS_METERED, failure { source.read(12L * c, ByteArray(10), 0, 10) }?.why)
        link = Link.NONE
        assertEquals(OpenWhy.OFFLINE, failure { source.read(9L * c, ByteArray(10), 0, 10) }?.why)
        Thread.sleep(300)
        assertEquals("nothing was asked after the switch", listOf(0L, chunkAt(0), chunkAt(4)), windowStarts())
        link = Link.UNMETERED
        val buf = ByteArray(10)
        assertEquals(10, source.read(12L * c, buf, 0, 10))
        assertArrayEquals(p.copyOfRange(12 * c, 12 * c + 10), buf)
    }

    @Test
    fun aServerThatIgnoresRangeOpensNothing() {
        val id = put(1, plain(2 * c))
        rig.server.ignoresRange = true
        assertEquals(OpenResult.Failed(OpenWhy.BAD_ANSWERS), photo(originals(), id))
        assertEquals(OpenWhy.BAD_ANSWERS, failure { video(originals(), id).source.open() }?.why)
    }

    @Test
    fun aVideoKeepsOneWindowAheadOfWhatWasRead() {
        val p = plain(12 * c)
        val source = video(originals(), put(1, p)).source
        source.open()
        // The window ahead takes a while: reads of what is here meanwhile do not ask for it again.
        rig.server.inject(fault = Fault.Slow(600)) { it.headers["range"]?.startsWith("bytes=${chunkAt(4)}-") == true }
        source.read(0, ByteArray(10), 0, 10)
        waitUntil("the next window was asked for") { chunkAt(4) in windowStarts() }
        for (i in 1..3) assertEquals(10, source.read(i.toLong() * c, ByteArray(10), 0, 10))
        Thread.sleep(800)
        assertEquals("one window ahead, not two", listOf(0L, chunkAt(0), chunkAt(4)), windowStarts())
        val buf = ByteArray(10)
        assertEquals(10, source.read(4L * c + 3, buf, 0, 10))
        assertArrayEquals(p.copyOfRange(4 * c + 3, 4 * c + 13), buf)
        waitUntil("and the one after") { chunkAt(8) in windowStarts() }
        assertEquals("chunks read from the cache asked nothing more", listOf(0L, chunkAt(0), chunkAt(4), chunkAt(8)), windowStarts())
    }

    @Test
    fun aSeekFarFromTheWindowInFlightAbandonsItAndPlaysOnAtOnce() {
        val p = plain(16 * c)
        val source = video(originals(), put(1, p)).source
        source.open()
        rig.server.inject(fault = Fault.Slow(20_000)) { it.headers["range"]?.startsWith("bytes=${chunkAt(4)}-") == true }
        source.read(0, ByteArray(10), 0, 10)
        waitUntil("the window ahead is on its slow way") { chunkAt(4) in windowStarts() }
        val start = System.currentTimeMillis()
        val buf = ByteArray(100)
        assertEquals(100, source.read(12L * c + 5, buf, 0, 100))
        assertTrue("not held up by the abandoned window: ${System.currentTimeMillis() - start} ms", System.currentTimeMillis() - start < 5_000)
        assertArrayEquals(p.copyOfRange(12 * c + 5, 12 * c + 105), buf)
        // Back to the abandoned part: asked again, on a new connection.
        assertEquals(100, source.read(5L * c, buf, 0, 100))
        assertArrayEquals(p.copyOfRange(5 * c, 5 * c + 100), buf)
        assertTrue(windowStarts().count { it == chunkAt(4) || it == chunkAt(5) } >= 2)
    }

    @Test
    fun aFarSeekIsNotHeldUpByAnAbandonedWindowThatWaitsToBeAskedForAgain() {
        // A client that really waits between two tries: the bucket asks for 30 seconds before the window ahead is asked for again.
        val waiting = rig.reader(sleep = { Thread.sleep(it) })
        try {
            val p = plain(16 * c)
            val source = video(CloudOriginals(waiting, openRoot, { sizes[it] }, { free }), put(1, p)).source
            source.open()
            rig.server.inject(fault = Fault.Status(503, "SlowDown", headers = mapOf("Retry-After" to "30"))) { it.headers["range"]?.startsWith("bytes=${chunkAt(4)}-") == true }
            source.read(0, ByteArray(10), 0, 10)
            waitUntil("the window ahead was refused and waits to be asked for again") { chunkAt(4) in windowStarts() }
            Thread.sleep(200)
            val start = System.currentTimeMillis()
            val buf = ByteArray(100)
            assertEquals(100, source.read(12L * c + 5, buf, 0, 100))
            assertTrue("not held up by the abandoned window's wait: ${System.currentTimeMillis() - start} ms", System.currentTimeMillis() - start < 5_000)
            assertArrayEquals(p.copyOfRange(12 * c + 5, 12 * c + 105), buf)
        } finally {
            waiting.close()
        }
    }

    @Test
    fun aWaitForAWindowEndsWhenThePlayersThreadIsInterrupted() {
        val source = video(originals(), put(1, plain(4 * c))).source
        source.open()
        rig.server.inject(fault = Fault.Slow(20_000)) { it.headers["range"]?.startsWith("bytes=${chunkAt(0)}-") == true }
        val failure = AtomicReference<Throwable?>()
        val thread = Thread { failure.set(runCatching { source.read(0, ByteArray(10), 0, 10) }.exceptionOrNull()) }.also { it.isDaemon = true; it.start() }
        waitUntil("the window was asked for") { chunkAt(0) in windowStarts() }
        thread.interrupt()
        thread.join(3_000)
        assertFalse(thread.isAlive)
        assertTrue("${failure.get()}", failure.get() is InterruptedIOException && failure.get() !is ChunkSourceException)
    }

    @Test
    fun closingAVideoEndsItsFetchAndLetsGoOfItsChunks() {
        val p = plain(12 * c)
        val handle = video(originals(), put(1, p))
        handle.source.open()
        rig.server.inject(fault = Fault.Slow(20_000)) { it.headers["range"]?.startsWith("bytes=${chunkAt(4)}-") == true }
        handle.source.read(0, ByteArray(10), 0, 10)
        waitUntil("the window ahead is on its slow way") { chunkAt(4) in windowStarts() }
        val source = handle.source
        assertTrue("chunks are held while it plays", CoreKit.memoryBytes(source) > 0)
        assertEquals("in memory only: a video's decrypted chunks never touch the disk", emptyList<File>(), files())
        val start = System.currentTimeMillis()
        handle.close()
        assertTrue(System.currentTimeMillis() - start < 2_000)
        waitUntil("the window in flight ended with the video", ms = 3_000) { CoreKit.fetchIdle(source) }
        assertEquals("the chunks are let go", 0L, CoreKit.memoryBytes(source))
        assertEquals(OpenWhy.CLOSED, failure { handle.source.read(0, ByteArray(10), 0, 10) }?.why)
        assertEquals(OpenWhy.CLOSED, failure { handle.source.open() }?.why)
    }

    @Test
    fun aDamagedChunkEndsPlaybackThereAndWhatCameBeforeStillPlays() {
        val p = plain(8 * c)
        val sealed = seal(rig.master, id(1), p)
        val at = chunkAt(5).toInt() + 9
        rig.server.objects["o/" + id(1)] = Stored(sealed.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }, emptyMap())
        sizes[id(1)] = p.size.toLong()
        val source = video(originals(), id(1)).source
        source.open()
        // The window that holds the damaged chunk (4 to 7) is still on its way when chunk 4 is read: its good first chunk plays all the same.
        rig.server.inject(fault = Fault.Slow(2_000)) { it.headers["range"]?.startsWith("bytes=${chunkAt(4)}-") == true }
        val buf = ByteArray(10)
        assertEquals(10, source.read(0, buf, 0, 10))
        assertArrayEquals(p.copyOf(10), buf)
        waitUntil("the window that holds the damaged chunk is on its way") { chunkAt(4) in windowStarts() }
        assertEquals(10, source.read(4L * c, buf, 0, 10))
        assertArrayEquals(p.copyOfRange(4 * c, 4 * c + 10), buf)
        assertEquals(OpenWhy.DAMAGED, failure { source.read(5L * c + 1, ByteArray(10), 0, 10) }?.why)
        assertEquals("what played stays readable", 10, source.read(2L * c, ByteArray(10), 0, 10))
    }

    @Test
    fun anObjectCutShortAfterItWasOpenedIsDamagedNotUnreachable() {
        val p = plain(8 * c)
        val sealed = seal(rig.master, id(1), p)
        rig.server.objects["o/" + id(1)] = Stored(sealed, emptyMap())
        sizes[id(1)] = p.size.toLong()
        val source = video(originals(), id(1)).source
        source.open()
        // Replaced by its first chunk alone: a window past its end is answered 416.
        rig.server.objects["o/" + id(1)] = Stored(sealed.copyOf(chunkAt(1).toInt()), emptyMap())
        assertEquals(OpenWhy.DAMAGED, failure { source.read(6L * c, ByteArray(10), 0, 10) }?.why)
    }

    @Test
    fun aPhoneThatCannotKeepWhatIsOpenedSaysNoRoomNotTryAgain() {
        val id = put(1, plain(3 * c))
        // A file where the folder should be (after the start sweep, which would clear it): nothing can be made under it, as on a full or failing storage.
        ChunkCache.sweepOnce(openRoot)
        openRoot.parentFile!!.mkdirs()
        openRoot.writeBytes(ByteArray(1))
        val photo = photo(originals(inMemoryMax = c.toLong()), id) as OpenResult.Failed
        assertEquals(OpenWhy.NO_ROOM, photo.why)
        assertTrue(photo.needBytes > 0)
        // A video needs no room on the phone: it plays from memory.
        val source = video(originals(), id).source
        source.open()
        assertEquals(10, source.read(0, ByteArray(10), 0, 10))
    }

    @Test
    fun aVideoPlaysWithNoFreeSpaceAtAllAndNothingOfItTouchesTheDisk() {
        val p = plain(9 * c + 5)
        val id = put(1, p)
        free = 0
        val source = video(originals(), id).source
        assertEquals(p.size.toLong(), source.open())
        assertArrayEquals(p, readFrom(source, 0, 250_001))
        assertEquals(emptyList<File>(), files())
    }

    @Test
    fun anotherBackupOrANewerFormatSaysSoBeforeAnyOriginalIsAsked() {
        val id = put(1, plain(3 * c))
        val cases = listOf<Pair<CloudWhy, () -> Unit>>(
            CloudWhy.WRONG_CODE to { rig.server.objects["k"] = Stored(CloudRepo.wrapMaster(CloudCode.generate(), rig.master), emptyMap()) },
            CloudWhy.NEWER_FORMAT to { rig.server.objects["repo.json"] = Stored("""{"gcb":3}""".toByteArray(), emptyMap()) },
        )
        for ((why, make) in cases) {
            rig.writeRepo()
            make()
            rig.reader(link = { link }).use { other ->
                val o = CloudOriginals(other, openRoot, { sizes[it] }, { free })
                assertEquals(OpenResult.Failed(OpenWhy.REFUSED, why), photo(o, id))
                val e = failure { video(o, id).source.open() }
                assertEquals(why, e?.refused)
                assertEquals(OpenWhy.REFUSED, e?.why)
                assertEquals("$why: no original was asked for", 0, rig.server.requests("GET", "o/").size)
            }
        }
        rig.writeRepo()
        assertTrue(photo(originals(), id) is OpenResult.InMemory)
    }

    @Test
    fun aVideoClosedWhileTheCheckIsAskedDoesNotWaitForIt() {
        val id = put(1, plain(3 * c))
        rig.server.inject(fault = Fault.Slow(3_000)) { it.key == "repo.json" }
        val source = video(originals(), id).source
        val opening = Thread { failure { source.open() } }.apply { start() }
        waitUntil("the check was asked") { rig.server.requests.any { it.key == "repo.json" } }
        val started = System.currentTimeMillis()
        handles.removeAt(0).close()
        assertTrue("the close waited ${System.currentTimeMillis() - started} ms", System.currentTimeMillis() - started < 1_000)
        opening.join(10_000)
        assertEquals("nothing of the video was asked for", 0, rig.server.requests("GET", "o/").size)
    }

    @Test
    fun aVideosAddressNamesNoObject() {
        val id = put(1, plain(10))
        val a = video(originals(), id)
        val b = video(originals(), id)
        assertTrue(a.uri.startsWith("cloudvid://"))
        assertFalse(a.uri.contains(id) || a.uri.contains(id.take(16)))
        assertNotEquals(a.uri, b.uri)
    }

    @Test
    fun aFourGibibyteVideoPlaysAtAnyPartWithinTheMemoryItMayHold() {
        val big = SyntheticOriginal(rig.master, id(9), 4L * 1024 * 1024 * 1024 + 123)
        sizes[id(9)] = big.size
        val o = CloudOriginals(reader, openRoot, { sizes[it] }, { free }, fetchOf = { _, _ -> big })
        val source = video(o, id(9)).source
        assertEquals(big.size, source.open())
        fun expected(at: Long, n: Int): ByteArray {
            val i = at / c
            val within = (at - i * c).toInt()
            return big.plain(i).copyOfRange(within, within + n)
        }
        val buf = ByteArray(64)
        for (at in listOf(0L, (1L shl 31) - 3, 1L shl 31, (1L shl 32) + 50, 3L * (1L shl 30) + 7, big.size - 10, big.size - 1, 5L)) {
            val n = source.read(at, buf, 0, 64)
            assertTrue("at $at", n > 0)
            assertArrayEquals("at $at", expected(at, n), buf.copyOf(n))
            assertTrue("within the memory it may hold at $at: ${CoreKit.memoryBytes(source)}", CoreKit.memoryBytes(source) <= CloudOriginals.MEMORY_CHUNKS.toLong() * c)
        }
        assertEquals(3, source.read((1L shl 31) - 3, buf, 0, 64))
        assertEquals(-1, source.read(big.size, buf, 0, 64))
    }
}

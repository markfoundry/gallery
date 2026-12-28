package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.backup.cloud.CloudFormat
import com.markfoundry.gallery.backup.cloud.CloudRig
import com.markfoundry.gallery.backup.cloud.library.CloudChunksTest.Companion.id
import com.markfoundry.gallery.backup.cloud.library.CloudChunksTest.Companion.seal
import com.markfoundry.gallery.net.FakeS3Server.Stored
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Saved copies of originals (docs/CLOUD_BACKUP.md section 13.9): what was opened once opens again from the phone's sealed copy, **offline and with no
 * request at all** (a bucket that fails the test on any call), every kept chunk is checked again by its tag, only the runs not kept are fetched, and an
 * object the bucket made again under a new salt is read again, never called damaged.
 */
class SavedCopiesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private var link = Link.UNMETERED
    private val reader by lazy { rig.reader(link = { link }) }
    private val openRoot by lazy { File(tmp.newFolder(), "cache/cloud-open") }
    private val storeRoot by lazy { File(tmp.newFolder(), "cache/cloud-media") }
    private var free = 50L * 1024 * 1024 * 1024
    private var cap = 2L * 1024 * 1024 * 1024
    private var clock = 1_800_000_000_000L
    private val store by lazy { SealedStore(storeRoot, reader.stamp, { cap }, { free }, { clock }) }
    private val sizes = HashMap<String, Long>()
    private val c = CloudChunks.CHUNK
    private val handles = ArrayList<VideoHandle>()
    private val readers = ArrayList<CloudReader>()

    @After
    fun stop() {
        handles.forEach { it.close() }
        readers.forEach { it.close() }
        reader.close()
        rig.close()
    }

    private val bucket by lazy { NoBucket(rig) }

    /** A session whose every request fails the test: what it opens comes from the phone alone. Offline unless [link] says otherwise. */
    private fun noBucket(link: () -> Link = { Link.NONE }): CloudReader = bucket.reader(reader.stamp, link).also { readers += it }

    private fun originals(r: CloudReader = reader, s: SealedStore? = store, inMemoryMax: Long = CloudOriginals.IN_MEMORY_MAX) = CloudOriginals(r, openRoot, { sizes[it] }, { free }, inMemoryMax, store = s)

    /** A store over the same folder for [r], as the next process makes it (the stamp is the session's). */
    private fun storeFor(r: CloudReader) = SealedStore(storeRoot, r.stamp, { cap }, { free }, { clock })

    private fun put(n: Int, plain: ByteArray): String {
        rig.server.objects["o/" + id(n)] = Stored(seal(rig.master, id(n), plain), emptyMap())
        sizes[id(n)] = plain.size.toLong()
        return id(n)
    }

    private fun plain(size: Int, seed: Int = size) = Random(seed).nextBytes(size)

    private fun photo(o: CloudOriginals, id: String, allowMetered: Boolean = false) = runBlocking { o.photo(id, allowMetered) { _, _ -> } }

    private fun bytesOf(result: OpenResult): ByteArray = (result as? OpenResult.InMemory)?.bytes ?: fail("not opened: $result") as Nothing

    private fun video(o: CloudOriginals, id: String, allowMetered: Boolean = false) = o.video(id, allowMetered).also { handles += it }

    private fun gets() = rig.server.requests("GET", "o/")

    private fun ranges() = gets().map { it.headers["range"]!!.removePrefix("bytes=") }

    private fun chunkAt(i: Long) = CloudFormat.chunkStart(CloudFormat.KIND_ORIGINAL, i)

    private fun range(first: Long, lastInclusive: Long, objectLength: Long) = "${chunkAt(first)}-${minOf(objectLength, chunkAt(lastInclusive) + c + CloudFormat.TAG) - 1}"

    private fun failure(block: () -> Unit): ChunkSourceException? = try {
        block()
        null
    } catch (e: ChunkSourceException) {
        e
    }

    private fun readAll(source: ChunkSource, from: Long, to: Long, step: Int = 200_001): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(step)
        var at = from
        while (at < to) {
            val n = source.read(at, buf, 0, minOf(step.toLong(), to - at).toInt())
            assertTrue(n > 0)
            out.write(buf, 0, n)
            at += n
        }
        return out.toByteArray()
    }

    private fun waitUntil(what: String, ms: Long = 5_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) {
            if (System.currentTimeMillis() > end) fail("never happened: $what")
            Thread.sleep(10)
        }
    }

    private fun dataFile(idHex: String) = File(File(storeRoot, reader.stamp), idHex)

    @Test
    fun aPhotoOpenedOnceOpensAgainOfflineFromThePhoneWithNoRequestAtAll() {
        val p = plain(9 * c + 3)
        val id = put(1, p)
        assertArrayEquals(p, bytesOf(photo(originals(), id)))
        val asked = rig.server.requests.size
        // Kept as the bucket holds it: sealed, byte for byte at the same offsets, never the plain bytes.
        val sealed = rig.server.objects.getValue("o/$id").bytes
        assertArrayEquals(sealed, dataFile(id).readBytes())
        // Offline, a new session whose every request would fail the test: the photo opens, and neither repo.json, k nor the object is asked.
        val offline = noBucket()
        assertArrayEquals(p, bytesOf(photo(originals(offline, storeFor(offline)), id)))
        // Mobile data without the tap, too: nothing is downloaded, so there is nothing to ask for.
        val metered = noBucket { Link.METERED }
        assertArrayEquals(p, bytesOf(photo(originals(metered, storeFor(metered)), id)))
        assertEquals(0, bucket.calls.get())
        assertEquals("the session that kept it asked nothing more either", asked, rig.server.requests.size)
        // A big one, through its own file.
        val q = plain(5 * c + 1, seed = 2)
        val big = put(2, q)
        (photo(originals(inMemoryMax = c.toLong()), big) as OpenResult.InCache).use { assertArrayEquals(q, it.file.readBytes()) }
        (photo(originals(offline, storeFor(offline), inMemoryMax = c.toLong()), big) as OpenResult.InCache).use { assertArrayEquals(q, it.file.readBytes()) }
        assertEquals(0, bucket.calls.get())
    }

    @Test
    fun aVideoPlaysWhatWasKeptOfflineWithNoRequestAndSaysAPartThatWasNotKeptNeedsAConnectionAtOnce() {
        val p = plain(12 * c + 77)
        val id = put(1, p)
        val first = video(originals(), id)
        assertEquals(p.size.toLong(), first.source.open())
        // Half of it watched: chunks 0 to 5 (and the window ahead of them) are kept.
        assertArrayEquals(p.copyOf(6 * c), readAll(first.source, 0, 6L * c))
        waitUntil("the window ahead came") { (first.source as CloudOriginals.VideoSource).fetchIdle() }
        first.close()
        val kept = (0L until 13).filter { store.has(id, it) }
        assertTrue("$kept", kept.containsAll((0L until 6).toList()))
        val offline = noBucket()
        val again = video(originals(offline), id)
        assertEquals(p.size.toLong(), again.source.open())
        assertArrayEquals("the part watched plays offline", p.copyOf(6 * c), readAll(again.source, 0, 6L * c))
        // A seek into a part that was never kept: the reason at once, never a wait, never a crash.
        val missing = (0L until 13).first { it !in kept }
        val started = System.currentTimeMillis()
        assertEquals(OpenWhy.OFFLINE, failure { again.source.read(missing * c + 5, ByteArray(10), 0, 10) }?.why)
        assertTrue(System.currentTimeMillis() - started < 1_000)
        // And back into the kept part: it still plays.
        val buf = ByteArray(10)
        assertEquals(10, again.source.read(2L * c + 9, buf, 0, 10))
        assertArrayEquals(p.copyOfRange(2 * c + 9, 2 * c + 19), buf)
        // On mobile data without the tap: the same, with its own reason.
        val metered = noBucket { Link.METERED }
        val third = video(originals(metered), id)
        assertEquals(p.size.toLong(), third.source.open())
        assertEquals(10, third.source.read(c + 1L, buf, 0, 10))
        assertEquals(OpenWhy.NEEDS_METERED, failure { third.source.read(missing * c, ByteArray(10), 0, 10) }?.why)
        assertEquals(0, bucket.calls.get())
        // Online, what is kept still asks nothing: neither the part read nor the window ahead of it.
        rig.server.requests.clear()
        val online = video(originals(), id)
        assertEquals(p.size.toLong(), online.source.open())
        assertArrayEquals(p.copyOf(5 * c), readAll(online.source, 0, 5L * c))
        Thread.sleep(200)
        assertEquals(emptyList<String>(), ranges())
        // The decrypted chunks are in memory only: nothing of the video was ever written to cache/cloud-open.
        assertFalse(openRoot.exists() && openRoot.walkTopDown().any { it.isFile })
    }

    @Test
    fun onlyTheRunsOfChunksNotKeptAreFetchedAndTheHeadNotAtAll() {
        val p = plain(10 * c - 4)
        val id = put(1, p)
        val length = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, p.size.toLong())
        // A video that read chunks 0, 1 and 4 only.
        val v = video(originals(), id)
        v.source.open()
        for (i in listOf(0L, 1L, 4L)) {
            rig.server.requests.clear()
            assertEquals(1, v.source.read(i * c, ByteArray(1), 0, 1))
        }
        waitUntil("idle") { (v.source as CloudOriginals.VideoSource).fetchIdle() }
        v.close()
        for (i in 0L until 10) if (i !in listOf(0L, 1L, 4L)) store.dropChunk(id, i)
        assertEquals(listOf(0L, 1L, 4L), (0L until 10).filter { store.has(id, it) })
        rig.server.requests.clear()
        assertArrayEquals(p, bytesOf(photo(originals(), id)))
        assertEquals("the runs 2-3 and 5-7 and 8-9, no head", listOf(range(2, 3, length), range(5, 7, length), range(8, 9, length)), ranges())
        assertEquals("all of it is kept now", (0L until 10).toList(), (0L until 10).filter { store.has(id, it) })
        rig.server.requests.clear()
        assertArrayEquals(p, bytesOf(photo(originals(), id)))
        assertEquals(emptyList<String>(), ranges())
    }

    @Test
    fun aKeptChunkChangedOrMovedOnThePhoneIsAMissAndOnlyItIsFetchedAgain() {
        val p = plain(5 * c + 10)
        val id = put(1, p)
        assertArrayEquals(p, bytesOf(photo(originals(), id)))
        val length = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, p.size.toLong())
        val sealed = rig.server.objects.getValue("o/$id").bytes
        for (k in 0L until 6) {
            // One byte of kept chunk k changed.
            RandomAccessFile(dataFile(id), "rw").use { f ->
                f.seek(chunkAt(k) + 17)
                val b = f.read()
                f.seek(chunkAt(k) + 17)
                f.write(b xor 0x20)
            }
            rig.server.requests.clear()
            assertArrayEquals("chunk $k changed", p, bytesOf(photo(originals(), id)))
            assertEquals("chunk $k changed", listOf(range(k, k, length)), ranges())
            assertArrayEquals("kept again as the bucket has it", sealed, dataFile(id).readBytes())
        }
        // Chunk 1's bytes where chunk 2's are (both whole chunks): its counter does not match, so chunk 2 is fetched again.
        RandomAccessFile(dataFile(id), "rw").use { f ->
            val one = ByteArray(c + CloudFormat.TAG)
            f.seek(chunkAt(1))
            f.readFully(one)
            f.seek(chunkAt(2))
            f.write(one)
        }
        rig.server.requests.clear()
        assertArrayEquals(p, bytesOf(photo(originals(), id)))
        assertEquals(listOf(range(2, 2, length)), ranges())
        // The file cut inside its last chunk (Android took space back): that chunk is a miss, and only it is fetched again.
        RandomAccessFile(dataFile(id), "rw").use { f -> f.setLength(chunkAt(5) + 3) }
        rig.server.requests.clear()
        assertArrayEquals(p, bytesOf(photo(originals(), id)))
        assertEquals(listOf(range(5, 5, length)), ranges())
        // The kept head changed: it does not open, so everything kept of it goes and the whole object is read again.
        RandomAccessFile(dataFile(id), "rw").use { f ->
            f.seek(CloudFormat.HEADER + 40L)
            val b = f.read()
            f.seek(CloudFormat.HEADER + 40L)
            f.write(b xor 1)
        }
        rig.server.requests.clear()
        assertArrayEquals(p, bytesOf(photo(originals(), id)))
        assertEquals(listOf("0-${CloudChunks.HEAD - 1}", range(0, 5, length)), ranges())
    }

    @Test
    fun anObjectTheBucketMadeAgainUnderANewSaltIsReadAgainNotCalledDamaged() {
        val p = plain(6 * c + 1)
        val id = put(1, p)
        // Half of it kept, as a video watched halfway leaves it.
        val v = video(originals(), id)
        v.source.open()
        assertArrayEquals(p.copyOf(2 * c), readAll(v.source, 0, 2L * c))
        waitUntil("idle") { (v.source as CloudOriginals.VideoSource).fetchIdle() }
        v.close()
        for (i in 4L until 7) store.dropChunk(id, i)
        val oldHead = dataFile(id).readBytes().copyOf(CloudChunks.HEAD)
        // A backup that could not tell the object was there uploaded it again: the same file, a new salt.
        put(1, p)
        assertFalse(rig.server.objects.getValue("o/$id").bytes.copyOf(CloudChunks.HEAD).contentEquals(oldHead))
        rig.server.requests.clear()
        assertArrayEquals(p, bytesOf(photo(originals(), id)))
        assertArrayEquals("the new head is kept", rig.server.objects.getValue("o/$id").bytes.copyOf(CloudChunks.HEAD), dataFile(id).readBytes().copyOf(CloudChunks.HEAD))
        assertEquals("kept as the bucket has it now", rig.server.objects.getValue("o/$id").bytes.toList(), dataFile(id).readBytes().toList())
        // The same for a video in play.
        val w = video(originals(), id)
        w.source.open()
        assertEquals(1, w.source.read(0, ByteArray(1), 0, 1))
        waitUntil("idle") { (w.source as CloudOriginals.VideoSource).fetchIdle() }
        for (i in 2L until 7) store.dropChunk(id, i)
        put(1, p)
        assertArrayEquals(p.copyOfRange(3 * c, 4 * c), readAll(w.source, 3L * c, 4L * c))
        // A chunk the bucket really holds damaged under the same head stays damage.
        val bytes = rig.server.objects.getValue("o/$id").bytes.copyOf()
        bytes[chunkAt(6).toInt() + 2] = (bytes[chunkAt(6).toInt() + 2].toInt() xor 1).toByte()
        rig.server.objects["o/$id"] = Stored(bytes, emptyMap())
        store.dropChunk(id, 6)
        rig.server.requests.clear()
        assertEquals(OpenResult.Failed(OpenWhy.DAMAGED), photo(originals(), id))
        val length = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, p.size.toLong())
        assertEquals("the runs not kept, then the head once to tell damage from a new upload", listOf(range(0, 2, length), range(6, 6, length), "0-${CloudChunks.HEAD - 1}"), ranges())
        assertFalse("a chunk that did not open is never kept", store.has(id, 6))
        assertTrue("what was kept under that same head stays", (3L..5L).all { store.has(id, it) })
    }

    @Test
    fun anObjectInUseIsNeverLetGoForAnotherAndGoesInItsTimeOnceClosed() {
        val a = plain(4 * c, seed = 1)
        val b = plain(4 * c, seed = 2)
        val ida = put(1, a)
        val idb = put(2, b)
        cap = CloudChunks.HEAD + 5L * (c + CloudFormat.TAG)
        val v = video(originals(), ida)
        assertArrayEquals(a, readAll(v.source.also { it.open() }, 0, 4L * c))
        waitUntil("idle") { (v.source as CloudOriginals.VideoSource).fetchIdle() }
        // While the video is open a photo that needs the room opens all the same, and is not kept: the video stays.
        assertArrayEquals(b, bytesOf(photo(originals(), idb)))
        assertTrue((0L until 4).all { store.has(ida, it) })
        assertFalse((0L until 4).any { store.has(idb, it) })
        // Closed: it was opened just now, so it stays its day, and then goes.
        v.close()
        // Its lease goes on a thread of its own (the close is safe on the main thread).
        Thread.sleep(300)
        clock += CachePolicy.DAY_MS - 1
        store.sweep()
        assertTrue(store.hasHead(ida, CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, a.size.toLong())))
        clock += CachePolicy.DAY_MS
        waitUntil("gone after its day") {
            store.sweep()
            !store.hasHead(ida, CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, a.size.toLong()))
        }
    }

    @Test
    fun aPhotoCountsAsOpenedUntilItIsClosedAndANewSessionOfflineAsksNothingForWhatIsNotKept() {
        val p = plain(9 * c)
        val id = put(1, p)
        // The open takes two days on this clock: it counts as opened when it ended, so a sweep then keeps it.
        var first = true
        assertArrayEquals(p, bytesOf(runBlocking { originals().photo(id, false) { done, _ -> if (done > 0 && first) { first = false; clock += 2 * CachePolicy.DAY_MS } } }))
        store.sweep()
        assertTrue(store.hasHead(id, CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, p.size.toLong())))
        // A new session, offline or on mobile data without the tap, for a video it does not keep: the reason, and not one request (not even the
        // repository check, which is asked only before a request).
        val other = put(2, plain(3 * c, seed = 5))
        for ((l, why) in listOf(Link.NONE to OpenWhy.OFFLINE, Link.METERED to OpenWhy.NEEDS_METERED)) {
            val fresh = rig.reader(link = { l }).also { readers += it }
            val asked = rig.server.requests.size
            assertEquals(why, failure { video(originals(fresh), other).source.open() }?.why)
            assertEquals(why, (photo(originals(fresh), other) as OpenResult.Failed).why)
            assertEquals("$l: nothing asked", asked, rig.server.requests.size)
        }
    }

    @Test
    fun aFileOnThisPhoneIsOpenedFromItWithNoRequest() {
        val id = put(1, plain(c))
        // Any id's own form is looked up; anything else never reaches the phone's port.
        val local = LocalCopies { "content://media/external/images/media/" + it.take(4) }
        val o = CloudOriginals(noBucket(), openRoot, { sizes[it] }, { free }, store = store, phone = local)
        assertEquals("content://media/external/images/media/" + id.take(4), runBlocking { o.onPhone(id) })
        for (bad in listOf("../" + id.drop(3), id(0xabcdef).uppercase(), id + "0", id.drop(2), "")) assertEquals(bad, null, runBlocking { o.onPhone(bad) })
        assertEquals("no port: nothing is on the phone", null, runBlocking { originals().onPhone(id) })
        assertEquals(0, bucket.calls.get())
    }

    @Test
    fun withoutAStoreEveryByteComesFromTheBucketAsBefore() {
        val p = plain(3 * c)
        val id = put(1, p)
        assertArrayEquals(p, bytesOf(photo(originals(s = null), id)))
        rig.server.requests.clear()
        assertArrayEquals(p, bytesOf(photo(originals(s = null), id)))
        assertEquals(listOf("0-${CloudChunks.HEAD - 1}", range(0, 2, CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, p.size.toLong()))), ranges())
        assertFalse(storeRoot.exists())
    }

    @Test
    fun aFourGibibyteVideoKeepsWhatFitsUnderTheCapAndPlaysTheRestFromMemory() {
        val big = SyntheticOriginal(rig.master, id(9), 4L * 1024 * 1024 * 1024 + 123)
        sizes[id(9)] = big.size
        cap = 24L * c
        val o = CloudOriginals(reader, openRoot, { sizes[it] }, { free }, fetchOf = { _, _ -> big }, store = store)
        val source = video(o, id(9)).source as CloudOriginals.VideoSource
        assertEquals(big.size, source.open())
        val buf = ByteArray(64)
        val positions = listOf(0L, (1L shl 31) - 3, 1L shl 31, (1L shl 32) + 50, 3L * (1L shl 30) + 7, big.size - 10, big.size - 1, 5L)
        for (at in positions) {
            val n = source.read(at, buf, 0, 64)
            val i = at / c
            val within = (at - i * c).toInt()
            assertArrayEquals("at $at", big.plain(i).copyOfRange(within, within + n), buf.copyOf(n))
            assertTrue("memory at $at: ${source.memoryBytes()}", source.memoryBytes() <= CloudOriginals.MEMORY_CHUNKS.toLong() * c)
            assertTrue("kept at $at: ${store.saved().bytes}", store.saved().bytes <= cap)
        }
        waitUntil("idle") { source.fetchIdle() }
        // What was kept past 2^32 reads back offline.
        val kept = (4090L..4096L).filter { store.has(id(9), it) }
        assertTrue("$kept", kept.isNotEmpty())
        handles.removeAt(0).close()
        val offline = noBucket()
        val again = CloudOriginals(offline, openRoot, { sizes[it] }, { free }, fetchOf = { _, _ -> RangeFetch { _, _ -> fail("asked") as Nothing } }, store = store)
        val v = video(again, id(9)).source
        assertEquals(big.size, v.open())
        for (i in kept) {
            val n = v.read(i * c + 1, buf, 0, 64)
            assertArrayEquals("chunk $i offline", big.plain(i).copyOfRange(1, 1 + n), buf.copyOf(n))
        }
        assertEquals(0, bucket.calls.get())
    }

    @Test
    fun aReaderOfTheOldHeadOfAnObjectUploadedAgainLeavesTheNewHeadsKeptChunksAlone() {
        val p = plain(3 * c + 7)
        val id = put(1, p)
        val fetch = RangeFetch { from, to -> reader.reads.getRanged("o/$id", from, to) }
        val old = CloudChunks.head(reader, id, p.size.toLong(), fetch, store)
        CloudChunks.window(reader, old, 0, 4, fetch, store) { _, _, _ -> }
        // Uploaded again under a new salt: another reader reads the new head and keeps the new first chunk.
        rig.server.objects["o/$id"] = Stored(seal(rig.master, id, p), emptyMap())
        val fresh = CloudChunks.headAgain(reader, old, fetch, store)
        CloudChunks.window(reader, fresh, 0, 1, fetch, store) { _, _, _ -> }
        assertTrue(store.has(id, 0))
        // The first reader, still on the old head, reads that chunk: it does not open under the old head, and it is not dropped (it is the new head's).
        assertFalse(CloudChunks.fromStore(reader, old, 0, store) { _, _, _ -> })
        assertTrue("the new head's chunk stays", store.has(id, 0))
        val asked = gets().size
        assertTrue(CloudChunks.fromStore(reader, fresh, 0, store) { _, _, _ -> })
        assertEquals("and opens with no request", asked, gets().size)
    }

    @Test
    fun oneObjectsBytesUnderAnotherIdsNameAreAMissNeverTheOtherPhoto() {
        val pa = plain(2 * c + 3, seed = 1)
        val pb = plain(2 * c + 3, seed = 2)
        val a = put(1, pa)
        val b = put(2, pb)
        assertArrayEquals(pa, bytesOf(photo(originals(), a)))
        assertArrayEquals(pb, bytesOf(photo(originals(), b)))
        val dir = File(storeRoot, reader.stamp)
        // A's first chunk written over B's, at the same offset (B's head stays): the chunk does not open under B's head and id.
        val at = chunkAt(0)
        val len = SealedStore.sealedLength(CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, pa.size.toLong()), 0)
        val chunkOfA = ByteArray(len).also { buf -> RandomAccessFile(File(dir, a), "r").use { it.seek(at); it.readFully(buf) } }
        RandomAccessFile(File(dir, b), "rw").use { it.seek(at); it.write(chunkOfA) }
        val offline = noBucket()
        val missed = photo(originals(offline, storeFor(offline)), b)
        assertTrue("a miss, not A's photo: $missed", missed is OpenResult.Failed)
        assertArrayEquals("online: B's own bytes again", pb, bytesOf(photo(originals(reader, storeFor(reader)), b)))
        // A's whole file and map under B's names, as the next process finds them: B's head is A's, which does not open as B.
        File(dir, a).copyTo(File(dir, b), overwrite = true)
        File(dir, "$a.map").copyTo(File(dir, "$b.map"), overwrite = true)
        val gone = photo(originals(offline, storeFor(offline)), b)
        assertTrue("a miss, not A's photo: $gone", gone is OpenResult.Failed)
        assertEquals("offline: not one request", 0, bucket.calls.get())
        assertArrayEquals(pb, bytesOf(photo(originals(reader, storeFor(reader)), b)))
    }

    @Test
    fun aWindowThatFinishesWhileItsVideoIsClosedLeavesNoDecryptedChunkInMemory() {
        val id = put(1, plain(3 * c))
        val h = video(originals(s = null), id)
        val src = h.source as CloudOriginals.VideoSource
        val inWindow = CountDownLatch(1)
        val go = CountDownLatch(1)
        src.beforeRemember = {
            inWindow.countDown()
            // The end interrupts the fetching thread: the chunk still comes in after it.
            while (true) {
                try {
                    go.await()
                    break
                } catch (_: InterruptedException) {
                }
            }
        }
        val reading = thread { runCatching { src.read(0, ByteArray(10), 0, 10) } }
        assertTrue(inWindow.await(5, TimeUnit.SECONDS))
        h.close()
        go.countDown()
        reading.join(5_000)
        waitUntil("the window is over") { src.fetchIdle() }
        assertEquals("nothing decrypted is left in memory", 0L, src.memoryBytes())
    }

    @Test
    fun closingAVideoNeverWaitsForTheStoreItsOpenIsWaitingFor() {
        val p = plain(3 * c)
        val id = put(1, p)
        assertArrayEquals(p, bytesOf(photo(originals(), id)))
        val h = video(originals(), id)
        val opening = AtomicReference<Thread>()
        var closing: Thread? = null
        synchronized(store) {
            // The store is busy (its first load or a sweep holds it), and the video's open waits for it.
            thread { opening.set(Thread.currentThread()); runCatching { h.source.open() } }
            waitUntil("the open waits for the store") { opening.get()?.state == Thread.State.BLOCKED }
            closing = thread { h.close() }
            closing!!.join(1_000)
            assertFalse("the close (the main thread) does not wait for the store", closing!!.isAlive)
        }
        opening.get().join(5_000)
        assertFalse(opening.get().isAlive)
        // The lease the open took after the close is let go too: the object goes in its time.
        val length = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, p.size.toLong())
        waitUntil("no lease is left") {
            clock += 2 * CachePolicy.DAY_MS
            store.sweep()
            !store.hasHead(id, length)
        }
    }
}

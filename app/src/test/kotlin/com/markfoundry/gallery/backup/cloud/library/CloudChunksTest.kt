package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.backup.cloud.CloudEntry
import com.markfoundry.gallery.backup.cloud.CloudFormat
import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.CloudRig
import com.markfoundry.gallery.backup.cloud.CoreKit
import com.markfoundry.gallery.backup.cloud.RangedAnswer
import com.markfoundry.gallery.backup.cloud.S3Error
import com.markfoundry.gallery.backup.cloud.SealingOutputStream
import com.markfoundry.gallery.net.FakeS3Server.Stored
import java.io.ByteArrayOutputStream
import javax.crypto.Cipher
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The windowed reader of originals (design sections 3.3 and 5): every size around a chunk boundary, a changed chunk failing only the windows that touch it,
 * the counter and the last flag of every chunk, and every answer that is not exactly the range asked refused, never misread. A 4 GiB object is read
 * through a maker that seals each chunk when it is asked for, so offsets past 2^31 and 2^32 and the last chunk are checked without the object in memory.
 */
class CloudChunksTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val reader by lazy { rig.reader() }
    private val c = CloudChunks.CHUNK

    @After
    fun stop() {
        reader.close()
        rig.close()
    }

    companion object {
        fun id(n: Int) = "%064x".format(n)

        fun entry(idHex: String, size: Long) = CloudEntry(idHex, "IMG_1.jpg", "DCIM/Camera/", "video/mp4", size, 1_700_000_000_000, 0, 0, 0, false, null, false, 1_735_300_000_000)

        /** An original of [plain] exactly as a backup writes it: header, sealed block, sealed chunks. */
        fun seal(master: ByteArray, idHex: String, plain: ByteArray): ByteArray {
            val id = CloudKeys.fromHex(idHex)!!
            val fresh = CloudFormat.fresh(master, CloudFormat.KIND_ORIGINAL, id)
            val block = CloudFormat.sealMeta(master, id, fresh.header, entry(idHex, plain.size.toLong()).blockJson())
            val out = ByteArrayOutputStream()
            SealingOutputStream(out, fresh.key, fresh.header, id, block, CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL), plain.size.toLong()).apply {
                write(plain)
                finishStream()
            }
            return out.toByteArray()
        }

        /** An original whose chunks are sealed with the counters and flags a test chooses (a writer that broke the rules, or an attacker who moved chunks). */
        fun craft(master: ByteArray, idHex: String, chunks: List<ByteArray>, size: Long, counter: (Int) -> Long, last: (Int) -> Boolean): ByteArray {
            val id = CloudKeys.fromHex(idHex)!!
            val fresh = CoreKit.withSalt(master, CloudFormat.KIND_ORIGINAL, id, ByteArray(CloudFormat.SALT) { 3 })
            val out = ByteArrayOutputStream()
            out.write(fresh.header)
            out.write(CloudFormat.sealMeta(master, id, fresh.header, entry(idHex, size).blockJson()))
            val aad = CloudFormat.aad(fresh.header, id)
            for ((i, chunk) in chunks.withIndex()) out.write(CloudFormat.gcm(Cipher.ENCRYPT_MODE, fresh.key, CloudFormat.nonce(counter(i), last(i)), aad).doFinal(chunk))
            return out.toByteArray()
        }
    }

    private fun put(n: Int, bytes: ByteArray) {
        rig.server.objects["o/" + id(n)] = Stored(bytes, emptyMap())
    }

    private fun fetch(n: Int) = RangeFetch { from, to -> reader.reads.getRanged("o/" + id(n), from, to) }

    private fun plain(size: Int, seed: Int = size) = Random(seed).nextBytes(size)

    /** The whole content through windows of [window] chunks. */
    private fun readAll(n: Int, size: Long, window: Int, fetch: RangeFetch = fetch(n)): ByteArray {
        val obj = CloudChunks.head(reader, id(n), size, fetch)
        val out = ByteArrayOutputStream()
        var first = 0L
        val seen = ArrayList<Long>()
        while (first < obj.chunkCount) {
            CloudChunks.window(reader, obj, first, window, fetch) { i, p, len ->
                seen += i
                out.write(p, 0, len)
            }
            first += window
        }
        assertEquals("every chunk once, in order", (0 until obj.chunkCount).toList(), seen)
        return out.toByteArray()
    }

    private fun refused(why: OpenWhy, block: () -> Unit) {
        try {
            block()
            fail("expected $why")
        } catch (e: ChunkRefused) {
            assertEquals(e.message, why, e.why)
        }
    }

    @Test
    fun everySizeAroundAChunkBoundaryReadsBackExactly() {
        val sizes = listOf(0, 1, c - 1, c, c + 1, 2 * c - 1, 2 * c, 2 * c + 1, 8 * c - 1, 8 * c, 8 * c + 1, 9 * c + 7)
        for ((k, size) in sizes.withIndex()) {
            val p = plain(size)
            put(k, seal(rig.master, id(k), p))
            for (window in listOf(1, 3, CloudChunks.PHOTO_WINDOW)) assertArrayEquals("size $size, window $window", p, readAll(k, size.toLong(), window))
        }
    }

    @Test
    fun aChangedChunkFailsOnlyTheWindowsThatTouchIt() {
        val size = 5 * c - 100
        val p = plain(size)
        val sealed = seal(rig.master, id(1), p)
        val windows = listOf(0L to 1, 0L to 2, 1L to 2, 2L to 1, 3L to 2, 4L to 1, 0L to 8)
        for (k in 0 until 5) {
            val at = CloudFormat.chunkStart(CloudFormat.KIND_ORIGINAL, k.toLong()).toInt() + 100
            put(1, sealed.copyOf().also { it[at] = (it[at].toInt() xor 0x40).toByte() })
            val obj = CloudChunks.head(reader, id(1), size.toLong(), fetch(1))
            for ((first, count) in windows) {
                val touches = k.toLong() in first until first + count
                val got = ArrayList<Long>()
                val result = runCatching { CloudChunks.window(reader, obj, first, count, fetch(1)) { i, b, n -> got += i; assertArrayEquals(p.copyOfRange((i * c).toInt(), (i * c).toInt() + n), b.copyOf(n)) } }
                if (touches) {
                    assertEquals("chunk $k changed, window $first+$count", OpenWhy.DAMAGED, (result.exceptionOrNull() as? ChunkRefused)?.why)
                    assertEquals("the chunks before it were handed over, nothing after", (first until k).toList(), got)
                } else {
                    assertTrue("chunk $k changed, window $first+$count: ${result.exceptionOrNull()}", result.isSuccess)
                }
            }
        }
    }

    @Test
    fun aChangedHeaderOrBlockOrAnotherIdIsDamaged() {
        val p = plain(c + 5)
        val sealed = seal(rig.master, id(1), p)
        for (at in listOf(3, 9, CloudFormat.HEADER + 10, CloudFormat.HEADER + CloudFormat.META_BLOCK - 1)) {
            put(1, sealed.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() })
            refused(OpenWhy.DAMAGED) { CloudChunks.head(reader, id(1), p.size.toLong(), fetch(1)) }
        }
        // The object of another id under this name: its block is sealed for that id.
        put(2, seal(rig.master, id(3), p))
        refused(OpenWhy.DAMAGED) { CloudChunks.head(reader, id(2), p.size.toLong(), fetch(2)) }
        // Sealed with another master key.
        put(4, seal(com.markfoundry.gallery.backup.cloud.CloudRepo.newMaster(), id(4), p))
        refused(OpenWhy.DAMAGED) { CloudChunks.head(reader, id(4), p.size.toLong(), fetch(4)) }
        // A block that opens for this id but whose entry names another (a writer's bug): not this object.
        val raw5 = CloudKeys.fromHex(id(5))!!
        val fresh = CloudFormat.fresh(rig.master, CloudFormat.KIND_ORIGINAL, raw5)
        put(5, fresh.header + CloudFormat.sealMeta(rig.master, raw5, fresh.header, entry(id(6), p.size.toLong()).blockJson()) + sealed.copyOfRange(CloudChunks.HEAD, sealed.size))
        refused(OpenWhy.DAMAGED) { CloudChunks.head(reader, id(5), p.size.toLong(), fetch(5)) }
    }

    @Test
    fun aCutObjectOrAListThatSaysAnotherSizeIsDamaged() {
        val size = 3 * c - 7
        val p = plain(size)
        val sealed = seal(rig.master, id(1), p)
        put(1, sealed.copyOf(sealed.size - 1))
        refused(OpenWhy.DAMAGED) { CloudChunks.head(reader, id(1), size.toLong(), fetch(1)) }
        // Cut after the second chunk, and listed as that shorter size: the block still says the whole size.
        val two = CloudFormat.chunkStart(CloudFormat.KIND_ORIGINAL, 2).toInt()
        put(1, sealed.copyOf(two))
        refused(OpenWhy.DAMAGED) { CloudChunks.head(reader, id(1), 2L * c, fetch(1)) }
        put(1, sealed)
        refused(OpenWhy.DAMAGED) { CloudChunks.head(reader, id(1), size + 1L, fetch(1)) }
        assertEquals(size.toLong(), CloudChunks.head(reader, id(1), size.toLong(), fetch(1)).size)
    }

    @Test
    fun everyChunkMustCarryItsOwnCounterAndOnlyTheLastTheLastFlag() {
        val chunks = List(3) { plain(c, seed = it) }
        val size = 3L * c
        fun windows(bytes: ByteArray): List<Boolean> {
            put(1, bytes)
            val obj = CloudChunks.head(reader, id(1), size, fetch(1))
            return (0L until 3).map { i -> runCatching { CloudChunks.window(reader, obj, i, 1, fetch(1)) { _, _, _ -> } }.isSuccess }
        }
        assertEquals("as a writer makes it", listOf(true, true, true), windows(craft(rig.master, id(1), chunks, size, { it.toLong() }, { it == 2 })))
        assertEquals("no chunk says it is the last (a cut stream)", listOf(true, true, false), windows(craft(rig.master, id(1), chunks, size, { it.toLong() }, { false })))
        assertEquals("a middle chunk says it is the last", listOf(true, false, true), windows(craft(rig.master, id(1), chunks, size, { it.toLong() }, { it == 1 || it == 2 })))
        assertEquals("two chunks swapped", listOf(true, false, false), windows(craft(rig.master, id(1), chunks, size, { listOf(0L, 2L, 1L)[it] }, { it == 2 })))
        assertEquals("counters from 1", listOf(false, false, false), windows(craft(rig.master, id(1), chunks, size, { it + 1L }, { it == 2 })))
        // The empty file is one empty chunk, the last.
        assertArrayEquals(ByteArray(0), run {
            put(2, craft(rig.master, id(2), listOf(ByteArray(0)), 0, { 0 }, { true }))
            readAll(2, 0, 1)
        })
        put(3, craft(rig.master, id(3), listOf(ByteArray(0)), 0, { 0 }, { false }))
        refused(OpenWhy.DAMAGED) { readAll(3, 0, 1) }
    }

    @Test
    fun aServerThatIgnoresRangeOrAnswersAnotherRangeIsRefusedForTheHead() {
        val p = plain(2 * c + 3)
        put(1, seal(rig.master, id(1), p))
        rig.server.ignoresRange = true
        refused(OpenWhy.BAD_ANSWERS) { CloudChunks.head(reader, id(1), p.size.toLong(), fetch(1)) }
        rig.server.ignoresRange = false
        rig.server.rangeShift = 1
        refused(OpenWhy.BAD_ANSWERS) { CloudChunks.head(reader, id(1), p.size.toLong(), fetch(1)) }
        rig.server.rangeShift = 0
        rig.server.contentRangeTotalShift = 1
        refused(OpenWhy.DAMAGED) { CloudChunks.head(reader, id(1), p.size.toLong(), fetch(1)) }
        rig.server.contentRangeTotalShift = 0
        val honest = fetch(1)
        refused(OpenWhy.BAD_ANSWERS) { CloudChunks.head(reader, id(1), p.size.toLong(), RangeFetch { f, t -> honest.fetch(f, t).let { RangedAnswer(200, it.contentRange, it.bytes) } }) }
        assertArrayEquals(p, readAll(1, p.size.toLong(), 2))
    }

    @Test
    fun anObjectShorterThanTheListSaysIsDamageAndALongBodyIsRefusedUnread() {
        // Shorter than its own head, listed at a full size: the server answers what it holds (bytes 0-99/100).
        put(7, ByteArray(100) { 1 })
        refused(OpenWhy.DAMAGED) { CloudChunks.head(reader, id(7), 5000, fetch(7)) }
        // Cut in the middle of chunk 5 after it was opened: a window over the cut comes back clamped, and of another total.
        val p = plain(8 * c)
        val sealed = seal(rig.master, id(1), p)
        put(1, sealed)
        val obj = CloudChunks.head(reader, id(1), p.size.toLong(), fetch(1))
        put(1, sealed.copyOf(CloudFormat.chunkStart(CloudFormat.KIND_ORIGINAL, 5).toInt() + 1000))
        refused(OpenWhy.DAMAGED) { CloudChunks.window(reader, obj, 4, 4, fetch(1)) { _, _, _ -> } }
        // Wholly past the end: a 416.
        refused(OpenWhy.DAMAGED) { CloudChunks.window(reader, obj, 6, 2, fetch(1)) { _, _, _ -> } }
        // A body longer than asked: the client's capped read refuses it before it is read.
        refused(OpenWhy.BAD_ANSWERS) { CloudChunks.window(reader, obj, 0, 1, RangeFetch { _, _ -> throw S3Error(200, "TooLarge") }) { _, _, _ -> } }
        // Anything else the bucket says is passed on as it is (Try again), never taken for this object's damage.
        val other = runCatching { CloudChunks.window(reader, obj, 0, 1, RangeFetch { _, _ -> throw S3Error(503, "SlowDown") }) { _, _, _ -> } }.exceptionOrNull()
        assertTrue("$other", other is S3Error)
    }

    @Test
    fun aWindowAnsweredWithAnythingButExactlyTheRangeAskedIsRefusedNeverMisread() {
        val p = plain(3 * c + 11)
        put(1, seal(rig.master, id(1), p))
        val obj = CloudChunks.head(reader, id(1), p.size.toLong(), fetch(1))
        val total = obj.objectLength
        val honest = fetch(1)
        fun bent(change: (Long, Long, RangedAnswer) -> RangedAnswer) = RangeFetch { from, to -> change(from, to, honest.fetch(from, to)) }
        val cases = listOf(
            "a 200" to bent { _, _, a -> RangedAnswer(200, null, a.bytes) } to OpenWhy.BAD_ANSWERS,
            "a 200 that says the range" to bent { _, _, a -> RangedAnswer(200, a.contentRange, a.bytes) } to OpenWhy.BAD_ANSWERS,
            "no Content-Range" to bent { _, _, a -> RangedAnswer(206, null, a.bytes) } to OpenWhy.BAD_ANSWERS,
            "a start one late" to bent { f, t, a -> RangedAnswer(206, "bytes ${f + 1}-$t/$total", a.bytes) } to OpenWhy.BAD_ANSWERS,
            "an end one early" to bent { f, t, a -> RangedAnswer(206, "bytes $f-${t - 1}/$total", a.bytes) } to OpenWhy.BAD_ANSWERS,
            "the whole range shifted" to bent { f, t, a -> RangedAnswer(206, "bytes ${f + 1}-${t + 1}/$total", a.bytes) } to OpenWhy.BAD_ANSWERS,
            "another total" to bent { f, t, a -> RangedAnswer(206, "bytes $f-$t/${total + 1}", a.bytes) } to OpenWhy.DAMAGED,
            "an unknown total" to bent { f, t, a -> RangedAnswer(206, "bytes $f-$t/*", a.bytes) } to OpenWhy.BAD_ANSWERS,
            "a byte short" to bent { _, _, a -> RangedAnswer(206, a.contentRange, a.bytes.copyOf(a.bytes.size - 1)) } to OpenWhy.BAD_ANSWERS,
            "a byte more" to bent { _, _, a -> RangedAnswer(206, a.contentRange, a.bytes + 0) } to OpenWhy.BAD_ANSWERS,
            "the bytes one later" to bent { f, t, a -> RangedAnswer(206, a.contentRange, honest.fetch(f + 1, t + 1).bytes) } to OpenWhy.DAMAGED,
        )
        for ((pair, why) in cases) {
            val (what, fetch) = pair
            val handed = ArrayList<Long>()
            try {
                CloudChunks.window(reader, obj, 1, 2, fetch) { i, _, _ -> handed += i }
                fail("$what was read")
            } catch (e: ChunkRefused) {
                assertEquals(what, why, e.why)
            }
            assertEquals("$what: nothing of it was handed over", emptyList<Long>(), handed)
        }
        assertArrayEquals("the honest answers read", p, readAll(1, p.size.toLong(), 2))
    }

    @Test
    fun aFourGibibyteObjectIsReadAtOffsetsPastTwoToTheThirtyFirstAndItsLastChunkWithoutHoldingIt() {
        val big = SyntheticOriginal(rig.master, id(9), 4L * 1024 * 1024 * 1024 + 123)
        assertTrue(big.objectLength > (1L shl 32))
        val obj = CloudChunks.head(reader, id(9), big.size, big)
        assertEquals(big.size, obj.size)
        assertEquals(4097L, obj.chunkCount)
        for (first in listOf(0L, 2047L, 2048L, 4095L, 4096L)) {
            CloudChunks.window(reader, obj, first, CloudChunks.VIDEO_WINDOW, big) { i, b, n ->
                assertArrayEquals("chunk $i", big.plain(i), b.copyOf(n))
            }
        }
        assertEquals("the last chunk holds what is left", 123, big.plain(4096).size)
        assertTrue("whole chunks only were asked for", big.asked.all { (from, _) -> from == 0L || (from - CloudChunks.HEAD) % (c + CloudFormat.TAG) == 0L })
    }
}

/**
 * A 4 GiB-sized original that exists only as a rule: chunk `i` is made and sealed (with a fixed salt, `CloudFormat.withSalt`) when a range asks for it,
 * so a test reads any part of it without the object, or its content, ever being in memory.
 */
class SyntheticOriginal(master: ByteArray, idHex: String, val size: Long) : RangeFetch {
    private val id = CloudKeys.fromHex(idHex)!!
    private val fresh = CoreKit.withSalt(master, CloudFormat.KIND_ORIGINAL, id, ByteArray(CloudFormat.SALT) { 7 })
    private val head = fresh.header + CloudFormat.sealMeta(master, id, fresh.header, CloudChunksTest.entry(idHex, size).blockJson())
    private val aad = CloudFormat.aad(fresh.header, id)
    private val c = CloudChunks.CHUNK
    val objectLength = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, size)
    private val count = CloudFormat.chunkCount(size, c)
    val asked = java.util.concurrent.CopyOnWriteArrayList<Pair<Long, Long>>()

    /** Chunk [i]'s content: a pattern of its index, so a chunk read in the wrong place does not match. */
    fun plain(i: Long): ByteArray = ByteArray(if (i == count - 1) (size - i * c).toInt() else c) { j -> (j * 7 + i * 13 + (i ushr 7)).toByte() }

    private fun sealed(i: Long): ByteArray = CloudFormat.gcm(Cipher.ENCRYPT_MODE, fresh.key, CloudFormat.nonce(i, i == count - 1), aad).doFinal(plain(i))

    override fun fetch(from: Long, toInclusive: Long): RangedAnswer {
        asked += from to toInclusive
        val out = ByteArrayOutputStream()
        if (from < head.size) {
            out.write(head, from.toInt(), (minOf(toInclusive + 1, head.size.toLong()) - from).toInt())
        } else {
            val step = c + CloudFormat.TAG.toLong()
            val first = (from - head.size) / step
            val last = minOf(count - 1, (toInclusive - head.size) / step)
            val start = CloudFormat.chunkStart(CloudFormat.KIND_ORIGINAL, first)
            val buf = ByteArrayOutputStream()
            for (i in first..last) buf.write(sealed(i))
            val bytes = buf.toByteArray()
            out.write(bytes, (from - start).toInt(), (minOf(toInclusive, objectLength - 1) - from + 1).toInt())
        }
        return RangedAnswer(206, "bytes $from-$toInclusive/$objectLength", out.toByteArray())
    }
}

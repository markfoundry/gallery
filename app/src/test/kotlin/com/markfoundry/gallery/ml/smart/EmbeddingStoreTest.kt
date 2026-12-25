package com.markfoundry.gallery.ml.smart

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EmbeddingStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val model = "583fd1110a514667812fee7d684952aaf82a99b959760c8d7dca7e0ab9839299"
    private val otherModel = "0".repeat(64)

    private fun file() = File(tmp.root, "smartsearch/index.bin")

    private fun open(f: File = file(), m: String = model, pipeline: Int = ClipPreprocess.VERSION): EmbeddingStore =
        (EmbeddingStore.open(f, m, pipeline) as EmbeddingStore.Opened.Ready).store

    private fun unit(seed: Int): FloatArray = SmartVectors.normalized(FloatArray(SmartVectors.DIM) { Random(seed * 7919 + it).nextFloat() - 0.5f })!!

    private fun key(id: Long, size: Long = 1000 + id, version: Long = 1, print: Long = id * 31) = PhotoKey(id, size, version, print)

    @Test
    fun aRoundTripKeepsEachVectorWithinInt8Error() {
        val s = open()
        val v = (1..20).associate { it.toLong() to unit(it) }
        s.put(v.map { (id, vec) -> key(id) to vec })
        s.close()
        val again = open()
        assertEquals(20, again.vectorCount)
        for ((id, vec) in v) {
            val back = again.vector(id)!!
            assertEquals(1f, SmartVectors.norm(back), 1e-4f)
            // The cosine to the original direction: int8 with a per-vector scale loses well under 1%.
            assertTrue(SmartVectors.dot(back, vec) > 0.999f)
        }
        assertEquals(key(5), again.meta()[5L]!!.key)
    }

    @Test
    fun aLaterRecordWinsAndForgetLeavesATombstone() {
        val s = open()
        s.put(listOf(key(1) to unit(1), key(2) to unit(2)))
        s.put(listOf(key(1, version = 2) to unit(9)))
        s.forget(listOf(2L))
        s.close()
        val again = open()
        assertEquals(setOf(1L), again.meta().keys)
        assertEquals(2L, again.meta()[1L]!!.key.version)
        assertTrue(SmartVectors.dot(again.vector(1)!!, unit(9)) > 0.999f)
        assertNull(again.vector(2))
    }

    @Test
    fun unreadableAndMissingMarksRoundTrip() {
        val s = open()
        s.put(listOf(key(1) to unit(1)))
        s.markUnreadable(listOf(key(2)), nowMs = 1_700_000_000_000)
        s.setMissing(mapOf(1L to 1_700_000_060_000))
        s.close()
        val m = open().meta()
        assertFalse(m[2L]!!.hasVector)
        assertEquals(1_700_000_000_000 / 60_000 * 60_000, m[2L]!!.unreadableAtMs)
        assertTrue(m[1L]!!.hasVector)
        assertEquals(1_700_000_060_000 / 60_000 * 60_000, m[1L]!!.missingSinceMs)
        // Coming back clears the mark and keeps the vector.
        val s2 = open()
        s2.setMissing(mapOf(1L to 0L))
        assertEquals(0L, s2.meta()[1L]!!.missingSinceMs)
        assertTrue(SmartVectors.dot(s2.vector(1)!!, unit(1)) > 0.999f)
    }

    @Test
    fun rekeyMovesAVectorToTheFilesNewId() {
        val s = open()
        s.put(listOf(key(1) to unit(1)))
        s.rekey(listOf(1L to key(77, size = 1001, print = 31)))
        s.close()
        val again = open()
        assertEquals(setOf(77L), again.meta().keys)
        assertTrue(SmartVectors.dot(again.vector(77)!!, unit(1)) > 0.999f)
    }

    @Test
    fun aTornTailIsIgnoredAndCutOffBeforeTheNextWrite() {
        val s = open()
        s.put(listOf(key(1) to unit(1), key(2) to unit(2)))
        s.close()
        // A crash half way through a third record.
        val f = file()
        val whole = f.length()
        RandomAccessFile(f, "rw").use { it.setLength(whole + EmbeddingStore.RECORD_BYTES / 2) }
        val again = open()
        assertEquals(setOf(1L, 2L), again.meta().keys)
        again.put(listOf(key(3) to unit(3)))
        assertEquals(whole + EmbeddingStore.RECORD_BYTES, f.length())
        again.close()
        assertEquals(setOf(1L, 2L, 3L), open().meta().keys)
    }

    @Test
    fun aDamagedRecordIsSkippedAndTheRestKept() {
        val s = open()
        s.put(listOf(key(1) to unit(1), key(2) to unit(2), key(3) to unit(3)))
        s.close()
        // Zeros where the second record was (a write the file system never finished).
        RandomAccessFile(file(), "rw").use { raf ->
            raf.seek(EmbeddingStore.HEADER_BYTES + EmbeddingStore.RECORD_BYTES.toLong())
            raf.write(ByteArray(EmbeddingStore.RECORD_BYTES))
        }
        val again = open()
        assertEquals(setOf(1L, 3L), again.meta().keys)
        assertEquals(1, again.damagedRecords)
    }

    @Test
    fun aFileFromANewerSchemaIsNeverWritten() {
        open().apply { put(listOf(key(1) to unit(1))); close() }
        val f = file()
        RandomAccessFile(f, "rw").use { raf ->
            raf.seek(4)
            raf.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(EmbeddingStore.SCHEMA + 1).array())
        }
        val before = f.readBytes()
        val result = EmbeddingStore.open(f, model, ClipPreprocess.VERSION)
        assertTrue(result is EmbeddingStore.Opened.Newer)
        assertArrayEquals(before, f.readBytes())
    }

    @Test
    fun anotherModelOrPreprocessingStartsAnEmptyIndex() {
        open().apply { put(listOf(key(1) to unit(1))); close() }
        val r = EmbeddingStore.open(file(), otherModel, ClipPreprocess.VERSION) as EmbeddingStore.Opened.Ready
        assertTrue(r.invalidated)
        assertEquals(0, r.store.vectorCount)
        r.store.put(listOf(key(2) to unit(2)))
        r.store.close()
        assertEquals(setOf(2L), open(m = otherModel).meta().keys)
        // And back to the first model: the other model's vectors are not comparable either.
        val back = EmbeddingStore.open(file(), model, ClipPreprocess.VERSION + 1) as EmbeddingStore.Opened.Ready
        assertTrue(back.invalidated)
        assertEquals(0, back.store.vectorCount)
    }

    @Test
    fun aDamagedHeaderStartsOver() {
        val f = file()
        f.parentFile!!.mkdirs()
        f.writeBytes(ByteArray(10) { 1 })
        val r = EmbeddingStore.open(f, model, ClipPreprocess.VERSION) as EmbeddingStore.Opened.Ready
        assertTrue(r.invalidated)
        assertEquals(EmbeddingStore.HEADER_BYTES.toLong(), f.length())
    }

    @Test
    fun compactionKeepsOnlyTheLiveRecordsAndLeavesNoTempFile() {
        val s = open()
        for (round in 1..3) s.put((1..50).map { key(it.toLong(), version = round.toLong()) to unit(it * round) })
        s.forget((1..10).map { it.toLong() })
        assertEquals(160, s.recordCount)
        s.compact()
        assertEquals(40, s.recordCount)
        assertEquals(EmbeddingStore.HEADER_BYTES + 40L * EmbeddingStore.RECORD_BYTES, file().length())
        assertFalse(File(file().parentFile, "index.bin.tmp").exists())
        s.close()
        val again = open()
        assertEquals((11..50).map { it.toLong() }.toSet(), again.meta().keys)
        assertTrue(SmartVectors.dot(again.vector(20)!!, unit(60)) > 0.999f)
        assertTrue(again.meta().values.all { it.key.version == 3L })
    }

    @Test
    fun compactsOnItsOwnOnlyWhenEnoughIsDead() {
        val s = open()
        s.put((1..100).map { key(it.toLong()) to unit(it) })
        s.forget(listOf(1L))
        assertFalse(s.compactIfWorthIt(minDead = 10))
        s.forget((2..40).map { it.toLong() })
        assertTrue(s.compactIfWorthIt(minDead = 10))
        assertEquals(60, s.recordCount)
    }

    @Test
    fun searchRanksByCosineAndHonoursTheFilter() {
        val s = open()
        val q = unit(1000)
        // Photo 3 is the query itself, photo 4 is close to it, the rest random.
        val near = SmartVectors.normalized(FloatArray(SmartVectors.DIM) { q[it] + 0.02f * (Random(it).nextFloat() - 0.5f) })!!
        s.put((1..200).map { id -> key(id.toLong()) to if (id == 3) q else if (id == 4) near else unit(id) })
        val hits = s.search(q, k = 5)
        assertEquals(listOf(3L, 4L), hits.take(2).map { it.id })
        assertEquals(1f, hits[0].score, 0.01f)
        assertEquals(5, hits.size)
        assertTrue(hits.zipWithNext().all { (a, b) -> a.score >= b.score })
        // A filtered-out photo never takes a place.
        val filtered = s.search(q, k = 5, allowed = { it != 3L })
        assertEquals(4L, filtered.first().id)
        assertEquals(5, filtered.size)
        // Several threads find the same.
        assertEquals(s.search(q, k = 50).map { it.id }, s.search(q, k = 50, threads = 4, minPerThread = 10).map { it.id })
        // Unreadable photos have no vector to match.
        s.markUnreadable(listOf(key(3)), nowMs = 0)
        assertEquals(4L, s.search(q, k = 1).single().id)
    }

    @Test
    fun searchSeesWhatWasJustAdded() {
        val s = open()
        s.put(listOf(key(1) to unit(1)))
        assertEquals(1L, s.search(unit(1), k = 1).single().id)
        s.put(listOf(key(2) to unit(2)))
        assertEquals(2L, s.search(unit(2), k = 1).single().id)
    }

    @Test
    fun sixtyThousandPhotosFitAndSearchQuickly() {
        val s = open()
        val rnd = Random(3)
        val n = 60_000
        val batch = 2_000
        var id = 0L
        repeat(n / batch) {
            s.put(List(batch) { key(++id) to SmartVectors.normalized(FloatArray(SmartVectors.DIM) { rnd.nextFloat() - 0.5f })!! })
        }
        val mb = file().length() / 1e6
        println("EmbeddingStoreTest: 60k photos = ${"%.1f".format(mb)} MB on disk (${"%.3f".format(mb / 60)} MB per 1k)")
        assertTrue("index is $mb MB", mb < 40)
        val q = unit(5)
        // Warm up the JIT, then time.
        repeat(3) { s.search(q, k = SmartTuning.MAX_RESULTS, threads = 4) }
        for (threads in listOf(1, 4)) {
            val t0 = System.nanoTime()
            val runs = 5
            repeat(runs) { assertEquals(SmartTuning.MAX_RESULTS, s.search(q, k = SmartTuning.MAX_RESULTS, threads = threads).size) }
            val ms = (System.nanoTime() - t0) / 1e6 / runs
            println("EmbeddingStoreTest: search over 60k on the host JVM, $threads thread(s): ${"%.1f".format(ms)} ms")
            // Generous: host machines differ. The number above is what the docs quote.
            assertTrue("search took $ms ms", ms < 1_000)
        }
        // Reopening reads the whole file back.
        s.close()
        val t0 = System.nanoTime()
        val again = open()
        println("EmbeddingStoreTest: reopening 60k took ${(System.nanoTime() - t0) / 1_000_000} ms")
        assertEquals(n, again.vectorCount)
    }

    @Test
    fun deleteRemovesTheFile() {
        val s = open()
        s.put(listOf(key(1) to unit(1)))
        s.delete()
        assertFalse(file().exists())
        assertNotNull(EmbeddingStore.open(file(), model, ClipPreprocess.VERSION) as? EmbeddingStore.Opened.Ready)
    }
}

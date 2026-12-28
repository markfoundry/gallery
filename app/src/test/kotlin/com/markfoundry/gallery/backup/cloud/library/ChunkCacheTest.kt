package com.markfoundry.gallery.backup.cloud.library

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The decrypted chunks of what is open now (design section 3.3): a folder of its own, a cap, the farthest from the playhead going first, gone on close. */
class ChunkCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private val root by lazy { File(tmp.newFolder(), "cache/cloud-open") }

    private fun chunk(i: Long) = ByteArray(10) { (i * 10 + it).toByte() }

    @Test
    fun theCapHoldsAndTheChunksFarthestFromThePlayheadGoFirst() {
        val cache = ChunkCache(root, capBytes = 50)
        for (i in 0L..9L) cache.put(i, chunk(i), 10, playhead = 7)
        assertEquals(setOf(5L, 6L, 7L, 8L, 9L), cache.indexes())
        assertEquals(50L, cache.bytes())
        // A seek back to chunk 2: what is far from it now goes.
        cache.put(2, chunk(2), 10, playhead = 2)
        assertEquals(setOf(2L, 5L, 6L, 7L, 8L), cache.indexes())
        assertEquals("only the folder's own files", cache.indexes().map { "c$it" }.toSet(), cache.dir.list()!!.toSet())
        // The chunk just kept stays even when it is the farthest.
        cache.put(40, chunk(40), 10, playhead = 0)
        assertTrue(cache.has(40))
        assertEquals(50L, cache.bytes())
    }

    @Test
    fun aChunkReadsBackFromAnyOffsetAndAGoneOneSaysSo() {
        val cache = ChunkCache(root, capBytes = 20)
        val big = ByteArray(10) { (it + 100).toByte() }
        cache.put(3, big, 7, playhead = 3)
        val out = ByteArray(10)
        assertEquals(4, cache.read(3, 3, out, 2, 10))
        assertArrayEquals(big.copyOfRange(3, 7), out.copyOfRange(2, 6))
        assertEquals("past what it holds", 0, cache.read(3, 7, out, 0, 10))
        assertEquals("not kept", -1, cache.read(4, 0, out, 0, 10))
        cache.put(4, big, 10, playhead = 4)
        cache.put(5, big, 10, playhead = 5)
        assertEquals("evicted", -1, cache.read(3, 0, out, 0, 10))
    }

    @Test
    fun closingDeletesTheFolderAndNothingIsKeptAfterAndASweepRemovesEveryFolder() {
        val a = ChunkCache(root, 100)
        val b = ChunkCache(root, 100)
        assertTrue("a folder of its own: ${a.dir.name}", a.dir != b.dir && a.dir.name.matches(Regex("[0-9a-f]{32}")) && a.dir.parentFile == root)
        a.put(0, chunk(0), 10, 0)
        b.put(0, chunk(0), 10, 0)
        a.close()
        assertFalse(a.dir.exists())
        a.put(1, chunk(1), 10, 1)
        assertFalse("nothing is kept after close", a.dir.exists())
        assertTrue(b.dir.exists())
        ChunkCache.sweep(root)
        assertFalse(root.exists())
    }

    @Test
    fun whatAKilledProcessLeftGoesBeforeTheFirstFolderAndAStartSweepNeverTakesOneOpenedSince() {
        val left = File(root, "0123456789abcdef0123456789abcdef").apply { mkdirs() }
        File(left, "c0").writeBytes(chunk(0))
        val a = ChunkCache(root, 100)
        assertFalse("a killed process's chunks are gone before the first folder", left.exists())
        a.put(0, chunk(0), 10, 0)
        ChunkCache.sweepOnce(root)
        assertTrue("a start sweep that comes late keeps what is open", a.dir.exists() && a.has(0))
        val other = File(tmp.newFolder(), "cloud-open")
        File(other, "0123456789abcdef0123456789abcdef").mkdirs()
        ChunkCache.sweepOnce(other)
        assertFalse("app start clears it before anything opens", other.exists())
        val b = ChunkCache(other, 100)
        b.put(0, chunk(0), 10, 0)
        ChunkCache(other, 100)
        assertTrue("one sweep per process", b.dir.exists())
    }

    @Test
    fun aVideoMayHoldAtMostHalfAGigabyteAndNeverTheLastGigabyteOfFreeSpace() {
        val gb = 1L shl 30
        assertEquals(ChunkCache.MAX_BYTES, ChunkCache.capFor(10 * gb))
        assertEquals(100L, ChunkCache.capFor(gb + 100))
        assertTrue(ChunkCache.capFor(gb - 1) < 0)
    }
}

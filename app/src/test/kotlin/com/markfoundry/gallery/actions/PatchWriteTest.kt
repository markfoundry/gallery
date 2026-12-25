package com.markfoundry.gallery.actions

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The patch write that goes into the original: strict about what it reads, and it puts back everything that landed. */
class PatchWriteTest {
    private lateinit var dir: File
    private lateinit var file: File
    private val original = ByteArray(64) { (it + 1).toByte() }

    @Before
    fun setUp() {
        dir = java.nio.file.Files.createTempDirectory("patchwrite").toFile()
        file = File(dir, "f.bin").apply { writeBytes(original) }
    }

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    /** A file with a fault in it: [failWriteNumber] (1-based) throws after its bytes landed, [shortWrite] lands half, and so on. */
    private class FaultyIo(private val raf: RandomAccessFile) : PatchIo {
        var failWriteNumber = 0
        var shortWriteNumber = 0
        var failSync = false
        var failEveryWriteFrom = Int.MAX_VALUE
        var writes = 0

        override val size: Long get() = raf.length()

        override fun read(offset: Long, length: Int): ByteArray {
            val buf = ByteArray(length)
            raf.seek(offset)
            var got = 0
            while (got < length) {
                val n = raf.read(buf, got, length - got)
                if (n < 0) break
                got += n
            }
            return buf.copyOf(got)
        }

        override fun write(offset: Long, bytes: ByteArray): Int {
            writes++
            if (writes >= failEveryWriteFrom) throw IOException("disk gone")
            raf.seek(offset)
            if (writes == shortWriteNumber) {
                raf.write(bytes, 0, bytes.size / 2)
                return bytes.size / 2
            }
            raf.write(bytes)
            if (writes == failWriteNumber) throw IOException("write $writes failed")
            return bytes.size
        }

        override fun sync() {
            if (failSync) throw IOException("sync failed")
        }
    }

    private fun patch(offset: Int, vararg to: Int) = HeifRotate.Patch(
        offset.toLong(),
        original.copyOfRange(offset, offset + to.size),
        ByteArray(to.size) { to[it].toByte() },
    )

    private fun run(patches: List<HeifRotate.Patch>, size: Long? = original.size.toLong(), setup: (FaultyIo) -> Unit = {}): WriteResult =
        RandomAccessFile(file, "rw").use { raf ->
            val io = FaultyIo(raf).also(setup)
            PatchWrite.apply(io, patches, size)
        }

    private val three get() = listOf(patch(5, 0x55), patch(20, 0x21, 0x22), patch(40, 0x77))

    @Test
    fun everyPatchIsWrittenAndNothingElseChanges() {
        assertEquals(WriteResult.DONE, run(three))
        val expected = original.copyOf().also { it[5] = 0x55; it[20] = 0x21; it[21] = 0x22; it[40] = 0x77 }
        assertArrayEquals(expected, file.readBytes())
    }

    @Test
    fun aPatchWhoseOldBytesAreNotThereWritesNothingAtAll() {
        val stale = HeifRotate.Patch(40, byteArrayOf(99), byteArrayOf(0x77))
        assertEquals(WriteResult.FAILED, run(listOf(patch(5, 0x55), stale)))
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun aPatchPastTheEndOfTheFileIsRefusedEvenWhenItsOldByteIsZero() {
        // At the end of the file a read gives no bytes; a zero-filled buffer must not pass for "the old byte was 0".
        val past = HeifRotate.Patch(original.size.toLong() + 3, byteArrayOf(0), byteArrayOf(3))
        assertEquals(WriteResult.FAILED, run(listOf(past), size = null))
        assertEquals("the file must not grow", original.size.toLong(), file.length())
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun aPatchThatReachesPastTheEndAfterItsFirstByteIsRefused() {
        val last = original.size - 1
        val half = HeifRotate.Patch(last.toLong(), byteArrayOf(original[last], 0), byteArrayOf(1, 2))
        assertEquals(WriteResult.FAILED, run(listOf(half), size = null))
        assertEquals(original.size.toLong(), file.length())
    }

    @Test
    fun aFileThatIsNotTheSizeOfTheCheckedSnapshotIsNotWritten() {
        assertEquals(WriteResult.FAILED, run(three, size = original.size + 1L))
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun aWriteThatThrowsPutsEveryEarlierPatchBack() {
        assertEquals(WriteResult.FAILED, run(three) { it.failWriteNumber = 3 })
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun aWriteThatThrowsOnTheFirstPatchStillRestoresIt() {
        // The bytes landed and then the call threw: the patch is undone too.
        assertEquals(WriteResult.FAILED, run(three) { it.failWriteNumber = 1 })
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun aWriteThatLandsHalfItsBytesIsPutBack() {
        assertEquals(WriteResult.FAILED, run(three) { it.shortWriteNumber = 2 })
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun aFailedSyncPutsTheBytesBack() {
        assertEquals(WriteResult.FAILED, run(three) { it.failSync = true })
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun whenTheRestoreFailsToo_theResultIsStillFailedAndNothingIsThrown() {
        val r = run(three) { it.failEveryWriteFrom = 3 }
        assertEquals(WriteResult.FAILED, r)
        // The first two landed and could not be put back: that is what the engine's own check looks for.
        val now = file.readBytes()
        assertTrue(now[5] == 0x55.toByte() && now[20] == 0x21.toByte())
    }

    @Test
    fun theChannelAdapterReadsAndWritesLikeTheTestFile() {
        RandomAccessFile(file, "rw").use { raf ->
            val io = ChannelIo(raf.channel, raf.channel)
            assertEquals(64L, io.size)
            assertEquals(2, io.read(10, 2).size)
            assertEquals("a read at the end gives what is there", 1, io.read(63, 4).size)
            assertEquals(0, io.read(100, 4).size)
            assertEquals(3, io.write(0, byteArrayOf(9, 9, 9)))
            io.sync()
        }
        assertArrayEquals(byteArrayOf(9, 9, 9, 4), file.readBytes().copyOf(4))
    }
}

package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.sealedbucket.backup.cloud.library.ChunkSource
import com.markfoundry.sealedbucket.backup.cloud.library.ChunkSourceException
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.library.VideoHandle
import java.io.IOException
import java.io.InterruptedIOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A file made of [length] bytes that are different from each other, read as a [ChunkSource] would (at most [maxPerRead] bytes a call). */
private class MemorySource(val length: Int, private val maxPerRead: Int = Int.MAX_VALUE) : ChunkSource {
    val bytes = ByteArray(length) { (it * 31 + it / 251).toByte() }
    var opens = 0
    val reads = ArrayList<Pair<Long, Int>>()
    var failOpen: IOException? = null
    var failRead: IOException? = null

    /** The file ends this early, whatever [length] said (a short file). */
    var endsAt: Int = length

    override fun open(): Long {
        opens++
        failOpen?.let { throw it }
        return length.toLong()
    }

    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        reads += position to length
        failRead?.let { throw it }
        if (position >= endsAt) return -1
        val n = minOf(length, maxPerRead, endsAt - position.toInt())
        System.arraycopy(bytes, position.toInt(), buffer, offset, n)
        return n
    }
}

private fun ChunkReading.drain(chunk: Int = 64): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(chunk)
    while (true) {
        val n = read(buffer, 0, buffer.size)
        if (n == ChunkReading.END) break
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

class ChunkReadingTest {
    @Test
    fun anOpenFromTheStartToTheEndDeliversTheWholeFile() {
        val source = MemorySource(1000)
        val r = ChunkReading(source)
        assertEquals(1000L, r.open(0, ChunkReading.UNSET))
        assertArrayEquals(source.bytes, r.drain())
        assertEquals(1000L, r.length)
    }

    @Test
    fun anOpenInTheMiddleDeliversWhatIsLeftFromThere() {
        val source = MemorySource(1000)
        val r = ChunkReading(source)
        assertEquals(400L, r.open(600, ChunkReading.UNSET))
        assertArrayEquals(source.bytes.copyOfRange(600, 1000), r.drain())
        assertEquals(600L, source.reads.first().first)
    }

    @Test
    fun anOpenForAPartDeliversThatPartAndNoMore() {
        val source = MemorySource(1000)
        val r = ChunkReading(source)
        assertEquals(100L, r.open(200, 100))
        assertArrayEquals(source.bytes.copyOfRange(200, 300), r.drain(chunk = 33))
        assertTrue("never asked for a byte after the part: ${source.reads}", source.reads.all { (p, n) -> p + n <= 300 })
    }

    @Test
    fun aPartLongerThanTheFileIsCutToTheFile() {
        val source = MemorySource(1000)
        val r = ChunkReading(source)
        assertEquals(100L, r.open(900, 5000))
        assertArrayEquals(source.bytes.copyOfRange(900, 1000), r.drain())
    }

    @Test
    fun anOpenAtTheEndDeliversNothingAndOneBeyondItIsOutOfRange() {
        val source = MemorySource(1000)
        assertEquals(0L, ChunkReading(source).open(1000, ChunkReading.UNSET))
        try {
            ChunkReading(source).open(1001, ChunkReading.UNSET)
            fail("a position past the end must not open")
        } catch (e: PositionOutOfRangeException) {
            assertTrue(e is IOException)
        }
    }

    @Test
    fun smallReadsFollowEachOtherWithNoGapAndNoRepeat() {
        val source = MemorySource(1000, maxPerRead = 7)
        val r = ChunkReading(source)
        r.open(0, ChunkReading.UNSET)
        assertArrayEquals(source.bytes, r.drain(chunk = 50))
        var next = 0L
        for ((position, _) in source.reads) {
            assertEquals("each read starts where the last ended", next, position)
            next += 7
            if (next > 1000) next = 1000
        }
    }

    @Test
    fun aReadIsNeverAskedForMoreThanTheOpenHasLeft() {
        val source = MemorySource(1000)
        val r = ChunkReading(source)
        r.open(0, 10)
        val buffer = ByteArray(500)
        assertEquals(10, r.read(buffer, 0, 500))
        assertEquals(10, source.reads.single().second)
        assertEquals(ChunkReading.END, r.read(buffer, 0, 500))
        assertEquals("the end is answered without asking the source", 1, source.reads.size)
    }

    @Test
    fun aReadOfNoBytesAnswersNoBytesWithoutAskingTheSource() {
        val source = MemorySource(1000)
        val r = ChunkReading(source)
        r.open(0, ChunkReading.UNSET)
        assertEquals(0, r.read(ByteArray(8), 0, 0))
        assertTrue(source.reads.isEmpty())
    }

    @Test
    fun theBytesLandAtTheOffsetOfTheBuffer() {
        val source = MemorySource(100)
        val r = ChunkReading(source)
        r.open(10, 5)
        val buffer = ByteArray(20) { 0x7f }
        assertEquals(5, r.read(buffer, 3, 5))
        assertArrayEquals(source.bytes.copyOfRange(10, 15), buffer.copyOfRange(3, 8))
        assertEquals(0x7f.toByte(), buffer[2])
        assertEquals(0x7f.toByte(), buffer[8])
    }

    @Test
    fun aFileThatEndsBeforeItsLengthIsDamagedNotShort() {
        val source = MemorySource(1000).also { it.endsAt = 400 }
        val r = ChunkReading(source)
        r.open(0, ChunkReading.UNSET)
        try {
            r.drain()
            fail("a short file must not end quietly")
        } catch (e: ChunkSourceException) {
            assertEquals(OpenWhy.DAMAGED, e.why)
        }
    }

    @Test
    fun aFailureOfTheSourceIsTheSameFailureOnTheWayOut() {
        val metered = ChunkSourceException(OpenWhy.NEEDS_METERED)
        val onOpen = MemorySource(10).also { it.failOpen = metered }
        try {
            ChunkReading(onOpen).open(0, ChunkReading.UNSET)
            fail()
        } catch (e: ChunkSourceException) {
            assertSame(metered, e)
        }
        val offline = ChunkSourceException(OpenWhy.OFFLINE)
        val onRead = MemorySource(10).also { it.failRead = offline }
        val r = ChunkReading(onRead)
        r.open(0, ChunkReading.UNSET)
        try {
            r.read(ByteArray(4), 0, 4)
            fail()
        } catch (e: ChunkSourceException) {
            assertSame(offline, e)
        }
    }

    @Test
    fun anInterruptedWaitStaysAnInterruptNotADamagedFile() {
        val stop = InterruptedIOException()
        val source = MemorySource(10).also { it.failRead = stop }
        val r = ChunkReading(source)
        r.open(0, ChunkReading.UNSET)
        try {
            r.read(ByteArray(4), 0, 4)
            fail()
        } catch (e: InterruptedIOException) {
            assertSame(stop, e)
        }
    }

    @Test
    fun aReadBeforeTheOpenOrAfterTheCloseFails() {
        val r = ChunkReading(MemorySource(10))
        try {
            r.read(ByteArray(4), 0, 4)
            fail()
        } catch (e: IOException) {
            assertFalse(e is ChunkSourceException)
        }
        r.open(0, ChunkReading.UNSET)
        r.close()
        try {
            r.read(ByteArray(4), 0, 4)
            fail()
        } catch (e: IOException) {
            assertFalse(e is ChunkSourceException)
        }
    }

    @Test
    fun aSeekIsACloseAndANewOpenOfTheSameFile() {
        val source = MemorySource(1000)
        val first = ChunkReading(source)
        first.open(0, ChunkReading.UNSET)
        first.read(ByteArray(10), 0, 10)
        first.close()
        val second = ChunkReading(source)
        assertEquals(500L, second.open(500, ChunkReading.UNSET))
        assertArrayEquals(source.bytes.copyOfRange(500, 1000), second.drain())
        assertEquals("the source is asked for its length each open (it answers at once after the first)", 2, source.opens)
    }

    @Test
    fun aNegativePositionIsRefused() {
        try {
            ChunkReading(MemorySource(10)).open(-1, ChunkReading.UNSET)
            fail()
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.isNotEmpty())
        }
    }
}

class CloudVideoSourcesTest {
    private class Handle(override val uri: String, override val source: ChunkSource) : VideoHandle {
        var closed = 0

        override fun close() {
            closed++
        }
    }

    @Test
    fun aVideoIsFoundByItsOwnAddressAndByNoOtherAndNotAfterItIsRemoved() {
        val a = MemorySource(10)
        val b = MemorySource(20)
        val one = Handle("cloudvid://s1", a)
        val two = Handle("cloudvid://s2", b)
        val sources = CloudVideoSources()
        sources.add(one)
        sources.add(two)
        assertSame(a, sources.find("cloudvid://s1"))
        assertSame(b, sources.find("cloudvid://s2"))
        assertNull(sources.find("cloudvid://s3"))
        assertNull("an http address is never a source", sources.find("https://example.invalid/s1"))
        sources.remove(one)
        assertNull(sources.find("cloudvid://s1"))
        assertSame(b, sources.find("cloudvid://s2"))
        assertEquals("the registry does not end a video", 0, one.closed)
    }

    @Test
    fun theSchemeIsTheOneTheEngineGivesItsAddresses() {
        assertEquals("cloudvid", CloudVideoSources.SCHEME)
    }
}

package com.markfoundry.gallery.vault

import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ImageMathTest {
    @Test
    fun sampleSizeKeepsTheShorterSideAtOrAboveTheTarget() {
        assertEquals(1, sampleSizeFor(400, 300, 512))
        assertEquals(2, sampleSizeFor(4000, 3000, 1024))
        assertEquals(8, sampleSizeFor(4000, 3000, 256))
        assertEquals(8, sampleSizeFor(3000, 4000, 256))
        assertEquals(1, sampleSizeFor(0, 0, 256))
    }

    /** Hands out at most 7 bytes a read, like a decrypting stream that returns a segment at a time. */
    private class Trickle(bytes: ByteArray) : InputStream() {
        private val inner = ByteArrayInputStream(bytes)
        var largestAsk = 0
        override fun read(): Int = inner.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            largestAsk = maxOf(largestAsk, len)
            return inner.read(b, off, minOf(len, 7))
        }
    }

    @Test
    fun aSizedReadFillsOneArrayOfTheRecordedSize() {
        val bytes = bytesOf(10_000, 5)
        val stream = Trickle(bytes)
        assertArrayEquals(bytes, stream.readSized(bytes.size.toLong()))
        // Read straight into the result: it never asks for more than the file holds (no growing buffer).
        assertEquals(bytes.size, stream.largestAsk)
    }

    @Test
    fun aSizedReadStillReturnsTheWholeStreamWhenTheRecordedSizeIsWrong() {
        val bytes = bytesOf(1_000, 6)
        assertArrayEquals(bytes, Trickle(bytes).readSized(4_000))
        assertArrayEquals(bytes, Trickle(bytes).readSized(999))
        assertArrayEquals(bytes, Trickle(bytes).readSized(10))
        assertArrayEquals(bytes, Trickle(bytes).readSized(0))
        assertArrayEquals(bytes, Trickle(bytes).readSized(-1))
        assertEquals(0, Trickle(ByteArray(0)).readSized(64).size)
    }
}

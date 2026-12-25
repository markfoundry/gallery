package com.markfoundry.gallery.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class SizedPoolTest {
    private var made = 0
    private fun pool(maxKept: Int = 2, maxBytes: Long = 1_000) = SizedPool<IntArray>(maxKept, maxBytes, bytesPer = 4, create = { made++; IntArray(it) }, size = { it.size })

    @Test
    fun anArrayOfTheSameSizeIsHandedBackInsteadOfANewOne() {
        val p = pool()
        val a = p.take(100)
        p.give(a)
        assertSame(a, p.take(100))
        assertEquals(1, made)
    }

    @Test
    fun aDifferentSizeIsNeverReturnedForARequest() {
        val p = pool()
        val a = p.take(100)
        p.give(a)
        val b = p.take(101)
        assertNotSame(a, b)
        assertEquals(101, b.size)
        assertEquals(2, made)
    }

    @Test
    fun anArrayTakenIsNotHandedOutTwice() {
        val p = pool()
        val a = p.take(10)
        p.give(a)
        val b = p.take(10)
        val c = p.take(10)
        assertSame(a, b)
        assertNotSame(b, c)
    }

    @Test
    fun onlyTheLatestFewAreKept() {
        val p = pool(maxKept = 2)
        val a = p.take(1)
        val b = p.take(2)
        val c = p.take(3)
        p.give(a)
        p.give(b)
        p.give(c)
        assertEquals(2, p.kept)
        // The oldest (size 1) was dropped.
        val again = p.take(1)
        assertNotSame(a, again)
        assertSame(c, p.take(3))
    }

    @Test
    fun anArrayOverTheByteCapIsNotKept() {
        val p = pool(maxBytes = 400) // 100 ints
        val big = p.take(101)
        p.give(big)
        assertEquals(0, p.kept)
        val small = p.take(100)
        p.give(small)
        assertEquals(1, p.kept)
    }

    @Test
    fun clearEmptiesThePoolForAMemoryTrim() {
        val p = pool()
        p.give(p.take(5))
        p.clear()
        assertEquals(0, p.kept)
    }

    @Test
    fun givingTheSameArrayTwiceKeepsItOnce() {
        val p = pool()
        val a = p.take(5)
        p.give(a)
        p.give(a)
        assertEquals(1, p.kept)
    }
}

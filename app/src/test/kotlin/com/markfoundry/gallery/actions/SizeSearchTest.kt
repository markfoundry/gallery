package com.markfoundry.gallery.actions

import kotlin.math.exp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The quality search for a lossy re-encode: land near the source size, never past 1.3x, few encodes. */
class SizeSearchTest {
    private class Model(val a: Double, val k: Double = 0.05) {
        val tried = ArrayList<Int>()
        val discarded = ArrayList<Int>()
        fun size(q: Int) = (a * exp(k * q)).toLong()
        fun encode(q: Int): Pair<Long, Int> {
            tried += q
            return size(q) to q
        }
    }

    private fun find(model: Model, source: Long, start: Int = 75, low: Int = 30, high: Int = 98) =
        SizeSearch.find(source, start, low, high, encode = model::encode, discard = { model.discarded += it })

    @Test
    fun aFirstTryNearTheSourceSizeIsTheOnlyTry() {
        val m = Model(a = 1000.0 / exp(0.05 * 75))
        val f = find(m, source = 1000)
        assertEquals(listOf(75), m.tried)
        assertEquals(75, f!!.quality)
    }

    @Test
    fun aTooBigFirstTryIsLoweredUntilItFits() {
        for (factor in listOf(1.5, 2.0, 3.0, 6.0)) {
            val m = Model(a = factor * 1000.0 / exp(0.05 * 75))
            val f = find(m, source = 1000)!!
            assertTrue("factor $factor: ${f.bytes}", f.bytes <= 1100)
            assertTrue("factor $factor: ${f.bytes}", f.bytes >= 800)
            assertTrue("tries ${m.tried}", m.tried.size <= 6)
        }
    }

    @Test
    fun aTooSmallFirstTryIsRaisedTowardTheSourceSize() {
        for (factor in listOf(0.2, 0.4, 0.7)) {
            val m = Model(a = factor * 1000.0 / exp(0.05 * 75))
            val f = find(m, source = 1000)!!
            assertTrue("factor $factor: ${f.bytes}", f.bytes <= 1100)
            assertTrue("factor $factor: ${f.bytes} at ${f.quality}", f.bytes >= 800 || f.quality == 98)
        }
    }

    @Test
    fun theResultNeverPassesTheCapAndEveryOtherEncodeIsDiscarded() {
        val m = Model(a = 4.0 * 1000.0 / exp(0.05 * 75))
        val f = find(m, source = 1000)!!
        assertTrue(f.bytes <= 1300)
        assertEquals((m.tried.toSet() - f.quality).sorted(), m.discarded.sorted())
    }

    @Test
    fun whenEvenTheLowestQualityIsTooBigThereIsNoResult() {
        // 30 is the floor: a file this much bigger than the source at q30 cannot be matched.
        val m = Model(a = 2.0 * 1000.0 / exp(0.05 * 30))
        assertNull(find(m, source = 1000))
        assertEquals(m.tried.sorted(), m.discarded.sorted())
    }

    @Test
    fun aResultJustOverTheAimButUnderTheCapIsBetterThanNothing() {
        // Sizes jump from 1,250 to 1,400 between two qualities: 1,250 is over the aim of 1.1 but under the cap.
        val sizes = mapOf(40 to 1_400L, 39 to 1_250L, 38 to 1_240L)
        val tried = ArrayList<Int>()
        val f = SizeSearch.find(1000, 40, 38, 40, encode = { q -> tried += q; (sizes[q] ?: 9_999L) to q }, discard = {})
        assertNotNull(f)
        assertTrue(f!!.bytes <= 1300)
    }

    @Test
    fun anEncoderThatFailsEndsTheSearchWithWhatItHad() {
        var n = 0
        val f = SizeSearch.find<Int>(1000, 75, 30, 98, encode = { q -> if (++n == 1) 700L to q else null }, discard = {})
        assertEquals(75, f!!.quality)
        assertEquals(2, n)
    }

    @Test
    fun noMoreThanTheGivenNumberOfEncodes() {
        val m = Model(a = 50.0, k = 0.0001) // size almost flat in q: never converges
        find(m, source = 100)
        assertTrue(m.tried.size <= 6)
    }

    @Test
    fun theQualityStaysInsideTheRange() {
        val tooSmall = Model(a = 1.0)
        find(tooSmall, source = 10_000_000)
        assertTrue(tooSmall.tried.all { it in 30..98 })
        val tooBig = Model(a = 1e9)
        find(tooBig, source = 10)
        assertTrue(tooBig.tried.all { it in 30..98 })
    }
}

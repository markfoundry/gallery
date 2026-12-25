package com.markfoundry.gallery.ml.cutout

import org.junit.Assert.assertArrayEquals
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MatteTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun ByteArray.u(i: Int) = this[i].toInt() and 0xFF
    private fun near(expected: Int, actual: Int, tolerance: Int) = assertTrue("expected $expected +- $tolerance, got $actual", kotlin.math.abs(expected - actual) <= tolerance)

    @Test
    fun minMaxStretchesToZeroAndOne() {
        assertArrayEquals(floatArrayOf(0f, 0.5f, 1f), Matte.minMax(floatArrayOf(2f, 4f, 6f)), 1e-6f)
        assertArrayEquals(floatArrayOf(1f, 0f), Matte.minMax(floatArrayOf(0.9f, 0.1f)), 1e-6f)
    }

    @Test
    fun aFlatPredictionIsNothingNotNaN() {
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), Matte.minMax(floatArrayOf(0.7f, 0.7f, 0.7f)), 0f)
        assertTrue(Matte.minMax(FloatArray(5)).all { it == 0f })
    }

    @Test
    fun resizingAConstantMatteIsConstant() {
        val out = Matte.resizeToAlpha(FloatArray(9) { 1f }, 3, 3, 7, 5)
        assertEquals(35, out.size)
        assertTrue(out.all { (it.toInt() and 0xFF) == 255 })
        assertTrue(Matte.resizeToAlpha(FloatArray(9), 3, 3, 4, 4).all { it.toInt() == 0 })
    }

    @Test
    fun bilinearUsesHalfPixelCentresAndClampsAtTheEdges() {
        // 2 x 1 [0, 1] to 4 x 1: sample positions -0.25 (clamped to 0), 0.25, 0.75, 1.25 (clamped to 1).
        val out = Matte.resizeToAlpha(floatArrayOf(0f, 1f), 2, 1, 4, 1)
        assertEquals(listOf(0, 64, 191, 255), out.indices.map { out.u(it) })
    }

    @Test
    fun resizingKeepsAMonotonicRampMonotonic() {
        val ramp = FloatArray(8) { it / 7f }
        val out = Matte.resizeToAlpha(ramp, 8, 1, 61, 1)
        for (i in 1 until out.size) assertTrue("at $i", out.u(i) >= out.u(i - 1))
        assertEquals(0, out.u(0))
        assertEquals(255, out.u(out.size - 1))
    }

    @Test
    fun resizingDownAndUpKeepsABlobWhereItWas() {
        // A 4x4 matte with a 2x2 bright block in the top-left, scaled to 40x40: the corner is bright, the far corner is not.
        val m = FloatArray(16).also { for (y in 0..1) for (x in 0..1) it[y * 4 + x] = 1f }
        val out = Matte.resizeToAlpha(m, 4, 4, 40, 40)
        assertEquals(255, out.u(0))
        assertEquals(255, out.u(5 * 40 + 5))
        assertEquals(0, out.u(39 * 40 + 39))
        assertEquals(0, out.u(5 * 40 + 35))
    }

    @Test
    fun radiusZeroLeavesTheMatteAsItWas() {
        val a = bytes(0, 10, 200, 255, 3, 90)
        assertArrayEquals(a, Matte.feather(a, 3, 2, 0))
    }

    @Test
    fun radiusZeroGivesBackTheSameArrayNotACopy() {
        // On a 12 MP export a copy is 12 MB for nothing.
        val a = bytes(0, 10, 200, 255, 3, 90)
        assertSame(a, Matte.feather(a, 3, 2, 0))
    }

    @Test
    fun theBlurAndTheResizeLookForCancellationInsideTheirLoops() {
        val w = 200
        val h = 100
        var polls = 0
        Matte.feather(ByteArray(w * h), w, h, 3) { polls++; false }
        assertTrue("feather looked $polls times", polls >= h + w)
        for (stopAfter in listOf(0, 5, 150)) {
            var n = 0
            try {
                Matte.feather(ByteArray(w * h), w, h, 3) { n++ >= stopAfter }
                fail("feather did not stop after $stopAfter looks")
            } catch (_: CancellationException) {
                assertEquals(stopAfter + 1, n)
            }
        }
        polls = 0
        Matte.resizeToAlpha(FloatArray(16), 4, 4, w, h) { polls++; false }
        assertTrue("resize looked $polls times", polls >= h)
        try {
            Matte.resizeToAlpha(FloatArray(16), 4, 4, w, h) { true }
            fail("resize did not stop")
        } catch (_: CancellationException) {
            // expected
        }
    }

    @Test
    fun featheringAFlatMatteChangesNothing() {
        val a = ByteArray(7 * 5) { 255.toByte() }
        assertTrue(Matte.feather(a, 7, 5, 3).all { (it.toInt() and 0xFF) == 255 })
        assertTrue(Matte.feather(ByteArray(20), 5, 4, 2).all { it.toInt() == 0 })
    }

    @Test
    fun featheringTurnsAHardEdgeIntoARamp() {
        val w = 41
        val row = ByteArray(w) { if (it < 20) 0 else 255.toByte() }
        val out = Matte.feather(row, w, 1, 3)
        // Far from the edge nothing changes; at the edge the values pass through the middle, never out of order.
        assertEquals(0, out.u(5))
        assertEquals(255, out.u(35))
        for (i in 1 until w) assertTrue("at $i", out.u(i) >= out.u(i - 1))
        assertTrue(out.u(19) in 1..254)
        assertTrue(out.u(20) in 1..254)
        // Symmetric around the edge between 19 and 20 (to rounding).
        near(255, out.u(19) + out.u(20), 2)
    }

    @Test
    fun featheringBlursRowsAndColumnsAlike() {
        val w = 15
        val h = 15
        val a = ByteArray(w * h).also { it[7 * w + 7] = 255.toByte() }
        val out = Matte.feather(a, w, h, 2)
        assertEquals(out.u(7 * w + 8), out.u(8 * w + 7))
        assertEquals(out.u(7 * w + 6), out.u(6 * w + 7))
        assertTrue(out.u(7 * w + 7) in 1..254)
        // The spot's mass is spread, not lost (5 x 5 box, each cell 255 / 25, rounded).
        near(10, out.u(7 * w + 7), 1)
    }

    @Test
    fun theFeatherRadiusGrowsWithTheSliderAndTheImage() {
        assertEquals(0, Matte.featherRadius(0f, 4000, 3000))
        val small = Matte.featherRadius(1f, 1000, 800)
        val large = Matte.featherRadius(1f, 4000, 3000)
        assertTrue(small in 1..10)
        assertTrue(large > small)
        var last = -1
        for (i in 0..20) {
            val r = Matte.featherRadius(i / 20f, 3000, 3000)
            assertTrue(r >= last)
            last = r
        }
        assertEquals(0, Matte.featherRadius(-1f, 3000, 3000))
        assertEquals(Matte.featherRadius(1f, 3000, 3000), Matte.featherRadius(9f, 3000, 3000))
    }

    @Test
    fun coverageIsTheShareOfPixelsThatAreMostlySubject() {
        assertEquals(0.5f, Matte.coverage(bytes(0, 255, 127, 128)), 1e-6f)
        assertEquals(0f, Matte.coverage(ByteArray(0)), 0f)
    }
}

package com.markfoundry.gallery.ml.cutout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrimapTest {
    private val w = 100
    private val h = 20

    /** A vertical edge at x = 50: alpha [left] on the left, [right] on the right. */
    private fun edge(left: Int, right: Int) = ByteArray(w * h) { (if (it % w < 50) left else right).toByte() }

    private fun row(t: ByteArray, y: Int = 10) = (0 until w).map { t[y * w + it] }

    @Test
    fun theBandStraddlesAHardEdgeAndIsTwiceTheRadiusWide() {
        val t = Trimap.build(edge(255, 0), w, h, radius = 5)
        val r = row(t)
        // Foreground on the left up to 5 px before the edge, background from 5 px after it, unknown between: 10 px.
        assertEquals(Trimap.FOREGROUND, r[44])
        assertEquals(Trimap.UNKNOWN, r[45])
        assertEquals(Trimap.UNKNOWN, r[54])
        assertEquals(Trimap.BACKGROUND, r[55])
        assertEquals(10, r.count { it == Trimap.UNKNOWN })
        assertEquals(Trimap.FOREGROUND, r[0])
        assertEquals(Trimap.BACKGROUND, r[99])
    }

    @Test
    fun aSoftEdgeWidensTheBandByWhereTheMatteIsNeitherSureNorNothing() {
        // Alpha falls 255, 255, ..., 128 (4 px of mid grey), 0, 0: mid values are neither sure.
        val a = ByteArray(w * h) { x ->
            val c = x % w
            (if (c < 48) 255 else if (c < 52) 128 else 0).toByte()
        }
        val r = row(Trimap.build(a, w, h, radius = 3))
        // Foreground ends 3 px before x = 48 (so x <= 44), background starts 3 px after x = 51 (x >= 55).
        assertEquals(Trimap.FOREGROUND, r[44])
        assertEquals(Trimap.UNKNOWN, r[45])
        assertEquals(Trimap.UNKNOWN, r[54])
        assertEquals(Trimap.BACKGROUND, r[55])
    }

    @Test
    fun theSureLinesAreNinetyFivePercentAndFivePercent() {
        // 243 / 255 is just over 0.95, 242 just under; 12 / 255 is just under 0.05, 13 just over.
        val fg = Trimap.build(ByteArray(25) { 243.toByte() }, 5, 5, radius = 1)
        assertTrue(fg.all { it == Trimap.FOREGROUND })
        val notFg = Trimap.build(ByteArray(25) { 242.toByte() }, 5, 5, radius = 1)
        assertTrue(notFg.all { it == Trimap.UNKNOWN })
        val bg = Trimap.build(ByteArray(25) { 12 }, 5, 5, radius = 1)
        assertTrue(bg.all { it == Trimap.BACKGROUND })
        val notBg = Trimap.build(ByteArray(25) { 13 }, 5, 5, radius = 1)
        assertTrue(notBg.all { it == Trimap.UNKNOWN })
    }

    @Test
    fun aSubjectThatTouchesTheFrameHasNoBandAlongTheFrame() {
        val t = Trimap.build(ByteArray(w * h) { 255.toByte() }, w, h, radius = 5)
        assertTrue(t.all { it == Trimap.FOREGROUND })
    }

    @Test
    fun theBandIsAboutOneAndAHalfPercentOfTheLongSide() {
        assertEquals(12, Trimap.radius(1600, 1200)) // 24 px band
        assertEquals(1, Trimap.radius(10, 6))
        assertEquals(30, Trimap.radius(4000, 3000)) // 60 px band
    }
}

class EdgeCurveTest {
    @Test
    fun theCurveIsFlatBelowAndAboveItsLevelsAndSmoothBetween() {
        assertEquals(0f, EdgeCurve.apply(0f), 0f)
        assertEquals(0f, EdgeCurve.apply(EdgeCurve.LOW), 0f)
        assertEquals(0.5f, EdgeCurve.apply(0.5f), 1e-6f)
        assertEquals(1f, EdgeCurve.apply(EdgeCurve.HIGH), 0f)
        assertEquals(1f, EdgeCurve.apply(1f), 0f)
        // Steeper than the identity in the middle, flatter at the ends.
        assertTrue(EdgeCurve.apply(0.55f) - EdgeCurve.apply(0.45f) > 0.1f * 1.5f)
        assertTrue(EdgeCurve.apply(0.35f) < 0.35f)
        assertTrue(EdgeCurve.apply(0.65f) > 0.65f)
    }
}

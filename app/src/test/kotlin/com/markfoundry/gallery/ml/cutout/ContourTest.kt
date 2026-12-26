package com.markfoundry.gallery.ml.cutout

import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContourTest {
    private fun disc(w: Int, h: Int, cx: Double, cy: Double, r: Double) = ByteArray(w * h) { i ->
        if (hypot(i % w + 0.5 - cx, i / w + 0.5 - cy) <= r) 255.toByte() else 0
    }

    @Test
    fun aDiscHasOneClosedLoopAtItsRadius() {
        val a = disc(100, 100, 50.0, 50.0, 30.0)
        val loops = Contour.trace(a, 100, 100)
        assertEquals(1, loops.size)
        val l = loops.single()
        for (i in 0 until l.size / 2) {
            val d = hypot(l[2 * i] - 50.0, l[2 * i + 1] - 50.0)
            assertEquals("point $i", 30.0, d, 0.9)
        }
        assertTrue("simplified, not one point per pixel of the edge (about 190)", l.size / 2 < 120)
    }

    @Test
    fun aRingHasTwoLoopsAndTwoBlobsHaveTwo() {
        val ring = ByteArray(100 * 100) { i ->
            val d = hypot(i % 100 + 0.5 - 50, i / 100 + 0.5 - 50)
            if (d <= 35 && d >= 15) 255.toByte() else 0
        }
        assertEquals(2, Contour.trace(ring, 100, 100).size)
        val two = ByteArray(100 * 40) { i -> if ((i % 100 in 10..30 || i % 100 in 60..90) && i / 100 in 10..30) 255.toByte() else 0 }
        assertEquals(2, Contour.trace(two, 100, 40).size)
    }

    @Test
    fun aRectangleKeepsItsFourCornersOnly() {
        val a = ByteArray(60 * 40) { i -> if (i % 60 in 10..49 && i / 60 in 8..31) 255.toByte() else 0 }
        val l = Contour.trace(a, 60, 40).single()
        assertTrue("${l.size / 2} points", l.size / 2 in 4..8)
    }

    @Test
    fun theLineRunsWhereTheAlphaCrossesTheLevelNotAlongPixelEdges() {
        // A vertical edge: columns 0..9 are 255, column 10 is 64, the rest 0. The 128 line is between columns 9 and 10, at 9 + (255 - 128) / (255 - 64) of the way.
        val a = ByteArray(20 * 10) { i -> val x = i % 20; (if (x < 10) 255 else if (x == 10) 64 else 0).toByte() }
        val l = Contour.trace(a, 20, 10).single()
        val xs = (0 until l.size / 2).map { l[2 * it] }.filter { it > 5f && it < 15f }
        assertTrue(xs.isNotEmpty())
        // Between the centres of columns 10 (64) and 11 (0)? No: 128 lies between column 9 (255) and column 10 (64).
        for (x in xs) assertEquals(9.5f + (255 - 128f) / (255 - 64f), x, 0.01f)
    }

    @Test
    fun aSubjectThatTouchesTheFrameIsClosedAlongIt() {
        val a = ByteArray(10 * 10) { 255.toByte() }
        val l = Contour.trace(a, 10, 10).single()
        assertTrue(l.size / 2 >= 4)
    }

    @Test
    fun twoPixelsThatTouchOnlyAtACornerAreOneShapeOnlyIfTheMiddleOfTheirCellIsIn() {
        fun grid(a: Int, b: Int, anti: Boolean) = ByteArray(6 * 6).also {
            // Two bright pixels on a diagonal of one cell; the two others of that cell have value b.
            if (!anti) {
                it[2 * 6 + 2] = a.toByte(); it[3 * 6 + 3] = a.toByte(); it[2 * 6 + 3] = b.toByte(); it[3 * 6 + 2] = b.toByte()
            } else {
                it[2 * 6 + 3] = a.toByte(); it[3 * 6 + 2] = a.toByte(); it[2 * 6 + 2] = b.toByte(); it[3 * 6 + 3] = b.toByte()
            }
        }
        for (anti in listOf(false, true)) {
            assertEquals("middle out (average 127), anti=$anti", 2, Contour.trace(grid(255, 0, anti), 6, 6, tolerance = 0f).size)
            assertEquals("middle in (average 187), anti=$anti", 1, Contour.trace(grid(255, 120, anti), 6, 6, tolerance = 0f).size)
        }
    }

    @Test
    fun nothingGivesNoLoops() {
        assertTrue(Contour.trace(ByteArray(100), 10, 10).isEmpty())
    }

    @Test
    fun simplifyStaysWithinTheToleranceOfTheOriginal() {
        val a = disc(100, 100, 50.0, 50.0, 30.0)
        val raw = Contour.trace(a, 100, 100, tolerance = 0f).single()
        val simple = Contour.trace(a, 100, 100, tolerance = 1f).single()
        assertTrue(simple.size < raw.size)
        assertTrue(Contour.within(raw, simple, 1.01f))
    }

    @Test
    fun theBoundsHoldEveryPixelAtTheLevel() {
        val a = ByteArray(30 * 20) { i -> if (i % 30 in 5..9 && i / 30 in 3..12) 200.toByte() else 50 }
        assertEquals(PixelRect(5, 3, 10, 13), Contour.bounds(a, 30, 20))
        assertNull(Contour.bounds(ByteArray(10), 5, 2))
    }

    @Test
    fun theVisibleBoxIncludesTheSoftEdgeThatTheHalfAlphaBoxCuts() {
        val w = 30
        val h = 20
        val alpha = ByteArray(w * h)
        for (y in 6 until 14) for (x in 10 until 20) alpha[y * w + x] = 255.toByte()
        // A one pixel ring of faint alpha (40) round it, and a haze pixel under the visible line (3) further out.
        for (y in 5..14) for (x in 9..20) if (alpha[y * w + x] == 0.toByte()) alpha[y * w + x] = 40
        alpha[2 * w + 2] = 3
        assertEquals(PixelRect(10, 6, 20, 14), Contour.bounds(alpha, w, h))
        assertEquals(PixelRect(9, 5, 21, 15), Contour.visibleBounds(alpha, w, h))
        assertNull("only haze: nothing to see", Contour.visibleBounds(ByteArray(w * h).also { it[3] = 3 }, w, h))
    }
}

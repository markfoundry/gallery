package com.markfoundry.gallery.ml.ocr

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** DB box extraction on synthetic probability maps, with PaddleOCR's own numbers (0.3 / 0.6 / 1.5 / 3). */
class DbPostTest {
    private class Map(val w: Int, val h: Int) {
        val p = FloatArray(w * h)
        fun block(x0: Int, y0: Int, x1: Int, y1: Int, v: Float) {
            for (y in y0..y1) for (x in x0..x1) p[y * w + x] = v
        }
    }

    @Test
    fun anEmptyMapFindsNothing() {
        val m = Map(64, 64)
        assertTrue(DbPost.boxes(m.p, 64, 64, 64, 64).isEmpty())
    }

    @Test
    fun oneBlockBecomesOneBoxGrownByTheUnclipRatio() {
        val m = Map(100, 50)
        m.block(20, 10, 59, 19, 0.9f) // 40 x 10 pixels: contour 39 x 9
        val boxes = DbPost.boxes(m.p, 100, 50, 100, 50)
        assertEquals(1, boxes.size)
        val b = boxes.single()
        assertEquals(0.9f, b.score, 1e-4f)
        // d = 39 * 9 * 1.5 / (2 * (39 + 9)) = 5.484 on every side of the 39 x 9 rectangle centred at (39.5, 14.5).
        val d = 39f * 9f * 1.5f / (2f * (39f + 9f))
        assertEquals(39.5f - 19.5f - d, b.quad.tl.x, 0.05f)
        assertEquals(14.5f - 4.5f - d, b.quad.tl.y, 0.05f)
        assertEquals(39.5f + 19.5f + d, b.quad.br.x, 0.05f)
        assertEquals(14.5f + 4.5f + d, b.quad.br.y, 0.05f)
        assertTrue(b.quad.tl.x < b.quad.tr.x && b.quad.tl.y < b.quad.bl.y)
    }

    @Test
    fun belowThresholdOrBelowTheBoxScoreIsDropped() {
        val faint = Map(100, 50)
        faint.block(20, 10, 59, 19, 0.25f)
        assertTrue(DbPost.boxes(faint.p, 100, 50, 100, 50).isEmpty())
        // 0.5 passes the 0.3 binarisation but its mean is under the 0.6 box threshold.
        val medium = Map(100, 50)
        medium.block(20, 10, 59, 19, 0.5f)
        assertTrue(DbPost.boxes(medium.p, 100, 50, 100, 50).isEmpty())
        assertEquals(1, DbPost.boxes(medium.p, 100, 50, 100, 50, DbParams(boxThresh = 0.4f)).size)
    }

    @Test
    fun theBoxScoreIsTheMeanInsideTheBox() {
        val m = Map(100, 50)
        m.block(20, 10, 39, 19, 0.9f)
        m.block(40, 10, 59, 19, 0.4f) // above 0.3, so part of the same blob; mean about 0.65
        val b = DbPost.boxes(m.p, 100, 50, 100, 50).single()
        assertEquals(0.65f, b.score, 0.03f)
    }

    @Test
    fun tinyBlobsAndHairlinesAreDropped() {
        val m = Map(100, 50)
        m.block(5, 5, 6, 6, 0.95f) // 2 x 2
        m.block(10, 30, 70, 30, 0.95f) // 1 pixel high
        assertTrue(DbPost.boxes(m.p, 100, 50, 100, 50).isEmpty())
    }

    @Test
    fun separateBlobsAreSeparateBoxesAndDiagonalNeighboursJoin() {
        val m = Map(120, 60)
        m.block(10, 5, 59, 14, 0.9f)
        m.block(10, 35, 59, 44, 0.9f)
        assertEquals(2, DbPost.boxes(m.p, 120, 60, 120, 60).size)
        val joined = Map(60, 60)
        joined.block(5, 5, 14, 14, 0.9f)
        joined.block(15, 15, 24, 24, 0.9f) // touches the first only at a corner
        // One blob (its box is a poor fit, so only a zero box threshold keeps it), not two.
        assertEquals(1, DbPost.boxes(joined.p, 60, 60, 60, 60, DbParams(boxThresh = 0f)).size)
        assertTrue(DbPost.boxes(joined.p, 60, 60, 60, 60).isEmpty())
    }

    @Test
    fun aTiltedBarGivesATiltedBox() {
        val m = Map(200, 200)
        val ang = Math.toRadians(30.0)
        val ca = cos(ang).toFloat()
        val sa = sin(ang).toFloat()
        for (y in 0 until 200) for (x in 0 until 200) {
            val u = (x - 100) * ca + (y - 100) * sa
            val v = -(x - 100) * sa + (y - 100) * ca
            if (abs(u) <= 40f && abs(v) <= 6f) m.p[y * 200 + x] = 0.9f
        }
        val q = DbPost.boxes(m.p, 200, 200, 200, 200).single().quad
        // The long edge follows 30 degrees (y grows downwards, so the top edge runs down to the right).
        val angle = Math.toDegrees(kotlin.math.atan2((q.tr.y - q.tl.y).toDouble(), (q.tr.x - q.tl.x).toDouble()))
        assertEquals(30.0, angle, 3.0)
        assertTrue(q.width > 80f && q.height < 40f)
    }

    @Test
    fun boxesAreMappedToTheDestinationSizeAndClipped() {
        val m = Map(100, 50)
        m.block(0, 0, 99, 49, 0.9f) // the whole map
        val b = DbPost.boxes(m.p, 100, 50, 300, 200).single()
        for (p in b.quad.points) {
            assertTrue(p.x in 0f..300f)
            assertTrue(p.y in 0f..200f)
        }
        assertEquals(0f, b.quad.tl.x, 0f)
        assertEquals(300f, b.quad.br.x, 0f)
        assertEquals(200f, b.quad.br.y, 0f)
    }
}

package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.Pt
import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryTest {
    @Test
    fun theHullDropsInteriorAndCollinearPoints() {
        val pts = listOf(Pt(0f, 0f), Pt(4f, 0f), Pt(4f, 4f), Pt(0f, 4f), Pt(2f, 2f), Pt(2f, 0f), Pt(1f, 1f), Pt(0f, 4f))
        val hull = Geometry.convexHull(pts)
        assertEquals(setOf(Pt(0f, 0f), Pt(4f, 0f), Pt(4f, 4f), Pt(0f, 4f)), hull.toSet())
        assertEquals(4, hull.size)
    }

    @Test
    fun anAxisAlignedBoxIsItsOwnMinimumRectangle() {
        val r = Geometry.minAreaRect(listOf(Pt(10f, 5f), Pt(49f, 5f), Pt(49f, 14f), Pt(10f, 14f), Pt(30f, 9f)))
        assertEquals(39f, maxOf(r.width, r.height), 1e-3f)
        assertEquals(9f, r.shortSide, 1e-3f)
        assertEquals(29.5f, r.centre.x, 1e-3f)
        assertEquals(9.5f, r.centre.y, 1e-3f)
    }

    @Test
    fun aTiltedBarKeepsItsOwnLengthAndThickness() {
        val c = sqrt(0.5f)
        // A bar 20 long and 4 thick at 45 degrees, corners built from its axes.
        val u = Pt(c, c)
        val v = Pt(-c, c)
        fun at(a: Float, b: Float) = Pt(50f + u.x * a + v.x * b, 50f + u.y * a + v.y * b)
        val r = Geometry.minAreaRect(listOf(at(-10f, -2f), at(10f, -2f), at(10f, 2f), at(-10f, 2f)))
        assertEquals(20f, maxOf(r.width, r.height), 1e-3f)
        assertEquals(4f, r.shortSide, 1e-3f)
        // Corners are the four input corners.
        for (corner in r.corners()) assertTrue(listOf(at(-10f, -2f), at(10f, -2f), at(10f, 2f), at(-10f, 2f)).any { abs(it.x - corner.x) < 1e-3f && abs(it.y - corner.y) < 1e-3f })
    }

    @Test
    fun degenerateInputsGiveAFlatRectangleNotACrash() {
        val line = Geometry.minAreaRect(listOf(Pt(0f, 0f), Pt(9f, 0f), Pt(4f, 0f)))
        assertEquals(9f, maxOf(line.width, line.height), 1e-3f)
        assertEquals(0f, line.shortSide, 1e-3f)
        val dot = Geometry.minAreaRect(listOf(Pt(3f, 3f)))
        assertEquals(0f, dot.width, 0f)
        assertEquals(0f, dot.height, 0f)
    }

    @Test
    fun cornersAreOrderedTopLeftTopRightBottomRightBottomLeft() {
        val q = Geometry.orderCorners(listOf(Pt(10f, 40f), Pt(50f, 10f), Pt(10f, 10f), Pt(50f, 40f)))
        assertEquals(Pt(10f, 10f), q.tl)
        assertEquals(Pt(50f, 10f), q.tr)
        assertEquals(Pt(50f, 40f), q.br)
        assertEquals(Pt(10f, 40f), q.bl)
    }

    @Test
    fun aQuadKnowsItsSizeCentreAndWhetherItHoldsAPoint() {
        val q = Quad(Pt(0f, 0f), Pt(40f, 0f), Pt(40f, 10f), Pt(0f, 10f))
        assertEquals(40f, q.width, 1e-4f)
        assertEquals(10f, q.height, 1e-4f)
        assertEquals(Pt(20f, 5f), q.centre)
        assertTrue(q.contains(20f, 5f))
        assertTrue(q.contains(0.5f, 0.5f))
        assertTrue(!q.contains(41f, 5f))
        assertTrue(!q.contains(20f, -1f))
        val half = q.scaled(0.5f, 2f)
        assertEquals(Pt(20f, 20f), half.br)
        // Works for a tilted quad too.
        val tilted = Quad(Pt(10f, 0f), Pt(20f, 10f), Pt(10f, 20f), Pt(0f, 10f))
        assertTrue(tilted.contains(10f, 10f))
        assertTrue(!tilted.contains(1f, 1f))
    }
}

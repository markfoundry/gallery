package com.markfoundry.gallery.ml

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Test

class AlignmentTest {
    private fun assertPt(expected: Pt, actual: Pt, tol: Float = 1e-3f) {
        assertEquals(expected.x, actual.x, tol)
        assertEquals(expected.y, actual.y, tol)
    }

    @Test
    fun recoversAKnownSimilarityExactly() {
        val angle = 0.3
        val scale = 1.7f
        val t = Similarity((scale * cos(angle)).toFloat(), (scale * sin(angle)).toFloat(), 12f, -7f)
        val src = listOf(Pt(10f, 20f), Pt(40f, 22f), Pt(25f, 35f), Pt(14f, 50f), Pt(37f, 51f))
        val est = Alignment.estimate(src, src.map(t::apply))
        assertEquals(t.a, est.a, 1e-4f)
        assertEquals(t.b, est.b, 1e-4f)
        assertEquals(t.tx, est.tx, 1e-3f)
        assertEquals(t.ty, est.ty, 1e-3f)
        assertEquals(scale, est.scale, 1e-4f)
        assertEquals(0.3f, est.rotationRadians, 1e-4f)
    }

    @Test
    fun inverseUndoesTheTransform() {
        val t = Similarity(0.8f, -0.4f, 30f, 5f)
        val p = Pt(17f, -3f)
        assertPt(p, t.inverse().apply(t.apply(p)))
        assertPt(Pt(0f, 0f), Similarity.IDENTITY.inverse().apply(Pt(0f, 0f)))
    }

    @Test
    fun theTemplateMapsOntoItself() {
        val t = Alignment.estimate(Alignment.TEMPLATE_112, Alignment.TEMPLATE_112)
        assertEquals(1f, t.a, 1e-5f)
        assertEquals(0f, t.b, 1e-5f)
        assertEquals(0f, t.tx, 1e-3f)
        assertEquals(0f, t.ty, 1e-3f)
    }

    @Test
    fun aRotatedScaledFaceLandsOnTheTemplate() {
        // The template moved into a photo: rotated 90 degrees, three times bigger, shifted.
        val into = Similarity((3 * cos(PI / 2)).toFloat(), (3 * sin(PI / 2)).toFloat(), 900f, 400f)
        val l = Alignment.TEMPLATE_112.map(into::apply)
        val landmarks = Landmarks(l[0], l[1], l[2], l[3], l[4])
        val t = Alignment.toCrop(landmarks)
        for (i in 0 until 5) assertPt(Alignment.TEMPLATE_112[i], t.apply(landmarks.toList()[i]), 1e-2f)
        assertEquals(1f / 3f, t.scale, 1e-4f)
    }

    @Test
    fun leastSquaresWithNoiseStaysClose() {
        val s = Synth(3)
        val t = Similarity(2f, 0.5f, -10f, 20f)
        val src = List(20) { Pt(s.rnd.nextFloat() * 100, s.rnd.nextFloat() * 100) }
        val dst = src.map { t.apply(it).let { p -> Pt(p.x + (s.rnd.nextFloat() - 0.5f) * 0.2f, p.y + (s.rnd.nextFloat() - 0.5f) * 0.2f) } }
        val est = Alignment.estimate(src, dst)
        assertEquals(2f, est.a, 0.01f)
        assertEquals(0.5f, est.b, 0.01f)
    }

    @Test
    fun warpMovesAPixelWhereTheTransformSays() {
        val img = ArgbImage(50, 50, IntArray(2500) { 0xFF000000.toInt() })
        img.pixels[10 * 50 + 20] = 0xFFFFFFFF.toInt()
        // Shift by (+5, +7): the white pixel at (20, 10) moves to (25, 17).
        val out = Alignment.warp(img, Similarity(1f, 0f, 5f, 7f), 50, 50)
        assertEquals(0xFFFFFFFF.toInt(), out[25, 17])
        assertEquals(0xFF000000.toInt(), out[20, 10])
    }

    @Test
    fun warpIsBlackOutsideTheSourceAndBilinearInside() {
        val img = ArgbImage(2, 1, intArrayOf(0xFF000000.toInt(), 0xFFC8C8C8.toInt()))
        // Halfway between the two pixels.
        assertEquals(100, Alignment.sample(img, 0.5f, 0f) and 0xFF)
        val out = Alignment.warp(img, Similarity(1f, 0f, 100f, 100f), 10, 10)
        assertEquals(0, out.pixels.count { (it and 0xFFFFFF) != 0 })
    }
}

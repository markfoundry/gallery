package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.ArgbImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetPrepTest {
    private fun solid(w: Int, h: Int, argb: Int) = ArgbImage(w, h, IntArray(w * h) { argb })

    @Test
    fun sidesAreMultiplesOf32WithTheLongSideAtMostTheLimit() {
        // 1600 x 1200 at limit 960: ratio 0.6, 960 x 720; 720 / 32 = 22.5 rounds to even (22), as Python's round does.
        assertEquals(DetPlan(960, 704), DetPrep.plan(1600, 1200, 960))
        // 1080 x 2400: ratio 0.4, 432 x 960; 432 / 32 = 13.5 rounds to 14 (even).
        assertEquals(DetPlan(448, 960), DetPrep.plan(1080, 2400, 960))
        // A small image is not enlarged: 300 / 32 = 9.375 -> 9, 200 / 32 = 6.25 -> 6.
        assertEquals(DetPlan(288, 192), DetPrep.plan(300, 200, 960))
        // Never below one 32 cell.
        assertEquals(DetPlan(32, 32), DetPrep.plan(10, 12, 960))
        assertEquals(DetPlan(32, 960), DetPrep.plan(20, 4000, 960))
    }

    @Test
    fun theTensorIsPlanarWithBgrNormalisedByImageNetMeanAndStd() {
        // Pure red. Paddle feeds BGR and applies mean/std by channel index, so plane 0 is blue.
        val red = 0xFFFF0000.toInt()
        val t = DetPrep.tensor(solid(64, 64, red), DetPlan(32, 32))
        assertEquals(3 * 32 * 32, t.size)
        assertEquals((0f - 0.485f) / 0.229f, t[0], 1e-4f)
        assertEquals((0f - 0.456f) / 0.224f, t[32 * 32], 1e-4f)
        assertEquals((1f - 0.406f) / 0.225f, t[2 * 32 * 32], 1e-4f)
        // Every pixel of a solid image is the same.
        assertEquals(t[0], t[32 * 32 - 1], 0f)
    }

    @Test
    fun resizingAveragesNeighboursWithPixelCentreAlignment() {
        // Two columns 0 and 200 into one: the sample sits between them (OpenCV's INTER_LINEAR).
        val img = ArgbImage(2, 2, intArrayOf(0xFF000000.toInt(), 0xFFC8C8C8.toInt(), 0xFF000000.toInt(), 0xFFC8C8C8.toInt()))
        val t = DetPrep.tensor(img, DetPlan(1, 1))
        val gray = 100f / 255f
        assertEquals((gray - 0.485f) / 0.229f, t[0], 2e-2f)
        assertTrue(t.all { it.isFinite() })
    }

    @Test
    fun anArrayGivenInIsFilledInPlaceWhateverItHeldBeforeAndMustBeTheExactSize() {
        val plan = DetPlan(32, 32)
        val fresh = DetPrep.tensor(solid(64, 64, 0xFF336699.toInt()), plan)
        val reused = FloatArray(DetPrep.size(plan)) { Float.NaN }
        assertTrue(DetPrep.tensor(solid(64, 64, 0xFF336699.toInt()), plan, reused) === reused)
        assertTrue("every element is written, so a pooled array needs no clearing", fresh.contentEquals(reused))
        try {
            DetPrep.tensor(solid(64, 64, 0), plan, FloatArray(10))
            org.junit.Assert.fail("a wrong size is refused")
        } catch (_: IllegalArgumentException) {
        }
    }
}

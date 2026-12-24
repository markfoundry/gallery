package com.markfoundry.gallery.ui.editor

import com.markfoundry.gallery.edit.Aspect
import com.markfoundry.gallery.edit.Geometry
import com.markfoundry.gallery.edit.GeometryMath
import com.markfoundry.gallery.edit.GeometryPlan
import com.markfoundry.gallery.edit.NormRect
import com.markfoundry.gallery.edit.SourceFrame
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CropMathTest {
    private val uw = 4000
    private val uh = 3000
    private val w = 1000.0
    private val h = 900.0
    private val margin = 24.0
    private val frame = SourceFrame(uw, uh)

    private fun near(a: Double, b: Double, tol: Double = 1e-6) = assertTrue("$a vs $b", abs(a - b) <= tol)

    @Test
    fun restFitsTheCropAndPutsItsCornersOnTheFrame() {
        val g = Geometry(crop = NormRect(0.1f, 0.2f, 0.7f, 0.9f))
        val p = CropMath.rest(g, uw, uh, w, h, margin)
        near(p.frame.cx, w / 2)
        near(p.frame.cy, h / 2)
        assertTrue(p.frame.width <= w - 2 * margin + 1e-6 && p.frame.height <= h - 2 * margin + 1e-6)
        val (x0, y0) = p.toScreen(0.1 * uw, 0.2 * uh)
        val (x1, y1) = p.toScreen(0.7 * uw, 0.9 * uh)
        near(x0, p.frame.l, 1e-3); near(y0, p.frame.t, 1e-3); near(x1, p.frame.r, 1e-3); near(y1, p.frame.b, 1e-3)
        // Screen and picture map both ways.
        val (ux, uy) = p.toUpright(x0, y0)
        near(ux, 0.1 * uw, 1e-3); near(uy, 0.2 * uh, 1e-3)
    }

    @Test
    fun theFrameShowsExactlyWhatTheEngineWouldSave() {
        for (g in listOf(
            Geometry(),
            Geometry(crop = NormRect(0.2f, 0.1f, 0.8f, 0.6f)),
            Geometry(straighten = 10f),
            Geometry(crop = NormRect(0.1f, 0.1f, 0.6f, 0.9f), straighten = -23.5f),
        )) {
            val p = CropMath.rest(g, uw, uh, w, h, margin)
            val crop = CropMath.cropOf(p, uw, uh)
            // The engine maps the output's outer corners to these points of the photo (orientation 1: stored = upright).
            val original = GeometryMath.plan(frame, g)
            val again = GeometryMath.plan(frame, g.copy(crop = crop))
            for ((fx, fy) in listOf(0.0 to 0.0, 1.0 to 0.0, 0.0 to 1.0, 1.0 to 1.0)) {
                fun corner(plan: GeometryPlan): Pair<Double, Double> {
                    val x = fx * plan.outWidth - 0.5
                    val y = fy * plan.outHeight - 0.5
                    return plan.toStored.x(x, y) to plan.toStored.y(x, y)
                }
                val (ax, ay) = corner(original)
                val (bx, by) = corner(again)
                near(ax, bx, 3.0); near(ay, by, 3.0)
                // And the frame corner on screen is that point of the photo.
                val (sx, sy) = p.toScreen(ax, ay)
                near(sx, p.frame.l + fx * p.frame.width, 1.0); near(sy, p.frame.t + fy * p.frame.height, 1.0)
            }
            // A crop taken from the frame never needs zooming: the cover scale is 1.
            val cw = crop.width.toDouble() * uw
            val ch = crop.height.toDouble() * uh
            val cover = GeometryMath.coverScale(cw, ch, (crop.left + crop.right) / 2.0 * uw, (crop.top + crop.bottom) / 2.0 * uh, uw.toDouble(), uh.toDouble(), Math.toRadians(g.straighten.toDouble()))
            near(cover, 1.0, 1e-3)
        }
    }

    @Test
    fun aLockedCornerDragKeepsTheRatioAndTheFrameCovered() {
        val g = Geometry(aspect = Aspect.SQUARE, crop = GeometryMath.aspectCrop(Aspect.SQUARE, uw, uh, NormRect.FULL), straighten = 8f)
        val start = CropMath.rest(g, uw, uh, w, h, margin)
        val p = CropMath.dragHandle(start, CropHandle.TOP_LEFT, 120.0, 40.0, 1.0, 72.0, uw, uh, w, h)
        near(p.frame.width, p.frame.height, 1e-6)
        // The opposite corner stays.
        near(p.frame.r, start.frame.r); near(p.frame.b, start.frame.b)
        assertTrue(CropMath.covered(p, uw, uh, w, h))
        // Dragging outward cannot leave the picture.
        val out = CropMath.dragHandle(start, CropHandle.TOP_LEFT, -2000.0, -2000.0, 1.0, 72.0, uw, uh, w, h)
        assertTrue(CropMath.covered(out, uw, uh, w, h))
    }

    @Test
    fun aFreeEdgeDragSlidesAndStopsAtTheMinimum() {
        val start = CropMath.rest(Geometry(), uw, uh, w, h, margin)
        val p = CropMath.dragHandle(start, CropHandle.RIGHT, -5000.0, 0.0, null, 72.0, uw, uh, w, h)
        near(p.frame.width, 72.0, 1e-6)
        near(p.frame.l, start.frame.l)
        // A corner pushed out past the photo still moves along the edge that has room.
        val smaller = CropMath.dragHandle(start, CropHandle.TOP_LEFT, 200.0, 200.0, null, 72.0, uw, uh, w, h)
        val slid = CropMath.dragHandle(smaller, CropHandle.TOP_LEFT, -50.0, -5000.0, null, 72.0, uw, uh, w, h)
        near(slid.frame.l, smaller.frame.l - 50, 1e-3)
        assertTrue(slid.frame.t < smaller.frame.t)
        assertTrue(CropMath.covered(slid, uw, uh, w, h))
    }

    @Test
    fun movingThePhotoStopsAtItsEdge() {
        val g = Geometry(crop = NormRect(0.3f, 0.3f, 0.6f, 0.6f))
        val start = CropMath.rest(g, uw, uh, w, h, margin)
        val p = CropMath.move(start, 100_000.0, 0.0, uw, uh, w, h)
        // The photo's left edge has reached the frame's left edge.
        val (x0, _) = p.toScreen(0.0, 0.0)
        near(x0, p.frame.l, 1.0)
        assertEquals(0.0, CropMath.cropOf(p, uw, uh).left.toDouble(), 1e-3)
    }

    @Test
    fun aSteepStraightenNeverLeavesACropTheEditWouldTrim() {
        // A long thin crop at 35 degrees, moved until the turned frame meets the bottom: unturned, it would stick out left.
        val g = Geometry(crop = NormRect(0.05f, 0.48f, 0.95f, 0.52f), straighten = 35f)
        val start = CropMath.rest(g, uw, uh, w, h, margin)
        val p = CropMath.move(start, 5000.0, 0.0, uw, uh, w, h)
        val crop = CropMath.cropOf(p, uw, uh)
        val stored = crop.clamped()
        assertTrue(CropMath.covered(p, uw, uh, w, h))
        // Within the half-pixel slack (about two photo pixels); without the check it is off by 7%.
        for ((a, b) in listOf(crop.left to stored.left, crop.top to stored.top, crop.right to stored.right, crop.bottom to stored.bottom)) {
            near(a.toDouble(), b.toDouble(), 1e-3)
        }
        assertTrue(p.ox > start.ox)
    }

    @Test
    fun pinchStopsAtSixtyFourPixelsAndAtTheEdges() {
        val start = CropMath.rest(Geometry(), uw, uh, w, h, margin)
        val tight = CropMath.zoom(start, 1000.0, uw, uh, w, h)
        val c = CropMath.cropOf(tight, uw, uh)
        assertTrue(c.height * uh >= CropMath.MIN_CROP_PX - 1)
        val wide = CropMath.zoom(start, 0.1, uw, uh, w, h)
        assertTrue(CropMath.covered(wide, uw, uh, w, h))
        near(wide.k, start.k, 1e-3)
    }

    @Test
    fun handlesAreFoundCornersFirst() {
        val f = Box(100.0, 100.0, 500.0, 400.0)
        assertEquals(CropHandle.TOP_LEFT, CropMath.handleAt(f, 110.0, 95.0, 24.0))
        assertEquals(CropHandle.RIGHT, CropMath.handleAt(f, 505.0, 250.0, 24.0))
        assertEquals(CropHandle.BOTTOM, CropMath.handleAt(f, 300.0, 410.0, 24.0))
        assertNull(CropMath.handleAt(f, 300.0, 250.0, 24.0))
        assertNull(CropMath.handleAt(f, 700.0, 250.0, 24.0))
    }

    @Test
    fun theOriginalChipLocksThePhotosOwnShape() {
        assertEquals(4.0 / 3.0, CropMath.lockedRatio(Aspect.ORIGINAL, uw, uh)!!, 1e-9)
        assertNull(CropMath.lockedRatio(Aspect.FREE, uw, uh))
        assertEquals(9.0 / 16.0, CropMath.lockedRatio(Aspect.R9_16, uw, uh)!!, 1e-6)
    }

    @Test
    fun settlingInterpolatesEveryPartOfThePose() {
        val a = CropMath.rest(Geometry(), uw, uh, w, h, margin)
        val b = CropMath.rest(Geometry(crop = NormRect(0.2f, 0.2f, 0.5f, 0.5f)), uw, uh, w, h, margin)
        assertEquals(a, a.lerp(b, 0.0))
        val end = a.lerp(b, 1.0)
        near(end.k, b.k); near(end.ox, b.ox); near(end.frame.l, b.frame.l)
    }
}

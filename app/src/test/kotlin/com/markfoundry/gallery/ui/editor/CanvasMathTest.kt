package com.markfoundry.gallery.ui.editor

import com.markfoundry.gallery.edit.EditOp
import com.markfoundry.gallery.edit.EditStack
import com.markfoundry.gallery.edit.GeometryMath
import com.markfoundry.gallery.edit.Renderer
import com.markfoundry.gallery.edit.SourceFrame
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasMathTest {
    private fun near(a: Float, b: Float, tol: Float = 1e-3f) = assertTrue("$a vs $b", abs(a - b) <= tol)

    @Test
    fun theImageIsFittedAndCentred() {
        val v = CanvasView(1000f, 800f, 400, 400)
        assertEquals(2f, v.fit)
        val (l, t, r, b) = v.imageBounds().toList()
        near(l, 100f); near(t, 0f); near(r, 900f); near(b, 800f)
    }

    @Test
    fun screenAndImageMapBothWaysWithZoomAndPan() {
        val v = CanvasView(1000f, 800f, 1600, 1200, zoom = 2.5f, panX = 40f, panY = -30f)
        for ((x, y) in listOf(0f to 0f, 800f to 600f, 1599f to 1199f)) {
            val (sx, sy) = v.toScreen(x, y)
            val (ix, iy) = v.toImage(sx, sy)
            near(ix, x); near(iy, y)
        }
    }

    @Test
    fun pinchKeepsThePointUnderTheFingers() {
        val v = CanvasView(1000f, 800f, 1600, 1200, zoom = 1.5f)
        val c = 700f to 300f
        val before = v.toImage(c.first, c.second)
        val after = v.transformed(c.first, c.second, 1.6f, 0f, 0f)
        val now = after.toImage(c.first, c.second)
        near(before.first, now.first, 0.05f); near(before.second, now.second, 0.05f)
        assertEquals(2.4f, after.zoom, 1e-4f)
    }

    @Test
    fun zoomStaysInRangeAndTheImageCannotBeDraggedAway() {
        val v = CanvasView(1000f, 800f, 1600, 1200)
        assertEquals(1f, v.transformed(500f, 400f, 0.2f, 0f, 0f).zoom)
        assertEquals(CanvasView.MAX_ZOOM, v.transformed(500f, 400f, 100f, 0f, 0f).zoom)
        // Unzoomed, the picture stays put.
        val moved = v.transformed(500f, 400f, 1f, 300f, 200f)
        assertEquals(0f, moved.panX); assertEquals(0f, moved.panY)
        // Zoomed 2x, a 1000 x 750 picture is 2000 x 1500: half the overflow is the most it can move.
        val z = v.transformed(500f, 400f, 2f, 5000f, 5000f)
        assertEquals(500f, z.panX); assertEquals(350f, z.panY)
    }

    @Test
    fun markupLandsOnThePictureWhereverTheEditTurnedIt() {
        val frame = SourceFrame(3000, 2000, orientation = 6)
        val state = listOf(EditOp.Rotate(1), EditOp.Flip, EditOp.Straighten(7f)).fold(EditStack()) { s, op -> s.push(op) }.state
        val plan = Renderer.plan(state, frame, 300, 200, outScale = 0.1)
        // The canvas shows a proxy at half the plan's size.
        val view = CanvasView(900f, 700f, plan.width / 2, plan.height / 2, zoom = 1.7f, panX = 12f, panY = 8f)
        val m = MarkMapping(view, plan.toOutput, frame.orientedWidth, frame.orientedHeight, plan.width)
        for ((x, y) in listOf(0.5f to 0.5f, 0.3f to 0.6f, 0.62f to 0.41f)) {
            val (sx, sy) = m.toScreen(x, y)
            val (nx, ny) = m.toNormalized(sx, sy)
            near(nx, x, 1e-4f); near(ny, y, 1e-4f)
        }
        // Screen pixels per oriented pixel: output scale 0.1 times the straighten zoom, the proxy halves it, the view
        // fits and zooms.
        val cover = GeometryMath.plan(frame, state.geometry, 0.1).coverScale
        assertTrue(cover > 1.0)
        near(m.screenPerOriented, (0.1 * cover * 0.5 * view.scale).toFloat(), 1e-3f)
        assertEquals(2000, m.shortSide)
    }
}

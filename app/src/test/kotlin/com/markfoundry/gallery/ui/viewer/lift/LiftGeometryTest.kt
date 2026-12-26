package com.markfoundry.gallery.ui.viewer.lift

import androidx.compose.animation.core.exponentialDecay
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.markfoundry.gallery.ui.theme.MotionTokens
import com.markfoundry.gallery.ui.viewer.ZoomState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiftGeometryTest {
    // A 1080 x 2000 screen with a 4:3 landscape photo fitted across it: 1080 x 810.
    private val cw = 1080f
    private val ch = 2000f
    private val pw = 1080f
    private val ph = 810f

    @Test
    fun aPressInTheLayerIsAFractionOfThePhoto() {
        assertEquals(LiftPoint(0.25f, 0.5f), LiftGeometry.press(270f, 405f, pw, ph))
        assertNull(LiftGeometry.press(-1f, 10f, pw, ph))
        assertNull(LiftGeometry.press(10f, 811f, pw, ph))
        assertNull(LiftGeometry.press(1f, 1f, 0f, 0f))
    }

    @Test
    fun theSlopShrinksWithTheZoomBecauseTheLayerIsZoomed() {
        // 24 dp at 3x density: 72 px on the screen; at 1x that is 72 / 1080 of the long side.
        assertEquals(72f / 1080f, LiftGeometry.slopOfLong(72f, 1f, pw, ph), 1e-6f)
        assertEquals(72f / 4f / 1080f, LiftGeometry.slopOfLong(72f, 4f, pw, ph), 1e-6f)
        assertEquals("a scale under 1 (a rubber band) does not grow it", 72f / 1080f, LiftGeometry.slopOfLong(72f, 0.8f, pw, ph), 1e-6f)
    }

    private fun zoomState() = ZoomState(exponentialDecay(), MotionTokens(reduced = true)).also {
        it.container = Size(cw, ch)
        it.imageSize = Size(4000f, 3000f)
    }

    private fun screenOf(z: ZoomState, u: Float, v: Float) =
        LiftGeometry.toScreen(u, v, z.container.width, z.container.height, z.content.width, z.content.height, z.scale, z.offset.x, z.offset.y)

    @Test
    fun aPointUnderThePinchStaysUnderItAsTheViewersOwnZoomStateMovesTheLayer() {
        val z = zoomState()
        // At rest the photo's point (0.5, 0.5) is the middle of the container.
        assertEquals(cw / 2, screenOf(z, 0.5f, 0.5f).x, 1e-3f)
        assertEquals(ch / 2, screenOf(z, 0.5f, 0.5f).y, 1e-3f)
        // A pinch whose focal point is over the point (0.55, 0.45) of the photo, with a bit of pan on the way.
        val start = screenOf(z, 0.55f, 0.45f)
        var focal = Offset(start.x - cw / 2, start.y - ch / 2)
        z.transform(focal, Offset(12f, -8f), 3f)
        assertEquals(3f, z.scale, 1e-4f)
        var now = screenOf(z, 0.55f, 0.45f)
        assertEquals(start.x + 12f, now.x, 1e-2f)
        assertEquals(start.y - 8f, now.y, 1e-2f)
        // A second pinch about wherever the point is now, without a pan: the point stays where it is.
        val before = now
        focal = Offset(before.x - cw / 2, before.y - ch / 2)
        z.transform(focal, Offset.Zero, 1.5f)
        now = screenOf(z, 0.55f, 0.45f)
        assertEquals(before.x, now.x, 1e-2f)
        assertEquals(before.y, now.y, 1e-2f)
        // And a pure pan moves it by exactly the pan.
        z.transform(Offset.Zero, Offset(-20f, 15f), 1f)
        val panned = screenOf(z, 0.55f, 0.45f)
        assertEquals(before.x - 20f, panned.x, 1e-2f)
        assertEquals(before.y + 15f, panned.y, 1e-2f)
    }

    @Test
    fun theSubjectsBoxFollowsTheZoomedLayerOnTheScreen() {
        val z = zoomState()
        z.transform(Offset.Zero, Offset.Zero, 2f)
        val a = screenOf(z, 0.25f, 0.25f)
        val b = screenOf(z, 0.75f, 0.75f)
        // Half the photo is half the zoomed layer: twice what it was at rest, which is half the fitted size.
        assertEquals(0.5f * 2f * z.content.width, b.x - a.x, 1e-2f)
        assertEquals(0.5f * 2f * z.content.height, b.y - a.y, 1e-2f)
        assertEquals("the middle stays in the middle", cw / 2, (a.x + b.x) / 2, 1e-2f)
    }

    private fun origin(box: LiftBox, rowW: Float = 400f, rowH: Float = 96f) =
        LiftGeometry.rowOrigin(box, rowW, rowH, containerW = 1080f, containerH = 2000f, margin = 24f, gap = 24f, topInset = 200f, bottomInset = 300f)

    @Test
    fun theRowSitsUnderTheSubjectCentredOnIt() {
        val o = origin(LiftBox(300f, 700f, 700f, 1100f))
        assertEquals(500f - 200f, o.x, 1e-3f)
        assertEquals(1100f + 24f, o.y, 1e-3f)
    }

    @Test
    fun theRowStaysInsideTheSidesOfTheScreen() {
        assertEquals(24f, origin(LiftBox(0f, 700f, 100f, 1100f)).x, 1e-3f)
        assertEquals(1080f - 400f - 24f, origin(LiftBox(980f, 700f, 1080f, 1100f)).x, 1e-3f)
    }

    @Test
    fun theRowGoesAboveWhenThereIsNoRoomBelow() {
        val o = origin(LiftBox(300f, 1300f, 700f, 1650f))
        assertEquals(1300f - 24f - 96f, o.y, 1e-3f)
    }

    @Test
    fun aSubjectThatFillsTheScreenGetsTheRowOverItsLowerPart() {
        val o = origin(LiftBox(0f, 150f, 1080f, 1850f))
        assertTrue(o.y >= 200f)
        assertTrue(o.y + 96f <= 2000f - 300f)
    }
}

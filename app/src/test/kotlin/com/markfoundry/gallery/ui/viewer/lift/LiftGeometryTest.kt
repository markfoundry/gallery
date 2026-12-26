package com.markfoundry.gallery.ui.viewer.lift

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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

    @Test
    fun aPointOfThePhotoGoesToTheScreenAndBackAtAnyZoomAndPan() {
        for (scale in listOf(1f, 2f, 3.5f, 6f)) {
            for ((ox, oy) in listOf(0f to 0f, 120f to -80f, -300f to 150f)) {
                for ((u, v) in listOf(0.5f to 0.5f, 0.1f to 0.9f, 0.77f to 0.33f)) {
                    val s = LiftGeometry.toScreen(u, v, cw, ch, pw, ph, scale, ox, oy)
                    val back = LiftGeometry.toPhoto(s.x, s.y, cw, ch, pw, ph, scale, ox, oy)
                    // Off the photo only when it was zoomed past the screen; that is what null says, and the point is still the same one.
                    assertNotNull("scale $scale pan $ox,$oy point $u,$v", back)
                    assertEquals(u, back!!.x, 1e-4f)
                    assertEquals(v, back.y, 1e-4f)
                }
            }
        }
    }

    @Test
    fun aPressInTheLayerLandsWhereTheScreenModelSaysItIs() {
        // Compose maps a finger on the screen into the zoomed layer: local = (screen - centre - offset) / scale + content / 2.
        val scale = 3f
        val ox = 200f
        val oy = -100f
        val sx = 700f
        val sy = 900f
        val localX = (sx - cw / 2 - ox) / scale + pw / 2
        val localY = (sy - ch / 2 - oy) / scale + ph / 2
        val pressed = LiftGeometry.press(localX, localY, pw, ph)!!
        val viaScreen = LiftGeometry.toPhoto(sx, sy, cw, ch, pw, ph, scale, ox, oy)!!
        assertEquals(viaScreen.x, pressed.x, 1e-4f)
        assertEquals(viaScreen.y, pressed.y, 1e-4f)
    }

    @Test
    fun aScreenPointOffThePhotoIsNotOnIt() {
        assertNull(LiftGeometry.toPhoto(500f, 100f, cw, ch, pw, ph, 1f, 0f, 0f)) // above the fitted photo
        assertNull(LiftGeometry.toPhoto(500f, 1000f, cw, ch, pw, ph, 0f, 0f, 0f))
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

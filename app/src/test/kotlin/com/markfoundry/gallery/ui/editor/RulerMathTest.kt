package com.markfoundry.gallery.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RulerMathTest {
    private val adjust = RulerSpec.Signed
    private val straighten = RulerSpec.Straighten

    @Test
    fun draggingLeftRaisesTheValueAndSnapsToTheStep() {
        // 2 px per unit: 100 px to the left is +50.
        assertEquals(50f, RulerMath.dragged(0f, -100f, 2f, adjust))
        assertEquals(-50f, RulerMath.dragged(0f, 100f, 2f, adjust))
        // Straighten moves in half degrees.
        assertEquals(1.5f, RulerMath.dragged(0f, -10.5f, 8f, straighten))
        // Clamped to the range.
        assertEquals(100f, RulerMath.dragged(90f, -1000f, 2f, adjust))
        assertEquals(-45f, RulerMath.dragged(0f, 10_000f, 8f, straighten))
    }

    @Test
    fun straightenHasAHalfDegreeMagneticStopAtZero() {
        assertEquals(0f, RulerMath.snap(0.4f, straighten))
        assertEquals(0f, RulerMath.snap(-0.5f, straighten))
        assertEquals(1f, RulerMath.snap(0.76f, straighten))
        // Adjust has no magnet: 1 is 1.
        assertEquals(1f, RulerMath.snap(1f, adjust))
        // A single step (D-pad, TalkBack) leaves 0 even though half a degree is inside the magnet.
        assertEquals(0.5f, RulerMath.snap(0f + straighten.step, straighten, magnet = false))
        assertEquals(-0.5f, RulerMath.snap(0f - straighten.step, straighten, magnet = false))
    }

    @Test
    fun aTickIsFeltWhenItReachesTheMarkAndZeroIsFirmer() {
        assertEquals(RulerFeel.TICK, RulerMath.feel(4f, 5f, adjust))
        assertEquals(RulerFeel.NONE, RulerMath.feel(5f, 6f, adjust))
        assertEquals(RulerFeel.TICK, RulerMath.feel(6f, 5f, adjust))
        assertEquals(RulerFeel.TICK, RulerMath.feel(11f, 4f, adjust))
        assertEquals(RulerFeel.ZERO, RulerMath.feel(3f, 0f, adjust))
        assertEquals(RulerFeel.NONE, RulerMath.feel(7f, 7f, adjust))
        // Straighten ticks every degree, the same both ways.
        assertEquals(RulerFeel.TICK, RulerMath.feel(0.5f, 1f, straighten))
        assertEquals(RulerFeel.TICK, RulerMath.feel(-0.5f, -1f, straighten))
        assertEquals(RulerFeel.NONE, RulerMath.feel(1f, 1.5f, straighten))
        assertEquals(RulerFeel.ZERO, RulerMath.feel(-1.5f, 0f, straighten))
    }

    @Test
    fun ticksAndMajorTicksForDrawing() {
        assertEquals(listOf(-10f, -5f, 0f, 5f, 10f), RulerMath.ticks(-12f, 12f, adjust))
        assertEquals(listOf(95f, 100f), RulerMath.ticks(93f, 140f, adjust))
        assertTrue(RulerMath.isMajor(25f, adjust))
        assertFalse(RulerMath.isMajor(20f, adjust))
        assertTrue(RulerMath.isMajor(-5f, straighten))
        assertEquals(199, adjust.a11ySteps)
        assertEquals(179, straighten.a11ySteps)
    }

    @Test
    fun valuesReadTheWayTheDesignWritesThem() {
        assertEquals("+24", RulerMath.signed(24f))
        assertEquals("-3.5", RulerMath.signed(-3.5f))
        assertEquals("0", RulerMath.signed(0f))
        assertEquals("3", RulerMath.number(3f))
        assertEquals("plus 24", RulerMath.spoken(24f))
        assertEquals("minus 3.5", RulerMath.spoken(-3.5f))
    }
}

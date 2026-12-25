package com.markfoundry.gallery.ml.cutout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompositingTest {
    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b
    private fun a(c: Int) = c ushr 24
    private fun r(c: Int) = (c shr 16) and 0xFF
    private fun g(c: Int) = (c shr 8) and 0xFF
    private fun b(c: Int) = c and 0xFF
    private fun near(expected: Int, actual: Int, tolerance: Int) = assertTrue("expected $expected +- $tolerance, got $actual", kotlin.math.abs(expected - actual) <= tolerance)

    @Test
    fun theMatteScalesTheAlphaAndKeepsTheColour() {
        val c = Compositing.withMatte(argb(255, 10, 20, 30), 128)
        assertEquals(128, a(c))
        assertEquals(argb(128, 10, 20, 30), c)
        assertEquals(100, a(Compositing.withMatte(argb(100, 1, 2, 3), 255)))
        // Privacy: nothing of the old background stays under a transparent pixel, not even its colour.
        assertEquals(0, Compositing.withMatte(argb(255, 1, 2, 3), 0))
        // A half-transparent source under a half matte is a quarter.
        near(64, a(Compositing.withMatte(argb(128, 0, 0, 0), 128)), 1)
    }

    @Test
    fun aPixelTooFaintToSeeIsBlankNotJustTransparent() {
        val min = Compositing.MIN_ALPHA
        val photo = argb(255, 10, 20, 30)
        for (matte in 0 until min) assertEquals("matte $matte", 0, Compositing.withMatte(photo, matte))
        assertEquals(argb(min, 10, 20, 30), Compositing.withMatte(photo, min))
        // The same for a photo with an alpha of its own: 10 x 80 / 255 rounds to 3, which is below the minimum.
        assertEquals(0, Compositing.withMatte(argb(10, 1, 2, 3), 80))
        // A photo pixel that is transparent already keeps no colour either.
        assertEquals(0, Compositing.withMatte(argb(0, 200, 100, 50), 255))
        assertEquals(0, Compositing.withMatte(argb(min - 1, 200, 100, 50), 255))
    }

    @Test
    fun aRowIsMaskedPixelByPixel() {
        val row = IntArray(4) { argb(255, 200, 100, 50) }
        val matte = byteArrayOf(0, 85, 170.toByte(), 255.toByte(), 9)
        Compositing.applyMatteRow(row, 4, matte, 0)
        assertEquals(listOf(0, 85, 170, 255), row.map(::a))
        assertEquals(0, row[0]) // a masked-out pixel keeps no colour
        assertTrue(row.drop(1).all { r(it) == 200 && g(it) == 100 && b(it) == 50 })
        // An offset reads the matte further along (the last value is the 5th).
        val shifted = IntArray(1) { argb(255, 1, 1, 1) }
        Compositing.applyMatteRow(shifted, 1, matte, 4)
        assertEquals(9, a(shifted[0]))
    }

    @Test
    fun anOpaqueSourceCoversAndATransparentOneShowsWhatIsBehind() {
        val red = argb(255, 255, 0, 0)
        val white = argb(255, 255, 255, 255)
        assertEquals(red, Compositing.over(red, white))
        assertEquals(white, Compositing.over(argb(0, 255, 0, 0), white))
    }

    @Test
    fun aFaintPixelWithNothingBehindItLeavesNothing() {
        val min = Compositing.MIN_ALPHA
        // Over an empty background a faint subject pixel used to come back unchanged, colour and all.
        for (alpha in 0 until min) assertEquals("alpha $alpha", 0, Compositing.over(argb(alpha, 9, 8, 7), 0))
        assertEquals(argb(min, 9, 8, 7), Compositing.over(argb(min, 9, 8, 7), 0))
        // A transparent source over a faint background, or over one with colour left in it: still nothing.
        assertEquals(0, Compositing.over(0, argb(min - 1, 1, 2, 3)))
        assertEquals(0, Compositing.over(argb(min - 1, 5, 5, 5), argb(0, 1, 2, 3)))
        assertEquals(0, Compositing.over(argb(min - 1, 5, 5, 5), argb(min - 1, 1, 2, 3)))
        // A source below the minimum shows the background through, as an empty one does.
        val white = argb(255, 255, 255, 255)
        assertEquals(white, Compositing.over(argb(min - 1, 9, 9, 9), white))
    }

    @Test
    fun halfCoverageBlendsWithTheBackground() {
        val half = argb(128, 255, 0, 0)
        val onWhite = Compositing.over(half, argb(255, 255, 255, 255))
        assertEquals(255, a(onWhite))
        assertEquals(255, r(onWhite))
        near(127, g(onWhite), 1)
        val onBlack = Compositing.over(half, argb(255, 0, 0, 0))
        near(128, r(onBlack), 1)
        assertEquals(0, g(onBlack))
    }

    @Test
    fun overATransparentBackgroundKeepsTheSourceAndTwoHalvesMakeThreeQuarters() {
        val half = argb(128, 10, 200, 30)
        assertEquals(half, Compositing.over(half, 0))
        val two = Compositing.over(half, half)
        near(192, a(two), 1)
        near(10, r(two), 1)
        near(200, g(two), 1)
    }

    @Test
    fun theCutOutShowsTheCheckerboardThroughItsSoftEdge() {
        val light = argb(255, 0xF0, 0xF0, 0xF0)
        val dark = argb(255, 0xC8, 0xC8, 0xC8)
        val cell = 8
        val subject = Compositing.withMatte(argb(255, 255, 0, 0), 128)
        val over = { x: Int, y: Int -> Compositing.over(subject, Checkerboard.colorAt(x, y, cell, light, dark)) }
        // Same subject pixel over a light and a dark square: the green channel (255 * 0.498 of the background) differs.
        assertNotEquals(over(0, 0), over(cell, 0))
        assertTrue(g(over(0, 0)) > g(over(cell, 0)))
        // A fully transparent pixel is just the checkerboard; a fully opaque one hides it.
        assertEquals(light, Compositing.over(0, Checkerboard.colorAt(0, 0, cell, light, dark)))
        assertEquals(dark, Compositing.over(0, Checkerboard.colorAt(cell, 0, cell, light, dark)))
        val solid = argb(255, 1, 2, 3)
        assertEquals(solid, Compositing.over(solid, Checkerboard.colorAt(cell, cell, cell, light, dark)))
    }

    @Test
    fun theCheckerboardAlternatesPerCellAndTheTileRepeats() {
        val light = 0xFFFFFFFF.toInt()
        val dark = 0xFF000000.toInt()
        val cell = 4
        assertEquals(light, Checkerboard.colorAt(0, 0, cell, light, dark))
        assertEquals(light, Checkerboard.colorAt(3, 3, cell, light, dark))
        assertEquals(dark, Checkerboard.colorAt(4, 0, cell, light, dark))
        assertEquals(dark, Checkerboard.colorAt(0, 4, cell, light, dark))
        assertEquals(light, Checkerboard.colorAt(4, 4, cell, light, dark))
        val tile = Checkerboard.tile(cell, light, dark)
        assertEquals(2 * cell * 2 * cell, tile.size)
        for (y in 0 until 2 * cell) for (x in 0 until 2 * cell) assertEquals("($x, $y)", Checkerboard.colorAt(x, y, cell, light, dark), tile[y * 2 * cell + x])
        // The same colour one tile further on.
        assertEquals(Checkerboard.colorAt(5, 2, cell, light, dark), Checkerboard.colorAt(5 + 2 * cell, 2 + 4 * cell, cell, light, dark))
    }
}

package com.markfoundry.gallery.ui.thumbs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbBlurTest {
    private fun px(r: Int, g: Int = r, b: Int = r) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    private fun red(p: Int) = (p shr 16) and 0xFF
    private fun alpha(p: Int) = (p ushr 24) and 0xFF

    @Test
    fun theBlurredPictureIsASmallOneWithTheSameShape() {
        assertEquals(24 to 18, ThumbBlur.sizeFor(4000, 3000))
        assertEquals(18 to 24, ThumbBlur.sizeFor(3000, 4000))
        assertEquals(24 to 24, ThumbBlur.sizeFor(320, 320))
        assertEquals("a tiny source is not enlarged", 10 to 6, ThumbBlur.sizeFor(10, 6))
        assertEquals(1 to 24, ThumbBlur.sizeFor(2, 1000))
        assertEquals(1 to 1, ThumbBlur.sizeFor(0, 0))
    }

    @Test
    fun shrinkingAveragesEveryPixelOfItsCell() {
        // 4 x 4 in four 2 x 2 blocks of 0, 100, 200, 40.
        val src = IntArray(16) { i ->
            val x = i % 4
            val y = i / 4
            px(listOf(0, 100, 200, 40)[(y / 2) * 2 + x / 2])
        }
        val out = ThumbBlur.shrink(src, 4, 4, 2, 2)
        assertEquals(listOf(0, 100, 200, 40), out.map(::red))
        assertTrue(out.all { alpha(it) == 255 })
    }

    @Test
    fun shrinkingByANonIntegerFactorStillUsesEveryColumn() {
        // 5 wide into 2: the middle column is shared, so a lone bright column on the left must not vanish.
        val src = IntArray(5) { if (it == 0) px(250) else px(0) }
        val out = ThumbBlur.shrink(src, 5, 1, 2, 1)
        assertTrue(red(out[0]) > 60)
        assertEquals(0, red(out[1]))
    }

    @Test
    fun aFlatPictureStaysFlat() {
        val flat = IntArray(24 * 18) { px(90, 120, 30) }
        val out = ThumbBlur.soften(flat, 24, 18)
        assertTrue(out.all { it == px(90, 120, 30) })
    }

    @Test
    fun aCheckerboardBecomesGreyAndKeepsItsAverage() {
        val board = IntArray(24 * 24) { i -> if ((i % 24 + i / 24) % 2 == 0) px(255) else px(0) }
        val out = ThumbBlur.soften(board, 24, 24)
        val middle = (6 until 18).flatMap { y -> (6 until 18).map { x -> red(out[y * 24 + x]) } }
        assertTrue("every inner pixel is near mid grey: ${middle.min()}..${middle.max()}", middle.all { it in 100..155 })
        assertTrue(out.all { alpha(it) == 255 })
    }

    @Test
    fun aSmallBrightShapeCannotBeMadeOutAfterwards() {
        // A 6 x 6 white square on black in a 96 x 96 picture, the kind of detail that gives a face or a document away.
        val src = IntArray(96 * 96) { i -> if (i % 96 in 40..45 && i / 96 in 40..45) px(255) else px(0) }
        val out = ThumbBlur.blurred(src, 96, 96)
        assertEquals(24, out.width)
        assertEquals(24, out.height)
        val peak = out.pixels.maxOf(::red)
        assertTrue("the square's brightness is spread out (peak $peak)", peak < 64)
    }

    @Test
    fun blurredReturnsOpaquePixelsOfTheTargetSize() {
        val src = IntArray(40 * 30) { px(it % 256) }
        val out = ThumbBlur.blurred(src, 40, 30)
        assertEquals(24 to 18, out.width to out.height)
        assertEquals(24 * 18, out.pixels.size)
        assertTrue(out.pixels.all { alpha(it) == 255 })
    }

    @Test
    fun aBlurredTileIsDecodedSmallBecauseItEndsAs24Pixels() {
        assertEquals("a big tile asked for at 1280 px", ThumbBlur.DECODE_PX, ThumbBlur.decodePx(1280, blurred = true))
        assertEquals(64, ThumbBlur.decodePx(64, blurred = true))
        assertEquals("a sharp tile is decoded at the size asked for", 1280, ThumbBlur.decodePx(1280, blurred = false))
        assertTrue("still several source pixels per blurred pixel, so the average is a real one", ThumbBlur.DECODE_PX >= 2 * ThumbBlur.LONG_SIDE)
    }
}

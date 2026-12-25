package com.markfoundry.gallery.ml.cutout

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CutoutPreprocessTest {
    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun fourByFourAveragesIntoTwoByTwo() {
        // Left half red 200, right half red 100 (green and blue 0): every 2x2 block is one flat colour.
        val px = IntArray(16) { i -> if (i % 4 < 2) argb(200, 0, 0) else argb(100, 0, 0) }
        val box = BoxDownsampler(4, 4, 2, 2)
        box.addRows(0, px, 4)
        val out = box.result()
        assertEquals(12, out.size)
        assertEquals(200f, out[0], 1e-3f)
        assertEquals(100f, out[3], 1e-3f)
        assertEquals(0f, out[1], 1e-3f)
    }

    @Test
    fun aBlockIsTheAverageOfItsPixels() {
        val px = intArrayOf(argb(0, 0, 0), argb(100, 200, 40), argb(100, 0, 0), argb(0, 200, 0))
        val box = BoxDownsampler(2, 2, 1, 1)
        box.addRows(0, px, 2)
        assertArrayEquals(floatArrayOf(50f, 100f, 10f), box.result(), 1e-3f)
    }

    @Test
    fun aFlatColourStaysFlatForAwkwardRatios() {
        val flat = argb(200, 120, 7)
        for ((sw, sh, dw, dh) in listOf(listOf(10, 7, 4, 3), listOf(1000, 3, 320, 320), listOf(5, 5, 7, 9), listOf(2, 2, 4, 4))) {
            val box = BoxDownsampler(sw, sh, dw, dh)
            box.addRows(0, IntArray(sw * sh) { flat }, sh)
            val out = box.result()
            for (i in out.indices step 3) {
                assertEquals("$sw x $sh -> $dw x $dh at $i", 200f, out[i], 0.01f)
                assertEquals(120f, out[i + 1], 0.01f)
                assertEquals(7f, out[i + 2], 0.01f)
            }
        }
    }

    @Test
    fun upscalingRepeatsPixelsInBlocks() {
        val px = intArrayOf(argb(10, 0, 0), argb(20, 0, 0), argb(30, 0, 0), argb(40, 0, 0))
        val box = BoxDownsampler(2, 2, 4, 4)
        box.addRows(0, px, 2)
        val out = box.result()
        fun red(x: Int, y: Int) = out[(y * 4 + x) * 3]
        assertEquals(10f, red(0, 0), 1e-3f)
        assertEquals(10f, red(1, 1), 1e-3f)
        assertEquals(20f, red(2, 0), 1e-3f)
        assertEquals(30f, red(0, 3), 1e-3f)
        assertEquals(40f, red(3, 3), 1e-3f)
    }

    @Test
    fun rowsInBandsGiveTheSameResultAsAllAtOnce() {
        val w = 37
        val h = 23
        val px = IntArray(w * h) { i -> argb((i * 7) % 256, (i * 13) % 256, (i * 29) % 256) }
        val whole = BoxDownsampler(w, h, 8, 5).also { it.addRows(0, px, h) }.result()
        val banded = BoxDownsampler(w, h, 8, 5).also { b ->
            var y = 0
            for (rows in listOf(5, 1, 9, 8)) {
                b.addRows(y, px.copyOfRange(y * w, (y + rows) * w), rows)
                y += rows
            }
            assertEquals(h, y)
        }.result()
        assertArrayEquals(whole, banded, 1e-3f)
    }

    @Test
    fun theModelInputIsRembgsRecipe() {
        // A flat grey 2x2 image: divided by its own max it is 1.0 everywhere, then (1 - mean) / std per channel.
        val rgb = FloatArray(2 * 2 * 3) { 128f }
        val input = ModelInput.normalise(rgb, 2)
        assertEquals(3 * 2 * 2, input.size)
        val expected = floatArrayOf((1f - 0.485f) / 0.229f, (1f - 0.456f) / 0.224f, (1f - 0.406f) / 0.225f)
        for (c in 0 until 3) for (i in 0 until 4) assertEquals("channel $c", expected[c], input[c * 4 + i], 1e-5f)
    }

    @Test
    fun theModelInputIsPlanarRgbAndDividedByTheImageMax() {
        // Pixel 0 = (255, 0, 51), pixel 1 = (51, 255, 0): max 255.
        val rgb = floatArrayOf(255f, 0f, 51f, 51f, 255f, 0f)
        val input = ModelInput.normalise(rgb, 1, 2)
        // Planes: R = [1.0, 0.2], G = [0, 1.0], B = [0.2, 0].
        assertEquals((1f - 0.485f) / 0.229f, input[0], 1e-5f)
        assertEquals((0.2f - 0.485f) / 0.229f, input[1], 1e-5f)
        assertEquals((0f - 0.456f) / 0.224f, input[2], 1e-5f)
        assertEquals((1f - 0.456f) / 0.224f, input[3], 1e-5f)
        assertEquals((0.2f - 0.406f) / 0.225f, input[4], 1e-5f)
        assertEquals((0f - 0.406f) / 0.225f, input[5], 1e-5f)
    }

    @Test
    fun aBlackImageDoesNotDivideByZero() {
        val input = ModelInput.normalise(FloatArray(3 * 4) { 0f }, 2)
        assertTrue(input.all { it.isFinite() })
        assertEquals((0f - 0.485f) / 0.229f, input[0], 1e-5f)
    }
}

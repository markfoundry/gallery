package com.markfoundry.gallery.ml.cutout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DecontaminatorTest {
    private fun r(c: Int) = (c shr 16) and 0xFF
    private fun g(c: Int) = (c shr 8) and 0xFF
    private fun b(c: Int) = c and 0xFF

    /** A red subject on a green background, mixed by a hard-edged true alpha with a 2-pixel ramp: the colour fringe of docs/CUTOUT.md. */
    private class Fringe(val w: Int = 60, val h: Int = 20) {
        val subject = intArrayOf(200, 30, 30)
        val background = intArrayOf(20, 220, 20)
        val trueAlpha = DoubleArray(w * h) { i ->
            val x = i % w
            when {
                x < 28 -> 1.0
                x == 28 -> 0.75
                x == 29 -> 0.25
                else -> 0.0
            }
        }
        val pixels = IntArray(w * h) { i ->
            val a = trueAlpha[i]
            var c = 0xFF shl 24
            for (k in 0 until 3) c = c or (Math.round(a * subject[k] + (1 - a) * background[k]).toInt() shl (16 - 8 * k))
            // One sure-foreground pixel in a colour of its own: the estimate (an average of its neighbours) would change it, so it shows the pixel was left alone.
            if (i % w == 5) 0xFF000000.toInt() or (150 shl 16) or (70 shl 8) or 90 else c
        }
        val alpha = ByteArray(w * h) { Math.round(trueAlpha[it] * 255).toByte() }
        val source = object : PixelSource {
            override val width = w
            override val height = h
            override fun readRows(firstRow: Int, rows: Int, into: IntArray) = System.arraycopy(pixels, firstRow * w, into, 0, rows * w)
        }
    }

    @Test
    fun edgePixelsCarryTheSubjectsColourNotTheOldBackgrounds() {
        val f = Fringe()
        val d = Decontaminator(f.source, f.alpha, f.alpha, radius = 3)
        val row = IntArray(f.w)
        f.source.readRows(10, 1, row)
        val before = row.copyOf()
        d.apply(10, row)
        // Before: the mix is full of green (77 and 172 where the subject has 30); after, the subject's colour with a trace of the fringe.
        assertTrue("the fringe was green-tinged: ${g(before[28])}, ${g(before[29])}", g(before[29]) > 150)
        for (x in 28..29) {
            assertTrue("pixel $x red ${r(row[x])}", r(row[x]) in 165..205)
            assertTrue("pixel $x green ${g(row[x])}", g(row[x]) < 60)
            assertTrue("pixel $x blue ${b(row[x])}", b(row[x]) < 60)
        }
        // Sure foreground and sure background pixels are not touched.
        assertEquals(f.pixels[10 * f.w + 5], row[5])
        assertEquals(f.pixels[10 * f.w + 50], row[50])
    }

    @Test
    fun theEstimateDoesNotDependOnTheOrderRowsAreAskedFor() {
        val f = Fringe()
        val inOrder = Decontaminator(f.source, f.alpha, f.alpha, radius = 3)
        val shuffled = Decontaminator(f.source, f.alpha, f.alpha, radius = 3)
        val expected = Array(f.h) { y -> IntArray(f.w).also { f.source.readRows(y, 1, it); inOrder.apply(y, it) } }
        for (y in listOf(15, 3, 4, 5, 19, 0, 9, 10, 11)) {
            val row = IntArray(f.w)
            f.source.readRows(y, 1, row)
            shuffled.apply(y, row)
            assertEquals("row $y", expected[y].toList(), row.toList())
        }
    }

    @Test
    fun aPixelWithNothingOpaqueRoundItKeepsItsOwnColour() {
        val w = 20
        val h = 7
        val pixels = IntArray(w * h) { (0xFF shl 24) or 0x336699 }
        val alpha = ByteArray(w * h)
        alpha[3 * w + 10] = 100 // one lone half-visible pixel: its window holds only itself, so its own colour comes back
        val source = object : PixelSource {
            override val width = w
            override val height = h
            override fun readRows(firstRow: Int, rows: Int, into: IntArray) = System.arraycopy(pixels, firstRow * w, into, 0, rows * w)
        }
        val row = IntArray(w)
        source.readRows(3, 1, row)
        Decontaminator(source, alpha, alpha, radius = 2).apply(3, row)
        assertEquals(0x336699, row[10] and 0xFFFFFF)
    }

    @Test
    fun theRenderedPictureHasNoBackgroundColourOnItsEdgeAndNothingUnderAlphaZero() {
        val f = Fringe(w = 60, h = 24)
        // The model's answer for this picture: the true alpha, softened a little.
        val render = CutoutRender(f.source, f.alpha, featherAmount = 0f, sticker = false)
        val rows = Array(render.height) { y -> IntArray(render.width).also { render.readRow(y, it) } }
        var edge = 0
        for (row in rows) {
            for (x in 0 until render.width) {
                val a = row[x] ushr 24
                if (a == 0) {
                    assertEquals("nothing of the background under alpha 0", 0, row[x])
                } else if (a < 255) {
                    edge++
                    // The old background's green must not be in the colour: composited on white it would show as a green rim.
                    assertTrue("edge pixel $x has green ${g(row[x])}", g(row[x]) < 80)
                }
            }
        }
        assertTrue("there are edge pixels to look at", edge > 0)
    }

    @Test
    fun aStickerGetsTheSameEdgeColoursOverItsWhiteBorder() {
        val f = Fringe(w = 60, h = 24)
        val plain = CutoutRender(f.source, f.alpha, featherAmount = 0f, sticker = false)
        val sticker = CutoutRender(f.source, f.alpha, featherAmount = 0f, sticker = true)
        val border = Sticker.outlineRadius(f.w, f.h)
        val a = IntArray(plain.width).also { plain.readRow(10, it) }
        val b = IntArray(sticker.width).also { sticker.readRow(10 + border, it) }
        // Up to one pixel from the subject the border is fully white, so the sticker pixel is the plain one laid over white.
        for (x in 26..29) assertEquals("pixel $x", Compositing.over(a[x], Compositing.WHITE), b[x + border])
    }

    @Test
    fun softeningTheEdgeStillCarriesTheSubjectColourOutIntoTheNewFringe() {
        val f = Fringe(w = 400, h = 8)
        val sharp = CutoutRender(f.source, f.alpha, featherAmount = 0f, sticker = false)
        val soft = CutoutRender(f.source, f.alpha, featherAmount = 1f, sticker = false)
        val a = IntArray(sharp.width).also { sharp.readRow(4, it) }
        val row = IntArray(soft.width).also { soft.readRow(4, it) }
        // The soft edge laid alpha over pixels that are really background (green): those must come out in the subject's colour.
        var checked = 0
        var worst = 0
        for (x in 0 until soft.width) {
            if (row[x] ushr 24 in 1..254 && a[x] ushr 24 == 0) {
                checked++
                worst = maxOf(worst, g(row[x]))
            }
        }
        assertTrue("some pixels were newly covered", checked > 0)
        assertTrue("worst green $worst of 220 in the background", worst < 90)
    }

    private fun flat(w: Int, h: Int, colourAt: (Int, Int) -> Int): PixelSource {
        val pixels = IntArray(w * h) { colourAt(it % w, it / w) }
        return object : PixelSource {
            override val width = w
            override val height = h
            override fun readRows(firstRow: Int, rows: Int, into: IntArray) = System.arraycopy(pixels, firstRow * w, into, 0, rows * w)
        }
    }

    @Test
    fun anInsidePixelJustUnderFullAlphaIsNotAveragedWithItsNeighbours() {
        // A subject of 255 with one pixel at 247 (sure foreground starts at 243) in a colour of its own: it is inside, so it must come out as it is.
        val w = 40
        val h = 9
        val own = (0xFF shl 24) or (10 shl 16) or (200 shl 8) or 90
        val source = flat(w, h) { x, y -> if (x == 20 && y == 4) own else (0xFF shl 24) or (200 shl 16) or (30 shl 8) or 30 }
        val alpha = ByteArray(w * h) { if (it % w == 20 && it / w == 4) 247.toByte() else 255.toByte() }
        val row = IntArray(w)
        source.readRows(4, 1, row)
        Decontaminator(source, alpha, alpha, radius = 4).apply(4, row)
        assertEquals(own, row[20])
        assertTrue("the edge ends below where the sure foreground starts", Decontaminator.EDGE_MAX < Trimap.SURE_FOREGROUND_BYTE)
        assertEquals("243 is the trimap's own line (0.95 of 255, rounded up)", 243, Trimap.SURE_FOREGROUND_BYTE)
    }

    @Test
    fun anInsidePixelAt247KeepsItsColourThroughTheRenderToo() {
        val w = 60
        val h = 24
        val own = (0xFF shl 24) or (10 shl 16) or (200 shl 8) or 90
        val source = flat(w, h) { x, y -> if (x == 20 && y == 12) own else (0xFF shl 24) or (200 shl 16) or (30 shl 8) or 30 }
        val alpha = ByteArray(w * h) { i -> if (i % w >= 40) 0 else if (i % w == 20 && i / w == 12) 247.toByte() else 255.toByte() }
        val render = CutoutRender(source, alpha, featherAmount = 0f, sticker = false)
        val row = IntArray(render.width).also { render.readRow(12, it) }
        assertEquals(own and 0xFFFFFF, row[20] and 0xFFFFFF)
        assertEquals(247, row[20] ushr 24)
    }

    @Test
    fun aFaintHazePixelUnderTheVisibleLineNeverFeedsANeighboursColour() {
        // x = 5 is half visible and green; x = 6 has alpha 3 (written as nothing later) and is red. Green's estimate must not hold any red.
        val w = 12
        val h = 5
        val green = (0xFF shl 24) or (255 shl 8)
        val red = (0xFF shl 24) or (255 shl 16)
        val source = flat(w, h) { x, _ -> if (x == 6) red else green }
        val alpha = ByteArray(w * h) { if (it % w == 5) 128.toByte() else if (it % w == 6) 3 else 0 }
        val row = IntArray(w)
        source.readRows(2, 1, row)
        Decontaminator(source, alpha, alpha, radius = 3).apply(2, row)
        assertEquals("no red in the estimate", 0, r(row[5]))
        assertEquals(255, g(row[5]))
    }
}

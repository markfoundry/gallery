package com.markfoundry.gallery.ml.cutout

import java.io.ByteArrayOutputStream
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CutoutRenderTest {
    private val red = (0xFF shl 24) or (200 shl 16) or (30 shl 8) or 20

    private class Flat(override val width: Int, override val height: Int, private val colour: Int) : PixelSource {
        override fun readRows(firstRow: Int, rows: Int, into: IntArray) = java.util.Arrays.fill(into, 0, rows * width, colour)
    }

    /** A matte whose left half is the subject. */
    private fun leftHalf(): CutoutResult {
        val s = CutoutSizing.MODEL_SIZE
        val m = FloatArray(s * s) { if (it % s < s / 2) 1f else 0f }
        return CutoutResult(10, 6, m, peak = 1f, coverage = 0.5f)
    }

    private fun rows(r: CutoutRender): Array<IntArray> = Array(r.height) { y -> IntArray(r.width).also { r.readRow(y, it) } }

    @Test
    fun theSubjectKeepsItsColourAndTheRestIsTransparent() {
        val r = CutoutRender(Flat(10, 6, red), leftHalf(), featherAmount = 0f, sticker = false)
        assertEquals(10, r.width)
        assertEquals(6, r.height)
        val px = rows(r)
        assertEquals(red, px[3][1])
        assertEquals(0, px[3][8] ushr 24)
        // The colour is kept under the transparent part, so softening the edge later has colour to work with.
        assertEquals(red and 0x00FFFFFF, px[3][8] and 0x00FFFFFF)
    }

    @Test
    fun aStickerGrowsByTheBorderAndHasAWhiteRimAroundTheSubject() {
        val r = CutoutRender(Flat(10, 6, red), leftHalf(), featherAmount = 0f, sticker = true)
        val border = Sticker.outlineRadius(10, 6)
        assertEquals(10 + 2 * border, r.width)
        assertEquals(6 + 2 * border, r.height)
        val px = rows(r)
        // Inside the subject: its colour. Just left of it, in the new border: opaque white. The far corner: nothing.
        assertEquals(red, px[border + 3][border + 1])
        assertEquals(0xFFFFFFFF.toInt(), px[border + 3][border - 1])
        assertEquals(0, px[0][r.width - 1] ushr 24)
    }

    @Test
    fun softeningTheEdgeChangesTheAlphaNextToTheEdge() {
        // 1000 px wide: the softest setting blurs by 6 px, the subject's edge is at x = 500.
        val s = CutoutSizing.MODEL_SIZE
        val result = CutoutResult(1000, 8, FloatArray(s * s) { if (it % s < s / 2) 1f else 0f }, 1f, 0.5f)
        val sharp = rows(CutoutRender(Flat(1000, 8, red), result, 0f, false))
        val soft = rows(CutoutRender(Flat(1000, 8, red), result, 1f, false))
        assertEquals(0, sharp[4][503] ushr 24)
        assertTrue(soft[4][503] ushr 24 > 0)
        // Far from the edge nothing changes.
        assertEquals(sharp[4][100], soft[4][100])
    }

    @Test
    fun thePngHasTheRendersSizeAndKeepsItsTransparency() {
        val r = CutoutRender(Flat(10, 6, red), leftHalf(), 0f, false)
        val out = ByteArrayOutputStream()
        r.writePng(out)
        val image = PngReader.read(out.toByteArray())
        assertEquals(10, image.width)
        assertEquals(6, image.height)
        assertTrue(image.hasAlpha)
        assertEquals(red, image.argb(1, 3))
        assertEquals(0, image.argb(8, 3) ushr 24)
    }

    @Test
    fun aCancelledWriteStopsAtOnce() {
        val r = CutoutRender(Flat(10, 6, red), leftHalf(), 0f, false)
        try {
            r.writePng(ByteArrayOutputStream(), cancelled = { true })
            fail("expected a cancellation")
        } catch (_: CancellationException) {
            // expected
        }
    }

    @Test
    fun aPhotoWithItsOwnTransparencyKeepsItUnderTheMatte() {
        val half = (128 shl 24) or 0x00112233
        val r = CutoutRender(Flat(10, 6, half), leftHalf(), 0f, false)
        val px = rows(r)
        assertEquals(128, px[2][1] ushr 24)
        assertEquals(0, px[2][8] ushr 24)
    }
}

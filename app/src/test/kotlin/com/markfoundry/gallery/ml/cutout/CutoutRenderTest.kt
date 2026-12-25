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
        // Privacy: the removed background keeps no colour at all (a PNG viewer that drops alpha must see black, not the photo).
        assertEquals(0, px[3][8])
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

    /** A photo whose every pixel has its own colour, so any colour left under a transparent pixel is recognisable. */
    private class Patterned(override val width: Int, override val height: Int, private val alpha: Int = 255) : PixelSource {
        override fun readRows(firstRow: Int, rows: Int, into: IntArray) {
            for (r in 0 until rows) for (x in 0 until width) {
                val y = firstRow + r
                into[r * width + x] = (alpha shl 24) or (((x * 7 + 1) and 0xFF) shl 16) or (((y * 13 + 5) and 0xFF) shl 8) or ((x + y + 9) and 0xFF)
            }
        }
    }

    /** From the left: a solid subject, haze of alpha 3, haze of alpha 1, then nothing. The model leaves haze like this. */
    private fun withHaze(w: Int, h: Int): CutoutResult {
        val s = CutoutSizing.MODEL_SIZE
        val m = FloatArray(s * s) {
            when (it % s) {
                in 0 until s / 4 -> 1f
                in s / 4 until s / 2 -> 0.011f
                in s / 2 until 3 * s / 4 -> 0.004f
                else -> 0f
            }
        }
        return CutoutResult(w, h, m, peak = 1f, coverage = 0.25f)
    }

    /** Every pixel of a PNG written with this render: nothing under alpha 0 and nothing fainter than the minimum. */
    private fun assertNothingBehindTransparency(label: String, bytes: ByteArray) {
        val png = PngReader.read(bytes)
        var empty = 0
        var solid = 0
        val leaks = ArrayList<String>()
        for (y in 0 until png.height) for (x in 0 until png.width) {
            val p = png.argb(x, y)
            val a = p ushr 24
            when {
                a == 0 -> { empty++; if (p != 0) leaks += "($x,$y)=${Integer.toHexString(p)}" }
                a < Compositing.MIN_ALPHA -> leaks += "($x,$y) alpha $a"
                a == 255 -> solid++
            }
        }
        assertTrue("$label: leaking pixels ${leaks.take(5)} (${leaks.size} in all)", leaks.isEmpty())
        assertTrue("$label: the test picture has transparent pixels", empty > 0)
        assertTrue("$label: the test picture has solid pixels", solid > 0)
    }

    @Test
    fun noPixelOfAnExportedPngCarriesTheRemovedBackgroundOrItsHaze() {
        val result = withHaze(1000, 8)
        // The haze really is in the alpha the render starts from, so this test would see it if it leaked.
        val raw = result.alpha(1000, 8)
        assertTrue(raw.any { (it.toInt() and 0xFF) in 1 until Compositing.MIN_ALPHA })
        for (amount in listOf(0f, 1f)) for (sticker in listOf(false, true)) {
            val out = ByteArrayOutputStream()
            CutoutRender(Patterned(1000, 8), result, amount, sticker).writePng(out)
            assertNothingBehindTransparency("soften $amount, sticker $sticker", out.toByteArray())
        }
    }

    @Test
    fun aPhotoThatIsTransparentItselfLeavesNoColourEither() {
        for (sticker in listOf(false, true)) {
            val out = ByteArrayOutputStream()
            CutoutRender(Patterned(10, 6, alpha = 0), leftHalf(), 0f, sticker).writePng(out)
            val png = PngReader.read(out.toByteArray())
            for (y in 0 until png.height) for (x in 0 until png.width) {
                val p = png.argb(x, y)
                // Nothing of the photo's colour anywhere; with a sticker only the border's own white is there.
                val ok = p == 0 || (sticker && (p and 0x00FFFFFF) == 0x00FFFFFF)
                assertTrue("sticker $sticker ($x,$y) = ${Integer.toHexString(p)}", ok)
            }
        }
    }

    @Test
    fun theColoursOfTheSubjectAreStillThereAndOnlyTheBackgroundIsBlank() {
        val photo = Patterned(1000, 8)
        val out = ByteArrayOutputStream()
        CutoutRender(photo, withHaze(1000, 8), 0f, false).writePng(out)
        val png = PngReader.read(out.toByteArray())
        val row = IntArray(1000).also { photo.readRows(3, 1, it) }
        assertEquals(row[40], png.argb(40, 3))
        assertEquals(0, png.argb(900, 3))
    }

    @Test
    fun settingUpARenderLooksForCancellationFirstAndThroughout() {
        // Cancelled from the start: the very first look stops it, before any array is made.
        var polls = 0
        try {
            CutoutRender(Flat(400, 300, red), withHaze(400, 300), 1f, true) { polls++; true }
            fail("expected a cancellation")
        } catch (_: CancellationException) {
            assertEquals(1, polls)
        }
        // Not cancelled: it looks many times (rows of the resize, the blur, the outline), so a newer drag stops it early.
        polls = 0
        CutoutRender(Flat(400, 300, red), withHaze(400, 300), 1f, true) { polls++; false }
        assertTrue("looked $polls times", polls > 1500)
        // Cancelled part-way, inside the blur or the outline.
        for (stopAfter in listOf(100, 400, 900, 1400)) {
            var n = 0
            try {
                CutoutRender(Flat(400, 300, red), withHaze(400, 300), 1f, true) { n++ >= stopAfter }
                fail("a cancel after $stopAfter looks was not seen")
            } catch (_: CancellationException) {
                assertEquals(stopAfter + 1, n)
            }
        }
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

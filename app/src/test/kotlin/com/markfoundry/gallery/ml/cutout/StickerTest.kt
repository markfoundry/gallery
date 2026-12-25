package com.markfoundry.gallery.ml.cutout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class StickerTest {
    private fun ByteArray.u(i: Int) = this[i].toInt() and 0xFF
    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun theOutlineIsAFewPercentOfTheLongSideAndNeverTiny() {
        assertEquals(2, Sticker.outlineRadius(10, 10))
        val r = Sticker.outlineRadius(2000, 1500)
        assertTrue(r in 30..80)
        assertEquals(Sticker.outlineRadius(2000, 1500), Sticker.outlineRadius(1500, 2000))
    }

    @Test
    fun theOutlineLooksForCancellationInsideItsLoops() {
        val w = 60
        val h = 40
        val subject = ByteArray(w * h) { if (it % w in 20..40) 255.toByte() else 0 }
        var polls = 0
        Sticker.outlineAlpha(subject, w, h, 5) { polls++; false }
        assertTrue("outline looked $polls times", polls >= h + (w + 10) + (h + 10)) // the rows of the matte, then columns and rows of the distance transform
        for (stopAfter in listOf(0, 3, 40, 100)) {
            var n = 0
            try {
                Sticker.outlineAlpha(subject, w, h, 5) { n++ >= stopAfter }
                fail("the outline did not stop after $stopAfter looks")
            } catch (_: kotlin.coroutines.cancellation.CancellationException) {
                assertEquals(stopAfter + 1, n)
            }
        }
    }

    @Test
    fun theStickerCanvasGrowsByTheRadiusOnEverySide() {
        assertEquals(PixelSize(24, 14), Sticker.paddedSize(20, 10, 2))
    }

    @Test
    fun theOutlineSurroundsTheSubjectAtTheRadiusWithASoftEdge() {
        // A 3 x 3 subject in a 3 x 3 matte, radius 2: padded to 7 x 7, the subject at (2..4, 2..4).
        val subject = ByteArray(9) { 255.toByte() }
        val out = Sticker.outlineAlpha(subject, 3, 3, 2)
        assertEquals(49, out.size)
        val at = { x: Int, y: Int -> out.u(y * 7 + x) }
        assertEquals(255, at(3, 3))
        // One and two pixels away from the side of the subject: inside the radius (0.5 to 1.5 of coverage left).
        assertEquals(255, at(1, 3))
        assertEquals(255, at(5, 3))
        assertTrue(at(0, 3) in 100..155) // distance 2: half covered
        // The corner of the padded canvas is further than the radius from every subject pixel.
        assertEquals(0, at(0, 0))
        assertEquals(0, at(6, 6))
        // Symmetry.
        assertEquals(at(1, 3), at(3, 1))
        assertEquals(at(0, 3), at(6, 3))
        assertEquals(at(0, 3), at(3, 6))
    }

    @Test
    fun theOutlineFollowsTheSubjectsShapeNotItsBox() {
        // An L: the notch of the L is filled by the outline only where it is within the radius.
        val w = 9
        val h = 9
        val m = ByteArray(w * h)
        for (y in 0 until 9) for (x in 0 until 2) m[y * w + x] = 255.toByte() // vertical bar
        for (y in 7 until 9) for (x in 0 until 9) m[y * w + x] = 255.toByte() // horizontal bar
        val r = 2
        val out = Sticker.outlineAlpha(m, w, h, r)
        val pw = w + 2 * r
        // Far inside the notch (top-right area of the original) is further than r from the L: empty.
        assertEquals(0, out.u((r + 2) * pw + (r + 7)))
        // Right next to the bar: covered.
        assertEquals(255, out.u((r + 2) * pw + (r + 2)))
    }

    @Test
    fun aSoftSubjectEdgeDoesNotMoveTheOutline() {
        // Alpha below the threshold (a faint haze) does not count as subject.
        val faint = ByteArray(9) { 40 }
        val out = Sticker.outlineAlpha(faint, 3, 3, 2)
        assertTrue(out.all { it.toInt() == 0 })
    }

    @Test
    fun theSubjectSitsOnWhiteWhereItIsSoft() {
        val white = argb(255, 255, 255, 255)
        // Subject opaque: unchanged. Nothing at all and no outline: transparent. Outline only: white.
        val red = argb(255, 255, 0, 0)
        assertEquals(red, Sticker.pixel(red, 255))
        assertEquals(0, Sticker.pixel(0, 0) ushr 24)
        assertEquals(white, Sticker.pixel(0, 255))
        // Privacy: a faint pixel beyond the border (haze the model left behind) is dropped with its colour.
        assertEquals(0, Sticker.pixel(argb(Compositing.MIN_ALPHA - 1, 12, 34, 56), 0))
        assertEquals(white, Sticker.pixel(argb(Compositing.MIN_ALPHA - 1, 12, 34, 56), 255))
        // A half-covered red edge pixel over the full outline is pink: opaque, red kept, green and blue half.
        val edge = Sticker.pixel(argb(128, 255, 0, 0), 255)
        assertEquals(255, edge ushr 24)
        assertEquals(255, (edge shr 16) and 0xFF)
        assertTrue(((edge shr 8) and 0xFF) in 126..128)
    }
}

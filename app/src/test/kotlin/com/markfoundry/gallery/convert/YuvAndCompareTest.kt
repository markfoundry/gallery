package com.markfoundry.gallery.convert

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YuvAndCompareTest {
    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private fun frame(w: Int, h: Int, color: (Int, Int) -> Int): ByteArray {
        val out = I420.allocate(w, h)
        val rows = Array(h) { y -> IntArray(w) { x -> color(x, y) } }
        for (y in 0 until h step 2) I420.putRows(out, w, h, y, rows[y], rows[minOf(h - 1, y + 1)])
        return out
    }

    @Test
    fun fullRangeBt601LikeJpeg() {
        fun yuv(c: Int): Triple<Int, Int, Int> {
            val f = frame(2, 2) { _, _ -> c }
            return Triple(f[0].toInt() and 255, f[4].toInt() and 255, f[5].toInt() and 255)
        }
        assertEquals(Triple(255, 128, 128), yuv(argb(255, 255, 255)))
        assertEquals(Triple(0, 128, 128), yuv(argb(0, 0, 0)))
        // JFIF: red is Y 76, Cb 85, Cr 255; blue is Y 29, Cb 255, Cr 107.
        assertEquals(Triple(76, 85, 255), yuv(argb(255, 0, 0)))
        assertEquals(Triple(29, 255, 107), yuv(argb(0, 0, 255)))
        assertEquals(Triple(128, 128, 128), yuv(argb(128, 128, 128)))
    }

    @Test
    fun theFrameIsLaidOutYThenUThenV() {
        val w = 4
        val h = 2
        val f = frame(w, h) { x, _ -> if (x < 2) argb(255, 255, 255) else argb(0, 0, 0) }
        assertEquals(w * h * 3 / 2, f.size)
        assertEquals(listOf(255, 255, 0, 0, 255, 255, 0, 0), f.take(8).map { it.toInt() and 255 })
        assertEquals(listOf(128, 128), f.slice(8..9).map { it.toInt() and 255 })
        assertEquals(listOf(128, 128), f.slice(10..11).map { it.toInt() and 255 })
        // Chroma is the average of each 2 x 2 block.
        val mixed = frame(2, 2) { x, y -> if (x == 0 && y == 0) argb(255, 0, 0) else argb(0, 0, 0) }
        assertEquals((128 - 43 / 4.0).toInt(), mixed[4].toInt() and 255)
    }

    @Test
    fun ssimIsOneForTheSameLumaAndDropsWithNoise() {
        val w = 64
        val h = 48
        val r = java.util.Random(1)
        val a = ByteArray(w * h) { ((it % w) * 3 + (it / w) * 2).toByte() }
        assertEquals(1.0, PlaneCompare.ssim(a, a, w, h), 1e-9)
        val noisy = ByteArray(a.size) { (((a[it].toInt() and 255) + r.nextInt(41) - 20).coerceIn(0, 255)).toByte() }
        val s = PlaneCompare.ssim(a, noisy, w, h)
        assertTrue("$s", s < 0.9)
        val slight = ByteArray(a.size) { (((a[it].toInt() and 255) + r.nextInt(3) - 1).coerceIn(0, 255)).toByte() }
        assertTrue(PlaneCompare.ssim(a, slight, w, h) > 0.97)
    }

    @Test
    fun meanDifferenceOfPlanes() {
        val a = ByteArray(100) { 100 }
        val b = ByteArray(100) { 103 }
        assertEquals(3.0, PlaneCompare.meanAbsDiff(a, b, 0, 100), 1e-9)
        assertEquals(0.0, PlaneCompare.meanAbsDiff(a, a, 0, 100), 1e-9)
    }

    @Test
    fun pixelBudgetFromTheHeap() {
        // 4.5 bytes a pixel of Java heap, 60 % of it.
        assertEquals((256L * 1024 * 1024 * 0.6 / 4.5).toLong(), HeicBudget.pixels(maxHeapBytes = 256L * 1024 * 1024, decodeBudget = 64_000_000))
        assertEquals(16_000_000L, HeicBudget.pixels(maxHeapBytes = 4L * 1024 * 1024 * 1024, decodeBudget = 16_000_000))
    }

    @Test
    fun anOddPhotoIsEncodedAsItsEvenRegionAndNothingOutsideItIsRead() {
        // A 5 x 3 photo is encoded as its top-left 4 x 2 region: the last column and row are left out.
        fun color(x: Int, y: Int) = argb(x * 40, y * 80, (x + y) * 20)
        val asked = ArrayList<Pair<Int, Int>>()
        val trimmed = I420.frame(4, 2) { y, into ->
            asked += y to into.size
            for (x in into.indices) into[x] = color(x, y)
        }
        assertArrayEquals(frame(4, 2, ::color), trimmed)
        assertEquals(listOf(0 to 4, 1 to 4), asked)
    }

    @Test
    fun oddSidesLoseOneRowOrColumnAndNeverMore() {
        assertEquals(4000 to 3000, OddSize.frame(4001, 3000))
        assertEquals(4000 to 3000, OddSize.frame(4000, 3001))
        assertEquals(4000 to 3000, OddSize.frame(4001, 3001))
        assertEquals(4000 to 3000, OddSize.frame(4000, 3000))
        for (w in 2..400) for (h in listOf(2, 3, 480, 481)) {
            val (fw, fh) = OddSize.frame(w, h)!!
            assertTrue(fw % 2 == 0 && fh % 2 == 0)
            assertTrue("$w x $h", w - fw in 0..1 && h - fh in 0..1)
        }
        assertTrue(OddSize.isOdd(4001, 3000))
        assertTrue(OddSize.isOdd(4000, 3001))
        assertFalse(OddSize.isOdd(4000, 3000))
        assertFalse(OddSize.isOdd(0, 0))
        // A side of one pixel would be trimmed to nothing: no frame.
        assertNull(OddSize.frame(1, 100))
        assertNull(OddSize.frame(100, 1))
    }
}

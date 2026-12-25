package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.ArgbImage
import com.markfoundry.gallery.ml.Pt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecPrepTest {
    private fun image(w: Int, h: Int, f: (Int, Int) -> Int) = ArgbImage(w, h, IntArray(w * h) { f(it % w, it / w) })

    private fun gray(v: Int) = 0xFF000000.toInt() or (v shl 16) or (v shl 8) or v

    @Test
    fun anUprightQuadIsCutOutAtItsOwnSize() {
        // Pixel value = x + 10 * y so a crop tells where it came from.
        val src = image(100, 60) { x, y -> gray(x + 3 * y) }
        val crop = RecPrep.crop(src, Quad(Pt(20f, 10f), Pt(60f, 10f), Pt(60f, 30f), Pt(20f, 30f)))
        assertEquals(40, crop.width)
        assertEquals(20, crop.height)
        // The crop's (0, 0) is the quad's top-left corner.
        assertEquals(20 + 3 * 10, crop[0, 0] and 0xFF)
        assertEquals(20 + 10 + 3 * (10 + 10), crop[10, 10] and 0xFF)
    }

    @Test
    fun aTallCropIsTurnedSoTheTextRunsAcrossLikePaddleDoes() {
        // 4 wide, 8 tall (ratio 2 >= 1.5): rotated a quarter turn anticlockwise, 8 wide and 4 tall.
        val src = image(20, 20) { x, y -> gray(x * 10 + y) }
        val crop = RecPrep.crop(src, Quad(Pt(5f, 3f), Pt(9f, 3f), Pt(9f, 11f), Pt(5f, 11f)))
        assertEquals(8, crop.width)
        assertEquals(4, crop.height)
        // np.rot90: result[i][j] = original[j][w - 1 - i]. The original's top-right pixel (x 3, y 0) lands at (0, 0).
        assertEquals((5 + 3) * 10 + 3, crop[0, 0] and 0xFF)
        // The original's bottom-left pixel (x 0, y 7) lands at the bottom-right.
        assertEquals(5 * 10 + (3 + 7), crop[7, 3] and 0xFF)
    }

    @Test
    fun aTiltedQuadIsStraightenedAndKeepsItsLength() {
        // A 45 degree square of side 10 * sqrt(2) around (50, 50).
        val src = image(100, 100) { x, y -> gray(((x + y) / 2).coerceIn(0, 255)) }
        val q = Quad(Pt(50f, 40f), Pt(60f, 50f), Pt(50f, 60f), Pt(40f, 50f))
        val crop = RecPrep.crop(src, q)
        assertEquals(14, crop.width)
        assertEquals(14, crop.height)
    }

    @Test
    fun aQuadPastTheEdgeIsClampedNotBlack() {
        val src = image(30, 30) { _, _ -> gray(200) }
        val crop = RecPrep.crop(src, Quad(Pt(-10f, -5f), Pt(20f, -5f), Pt(20f, 10f), Pt(-10f, 10f)))
        assertEquals(200, crop[0, 0] and 0xFF)
        assertEquals(200, crop[crop.width - 1, crop.height - 1] and 0xFF)
    }

    @Test
    fun theBatchWidthFollowsTheWidestCropAndNeverDropsBelow320() {
        fun crop(w: Int, h: Int) = ArgbImage(w, h, IntArray(w * h))
        assertEquals(320, RecPrep.batchWidth(listOf(crop(100, 48))))
        // Ratio 10 -> 480.
        assertEquals(480, RecPrep.batchWidth(listOf(crop(100, 48), crop(480, 48))))
        assertEquals(RecPrep.MAX_WIDTH, RecPrep.batchWidth(listOf(crop(48 * 400, 48))))
    }

    @Test
    fun theTensorIsPlanarBgrScaledToMinusOneToOneAndPaddedWithZero() {
        // Red, 96 x 48: ratio 2 -> resized to 96 wide inside a 320 wide batch.
        val red = ArgbImage(96, 48, IntArray(96 * 48) { 0xFFFF0000.toInt() })
        val t = RecPrep.tensor(listOf(red), 320)
        val plane = 48 * 320
        assertEquals(3 * plane, t.size)
        assertEquals(-1f, t[0], 1e-6f) // blue
        assertEquals(-1f, t[plane], 1e-6f) // green
        assertEquals(1f, t[2 * plane], 1e-6f) // red
        // Past the 96 resized columns there is padding, zero in the normalised space.
        assertEquals(0f, t[2 * plane + 200], 0f)
        assertEquals(1f, t[2 * plane + 95], 1e-6f)
    }

    @Test
    fun aCropWiderThanTheBatchIsSquashedToFit() {
        val wide = ArgbImage(960, 48, IntArray(960 * 48) { 0xFFFFFFFF.toInt() })
        val t = RecPrep.tensor(listOf(wide), 480)
        val plane = 48 * 480
        assertEquals(1f, t[479], 1e-6f) // the last column is image, not padding
        assertEquals(3 * plane, t.size)
    }

    @Test
    fun batchesAreSortedByAspectRatioAndHoldAtMostSix() {
        val ratios = listOf(5f, 1f, 9f, 3f, 7f, 2f, 8f)
        val batches = RecPrep.batches(ratios)
        assertEquals(listOf(listOf(1, 5, 3, 0, 4, 6), listOf(2)), batches)
        assertTrue(RecPrep.batches(emptyList()).isEmpty())
    }
}

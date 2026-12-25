package com.markfoundry.gallery.ml.smart

import com.markfoundry.gallery.ml.ArgbImage
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hugging Face's CLIPImageProcessor, by hand: shortest side 224 with PIL bicubic, centre crop, rescale, normalise. */
class ClipPreprocessTest {
    private val n = ClipPreprocess.SIZE * ClipPreprocess.SIZE

    private fun solid(w: Int, h: Int, argb: Int) = ArgbImage(w, h, IntArray(w * h) { argb })

    private fun tensor(img: ArgbImage): FloatArray = FloatArray(3 * n).also { ClipPreprocess.write(img, it, 0) }

    @Test
    fun theResizeTargetKeepsTheShortSideAt224AndTruncatesTheLongOne() {
        // HF get_resize_output_image_size(default_to_square=False): long = int(224 * long / short).
        assertEquals(224 to 298, ClipPreprocess.resizedSize(256, 341))
        assertEquals(298 to 224, ClipPreprocess.resizedSize(640, 480))
        assertEquals(224 to 224, ClipPreprocess.resizedSize(500, 500))
        assertEquals(224 to 224, ClipPreprocess.resizedSize(224, 224))
        // A 1:4 panorama, and an image smaller than the crop (scaled up).
        assertEquals(896 to 224, ClipPreprocess.resizedSize(1024, 256))
        assertEquals(224 to 448, ClipPreprocess.resizedSize(100, 200))
    }

    @Test
    fun theCropIsCentredWithFloorDivision() {
        assertEquals(37 to 0, ClipPreprocess.cropOrigin(298, 224))
        assertEquals(0 to 37, ClipPreprocess.cropOrigin(224, 298))
        assertEquals(0 to 0, ClipPreprocess.cropOrigin(224, 224))
        assertEquals(0 to 112, ClipPreprocess.cropOrigin(224, 449))
    }

    @Test
    fun bicubicCoefficientsMatchPilByHand() {
        // PIL precompute_coeffs, 4 -> 2: scale 2, support 2 * 2 = 4; output 0 has centre 1.0, taps 0..3 at
        // (x - 0.5) * 0.5 = -0.25, 0.25, 0.75, 1.25 with a = -0.5:
        // 0.8671875, 0.8671875, 0.2265625, -0.0703125 (sum 1.890625), normalised below.
        val c = ClipPreprocess.coefficients(inSize = 4, outSize = 2)
        assertEquals(0, c.start[0])
        assertEquals(4, c.count[0])
        val expected = floatArrayOf(0.45867768f, 0.45867768f, 0.11983471f, -0.03719008f)
        assertArrayEquals(expected, c.weights.copyOfRange(0, 4), 1e-6f)
        // Output 1 (centre 3.0) is the mirror image: taps 0..3 again, reversed weights.
        assertEquals(0, c.start[1])
        assertArrayEquals(expected.reversedArray(), c.weights.copyOfRange(c.stride, c.stride + 4), 1e-6f)
    }

    @Test
    fun upscalingUsesThePlainBicubicSupport() {
        // 2 -> 4: scale 0.5, filter scale 1, support 2. Output 0: centre 0.25, taps clipped to the 2 inputs, whose centres
        // are 0.25 and 1.25 away: filter(0.25) = 0.8671875, filter(1.25) = -0.0703125, normalised by their sum 0.796875.
        val c = ClipPreprocess.coefficients(inSize = 2, outSize = 4)
        assertEquals(0, c.start[0])
        assertEquals(2, c.count[0])
        assertArrayEquals(floatArrayOf(0.8671875f / 0.796875f, -0.0703125f / 0.796875f), c.weights.copyOfRange(0, 2), 1e-6f)
    }

    @Test
    fun aSolidColourBecomesItsNormalisedValueEverywhere() {
        val t = tensor(solid(300, 400, 0xFFFF8000.toInt()))
        // (255/255 - 0.48145466) / 0.26862954, (128/255 - 0.4578275) / 0.26130258, (0 - 0.40821073) / 0.27577711.
        val r = 1.9303361f
        val g = 0.16889724f
        val b = -1.4802197f
        for (i in 0 until n) {
            assertEquals(r, t[i], 1e-5f)
            assertEquals(g, t[n + i], 1e-5f)
            assertEquals(b, t[2 * n + i], 1e-5f)
        }
    }

    @Test
    fun a224SquareIsOnlyNormalisedPlanarRgb() {
        val rnd = Random(7)
        val px = IntArray(n) { 0xFF000000.toInt() or rnd.nextInt(0x1000000) }
        val t = tensor(ArgbImage(224, 224, px))
        for (i in intArrayOf(0, 1, 223, 224, 5000, n - 1)) {
            val p = px[i]
            assertEquals(((p shr 16 and 0xFF) / 255f - ClipPreprocess.MEAN[0]) / ClipPreprocess.STD[0], t[i], 1e-5f)
            assertEquals(((p shr 8 and 0xFF) / 255f - ClipPreprocess.MEAN[1]) / ClipPreprocess.STD[1], t[n + i], 1e-5f)
            assertEquals(((p and 0xFF) / 255f - ClipPreprocess.MEAN[2]) / ClipPreprocess.STD[2], t[2 * n + i], 1e-5f)
        }
    }

    @Test
    fun theCentreCropDropsTheSides() {
        // 298 x 224 (no resize needed: the short side is already 224): red sides, blue middle; the crop starts at 37.
        val w = 298
        val px = IntArray(w * 224) { i -> if (i % w in 37 until 37 + 224) 0xFF0000FF.toInt() else 0xFFFF0000.toInt() }
        val t = tensor(ArgbImage(w, 224, px))
        val blue = (1f - ClipPreprocess.MEAN[2]) / ClipPreprocess.STD[2]
        for (i in 0 until n) assertEquals(blue, t[2 * n + i], 1e-5f)
    }

    @Test
    fun bicubicOvershootIsClampedLikeUint8() {
        // A hard black and white edge, shrunk: the -0.5 bicubic rings, PIL clips each pass to 0..255.
        val w = 600
        val h = 300
        val px = IntArray(w * h) { i -> if ((i % w) / 7 % 2 == 0) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        val t = tensor(ArgbImage(w, h, px))
        for (c in 0 until 3) {
            val lo = (0f - ClipPreprocess.MEAN[c]) / ClipPreprocess.STD[c]
            val hi = (1f - ClipPreprocess.MEAN[c]) / ClipPreprocess.STD[c]
            for (i in c * n until (c + 1) * n) assertTrue(t[i] >= lo - 1e-5f && t[i] <= hi + 1e-5f)
        }
    }

    @Test
    fun aGradientStaysInOrderThroughTheResize() {
        val w = 400
        val h = 300
        val px = IntArray(w * h) { i -> val v = (i % w) * 255 / (w - 1); 0xFF000000.toInt() or (v shl 16) or (v shl 8) or v }
        val t = tensor(ArgbImage(w, h, px))
        val row = 100 * 224
        for (x in 1 until 224) assertTrue("x=$x", t[row + x] >= t[row + x - 1])
    }

    @Test
    fun writesAtTheGivenOffsetOfABatch() {
        val batch = FloatArray(2 * 3 * n) { 99f }
        ClipPreprocess.write(solid(224, 224, 0xFF000000.toInt()), batch, 3 * n)
        assertEquals(99f, batch[3 * n - 1])
        assertEquals((0f - ClipPreprocess.MEAN[0]) / ClipPreprocess.STD[0], batch[3 * n], 1e-6f)
    }

    @Test
    fun theThumbnailRequestKeepsTheShortSideAtLeast224() {
        // ContentResolver.loadThumbnail samples by max(w / W, h / H): a square request of 224 x long/short keeps the
        // short side at 224 or more whatever the orientation.
        assertEquals(224, ClipPreprocess.thumbnailSide(1000, 1000))
        assertEquals(299, ClipPreprocess.thumbnailSide(4000, 3000))
        assertEquals(299, ClipPreprocess.thumbnailSide(3000, 4000))
        assertEquals(ClipPreprocess.MAX_THUMBNAIL_SIDE, ClipPreprocess.thumbnailSide(12000, 1000))
        // Unknown size: a 4:3 guess.
        assertEquals(299, ClipPreprocess.thumbnailSide(0, 0))
        for ((tw, th) in listOf(512 to 384, 384 to 512, 1024 to 768, 640 to 480)) {
            val side = ClipPreprocess.thumbnailSide(tw, th)
            val sample = maxOf(tw / side, th / side).coerceAtLeast(1)
            assertTrue("$tw x $th", minOf(tw, th) / sample >= 224)
        }
    }
}

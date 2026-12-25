package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.ArgbImage
import com.markfoundry.gallery.ml.ImageOps
import com.markfoundry.gallery.ml.Pt
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Recogniser input, as PaddleOCR's `get_rotate_crop_image` and `resize_norm_img` make it (docs/LIVE-TEXT.md). */
object RecPrep {
    /** Every crop is 48 pixels high. */
    const val HEIGHT = 48

    /** A batch is at least this wide (PaddleOCR's `rec_image_shape` 3, 48, 320). */
    const val BASE_WIDTH = 320

    /**
     * A batch is never wider than this: PaddleOCR has no limit, but a 48 x 2400 crop is 50 times as wide as it is high, and a
     * longer line is squashed rather than costing more memory than the rest of the pass.
     */
    const val MAX_WIDTH = 2400

    /** Crops per model run (RapidOCR's `rec_batch_num`). */
    const val BATCH = 6

    /** A crop this much taller than wide is vertical text and is turned a quarter anticlockwise. */
    private const val TALL = 1.5f

    /**
     * The part of [image] inside [quad], straightened: as wide as the longer of the two long edges, as high as the longer
     * of the two short ones, sampled bilinearly with the border repeated; turned a quarter anticlockwise when it is at
     * least 1.5 times taller than wide (`np.rot90`).
     */
    fun crop(image: ArgbImage, quad: Quad): ArgbImage {
        val w = max(1, max(dist(quad.tl, quad.tr), dist(quad.bl, quad.br)).toInt())
        val h = max(1, max(dist(quad.tl, quad.bl), dist(quad.tr, quad.br)).toInt())
        val straight = IntArray(w * h)
        val ex = quad.tr.x - quad.tl.x
        val ey = quad.tr.y - quad.tl.y
        val fx = quad.bl.x - quad.tl.x
        val fy = quad.bl.y - quad.tl.y
        for (y in 0 until h) {
            val v = y.toFloat() / h
            for (x in 0 until w) {
                val u = x.toFloat() / w
                straight[y * w + x] = sample(image, quad.tl.x + u * ex + v * fx, quad.tl.y + u * ey + v * fy)
            }
        }
        if (h.toFloat() / w < TALL) return ArgbImage(w, h, straight)
        // np.rot90(c)[i][j] = c[j][w - 1 - i]: the result is h wide and w high.
        val turned = IntArray(w * h)
        for (i in 0 until w) for (j in 0 until h) turned[i * h + j] = straight[j * w + (w - 1 - i)]
        return ArgbImage(h, w, turned)
    }

    /** The width of a batch of [crops]: 48 times the largest of 320 / 48 and their width-to-height ratios, at most [MAX_WIDTH]. */
    fun batchWidth(crops: List<ArgbImage>): Int {
        var ratio = BASE_WIDTH.toFloat() / HEIGHT
        for (c in crops) ratio = max(ratio, c.width.toFloat() / c.height)
        return min(MAX_WIDTH, (HEIGHT * ratio).toInt())
    }

    /**
     * N x 3 x 48 x [width] floats: each crop resized to 48 high and as wide as its ratio says (squashed to [width] when
     * wider), channels B, G, R, `(v / 255 - 0.5) / 0.5`, the rest of the row zero.
     */
    fun tensor(crops: List<ArgbImage>, width: Int): FloatArray {
        val plane = HEIGHT * width
        val out = FloatArray(crops.size * 3 * plane)
        crops.forEachIndexed { n, crop ->
            val resizedW = min(width, ceil(HEIGHT * crop.width.toFloat() / crop.height).toInt()).coerceAtLeast(1)
            val img = ImageOps.resize(crop, resizedW, HEIGHT)
            val base = n * 3 * plane
            for (y in 0 until HEIGHT) for (x in 0 until resizedW) {
                val p = img.pixels[y * resizedW + x]
                val i = y * width + x
                out[base + i] = (p and 0xFF) / 127.5f - 1f
                out[base + plane + i] = ((p shr 8) and 0xFF) / 127.5f - 1f
                out[base + 2 * plane + i] = ((p shr 16) and 0xFF) / 127.5f - 1f
            }
        }
        return out
    }

    /** Indices of [ratios] (width over height), narrowest first, in batches of [BATCH]: similar widths share a batch and little is padded. */
    fun batches(ratios: List<Float>): List<List<Int>> = ratios.indices.sortedBy { ratios[it] }.chunked(BATCH)

    private fun dist(a: Pt, b: Pt) = hypot(b.x - a.x, b.y - a.y)

    /** Bilinear sample at ([fx], [fy]) (pixel centres at integers), the border repeated outward. */
    private fun sample(img: ArgbImage, fx: Float, fy: Float): Int {
        val cx = fx.coerceIn(0f, (img.width - 1).toFloat())
        val cy = fy.coerceIn(0f, (img.height - 1).toFloat())
        val x0 = cx.toInt()
        val y0 = cy.toInt()
        val x1 = min(x0 + 1, img.width - 1)
        val y1 = min(y0 + 1, img.height - 1)
        val wx = cx - x0
        val wy = cy - y0
        val p00 = img.pixels[y0 * img.width + x0]
        val p10 = img.pixels[y0 * img.width + x1]
        val p01 = img.pixels[y1 * img.width + x0]
        val p11 = img.pixels[y1 * img.width + x1]
        var out = 0xFF shl 24
        var shift = 0
        while (shift <= 16) {
            val c00 = (p00 shr shift) and 0xFF
            val c10 = (p10 shr shift) and 0xFF
            val c01 = (p01 shr shift) and 0xFF
            val c11 = (p11 shr shift) and 0xFF
            val top = c00 + (c10 - c00) * wx
            val bottom = c01 + (c11 - c01) * wx
            out = out or ((top + (bottom - top) * wy + 0.5f).toInt().coerceIn(0, 255) shl shift)
            shift += 8
        }
        return out
    }
}

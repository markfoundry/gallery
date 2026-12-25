package com.markfoundry.gallery.ml.smart

import com.markfoundry.gallery.ml.ArgbImage
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The CLIP image input, as Hugging Face's `CLIPImageProcessor` makes it for ViT-B/32 (`preprocessor_config.json`):
 * resize so the shortest side is 224 with PIL's bicubic filter (`resample` 3), centre crop 224 x 224, rescale by 1/255,
 * normalise with CLIP's mean and std, channels first (NCHW, R G B). The resize is PIL's: a = -0.5, the filter support
 * widened by the scale when shrinking (so a shrink averages instead of skipping pixels), each pass rounded and clipped to
 * 0..255 as PIL does for 8-bit images, horizontal pass first. Only the cropped part is computed. Pure: unit tested by
 * hand-computed values.
 */
object ClipPreprocess {
    const val SIZE = 224
    val MEAN = floatArrayOf(0.48145466f, 0.4578275f, 0.40821073f)
    val STD = floatArrayOf(0.26862954f, 0.26130258f, 0.27577711f)

    /** Floats one image takes in a batch. */
    const val FLOATS = 3 * SIZE * SIZE

    /** Largest square thumbnail asked for (a panorama gets a short side under 224 and is scaled up instead). */
    const val MAX_THUMBNAIL_SIDE = 1024

    /** Bumped when anything here changes what an image becomes: stored vectors from another version are redone. */
    const val VERSION = 1

    private const val A = -0.5
    private const val SUPPORT = 2.0

    /** HF `get_resize_output_image_size(size=224, default_to_square=False)`: short side 224, long side truncated. */
    fun resizedSize(width: Int, height: Int): Pair<Int, Int> =
        if (width <= height) SIZE to (SIZE.toLong() * height / width).toInt() else (SIZE.toLong() * width / height).toInt() to SIZE

    /** HF `center_crop`: left and top of the 224 square, by floor division. */
    fun cropOrigin(width: Int, height: Int): Pair<Int, Int> = (width - SIZE) / 2 to (height - SIZE) / 2

    /**
     * The square size to ask `ContentResolver.loadThumbnail` for, from the photo's own [width] and [height]. Android
     * shrinks its thumbnail by `max(w / W, h / H)` (whole steps); a square of 224 x long/short keeps the result's short
     * side at 224 or more, however the photo is turned. Unknown sizes are taken as 4:3.
     */
    fun thumbnailSide(width: Int, height: Int): Int {
        val long = if (width > 0 && height > 0) max(width, height).toDouble() else 4.0
        val short = if (width > 0 && height > 0) min(width, height).toDouble() else 3.0
        return min(MAX_THUMBNAIL_SIDE, ceil(SIZE * long / short).toInt())
    }

    /** PIL's resampling taps: output `i` reads [count] inputs from [start], weights at `i * stride`. */
    class Coeffs(val start: IntArray, val count: IntArray, val weights: FloatArray, val stride: Int)

    private fun bicubic(v: Double): Double {
        val x = if (v < 0) -v else v
        return when {
            x < 1.0 -> ((A + 2.0) * x - (A + 3.0)) * x * x + 1
            x < 2.0 -> (((x - 5) * x + 8) * x - 4) * A
            else -> 0.0
        }
    }

    /** PIL `precompute_coeffs` for the whole range, bicubic. */
    fun coefficients(inSize: Int, outSize: Int): Coeffs {
        val scale = inSize.toDouble() / outSize
        val filterScale = max(scale, 1.0)
        val support = SUPPORT * filterScale
        val stride = ceil(support).toInt() * 2 + 1
        val start = IntArray(outSize)
        val count = IntArray(outSize)
        val weights = FloatArray(outSize * stride)
        val w = DoubleArray(stride)
        for (xx in 0 until outSize) {
            val center = (xx + 0.5) * scale
            // C's (int) cast truncates toward zero; so does toInt().
            val xmin = max((center - support + 0.5).toInt(), 0)
            val xmax = min((center + support + 0.5).toInt(), inSize) - xmin
            var sum = 0.0
            for (x in 0 until xmax) {
                w[x] = bicubic((x + xmin - center + 0.5) / filterScale)
                sum += w[x]
            }
            for (x in 0 until xmax) weights[xx * stride + x] = (if (sum != 0.0) w[x] / sum else 0.0).toFloat()
            start[xx] = xmin
            count[xx] = xmax
        }
        return Coeffs(start, count, weights, stride)
    }

    private val LUT: Array<FloatArray> = Array(3) { c -> FloatArray(256) { v -> (v / 255f - MEAN[c]) / STD[c] } }

    private fun clip8(v: Float): Int {
        val r = floor(v + 0.5f).toInt()
        return if (r < 0) 0 else if (r > 255) 255 else r
    }

    /** Writes [img]'s [FLOATS] values into [out] from [offset]: R plane, G plane, B plane, rows top to bottom. */
    fun write(img: ArgbImage, out: FloatArray, offset: Int) {
        require(out.size >= offset + FLOATS) { "ClipPreprocess.write: no room at $offset" }
        val (rw, rh) = resizedSize(img.width, img.height)
        val (left, top) = cropOrigin(rw, rh)
        val hx = if (rw == img.width) null else coefficients(img.width, rw)
        val vy = if (rh == img.height) null else coefficients(img.height, rh)
        // Input rows the cropped output rows read.
        val rowFrom = vy?.start?.get(top) ?: top
        val rowTo = if (vy != null) vy.start[top + SIZE - 1] + vy.count[top + SIZE - 1] else top + SIZE
        val rows = rowTo - rowFrom
        // Pass 1, horizontal: the 224 cropped columns of each needed row, packed 0xRRGGBB after PIL's clip.
        val mid = IntArray(rows * SIZE)
        for (r in 0 until rows) {
            val base = (rowFrom + r) * img.width
            for (i in 0 until SIZE) {
                val xx = left + i
                mid[r * SIZE + i] = if (hx == null) {
                    img.pixels[base + xx] and 0xFFFFFF
                } else {
                    var rs = 0f
                    var gs = 0f
                    var bs = 0f
                    val s = hx.start[xx]
                    val k = xx * hx.stride
                    for (t in 0 until hx.count[xx]) {
                        val p = img.pixels[base + s + t]
                        val wt = hx.weights[k + t]
                        rs += ((p shr 16) and 0xFF) * wt
                        gs += ((p shr 8) and 0xFF) * wt
                        bs += (p and 0xFF) * wt
                    }
                    (clip8(rs) shl 16) or (clip8(gs) shl 8) or clip8(bs)
                }
            }
        }
        // Pass 2, vertical, straight into the normalised planes.
        val plane = SIZE * SIZE
        val lr = LUT[0]
        val lg = LUT[1]
        val lb = LUT[2]
        for (j in 0 until SIZE) {
            val yy = top + j
            for (i in 0 until SIZE) {
                val rgb = if (vy == null) {
                    mid[(yy - rowFrom) * SIZE + i]
                } else {
                    var rs = 0f
                    var gs = 0f
                    var bs = 0f
                    val s = vy.start[yy] - rowFrom
                    val k = yy * vy.stride
                    for (t in 0 until vy.count[yy]) {
                        val p = mid[(s + t) * SIZE + i]
                        val wt = vy.weights[k + t]
                        rs += ((p shr 16) and 0xFF) * wt
                        gs += ((p shr 8) and 0xFF) * wt
                        bs += (p and 0xFF) * wt
                    }
                    (clip8(rs) shl 16) or (clip8(gs) shl 8) or clip8(bs)
                }
                val o = offset + j * SIZE + i
                out[o] = lr[(rgb shr 16) and 0xFF]
                out[o + plane] = lg[(rgb shr 8) and 0xFF]
                out[o + 2 * plane] = lb[rgb and 0xFF]
            }
        }
    }
}

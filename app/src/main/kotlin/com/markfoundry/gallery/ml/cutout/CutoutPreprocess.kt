package com.markfoundry.gallery.ml.cutout

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Shrinks (or grows) a picture to [dstW] x [dstH] by averaging, fed a band of rows at a time so the whole photo never
 * has to sit in one array. Each source pixel adds to every output pixel it overlaps, by the overlapped area (an output
 * pixel is one unit wide, so its weights add up to 1 and no division is needed): an area average when shrinking (no
 * aliasing) and blocks of the same colour when growing. The result is interleaved R, G, B per output pixel, 0 to 255;
 * alpha is ignored (rembg converts to RGB the same way).
 */
class BoxDownsampler(private val srcW: Int, private val srcH: Int, private val dstW: Int, private val dstH: Int) {
    private val acc = FloatArray(dstW * dstH * 3)
    private val xs = Axis(srcW, dstW)
    private val ys = Axis(srcH, dstH)

    /** Output cells a source index overlaps (from [first], [count] of them) and by how much of the source pixel. */
    private class Axis(src: Int, dst: Int) {
        private val scale = dst.toDouble() / src // output pixels per source pixel
        val first = IntArray(src)
        val count = IntArray(src)
        val weights = ArrayList<FloatArray>(src)

        init {
            for (s in 0 until src) {
                val from = s * scale
                val to = (s + 1) * scale
                val a = min(dst - 1, floor(from + EPS).toInt())
                val b = min(dst - 1, max(a, floor(to - EPS).toInt()))
                first[s] = a
                count[s] = b - a + 1
                // Share of this source pixel that lies in each output cell, in output units (so they add up to [scale]).
                weights += FloatArray(b - a + 1) { k -> (min(to, a + k + 1.0) - max(from, (a + k).toDouble())).toFloat().coerceAtLeast(0f) }
            }
        }
    }

    /** Adds [rows] rows of straight ARGB pixels (row-major, [srcW] wide) starting at source row [firstRow]. */
    fun addRows(firstRow: Int, argb: IntArray, rows: Int) {
        for (r in 0 until rows) {
            val y = firstRow + r
            val yFirst = ys.first[y]
            val yCount = ys.count[y]
            val yWeights = ys.weights[y]
            val base = r * srcW
            for (x in 0 until srcW) {
                val p = argb[base + x]
                val red = ((p shr 16) and 0xFF).toFloat()
                val green = ((p shr 8) and 0xFF).toFloat()
                val blue = (p and 0xFF).toFloat()
                val xFirst = xs.first[x]
                val xWeights = xs.weights[x]
                for (j in 0 until yCount) {
                    val rowBase = (yFirst + j) * dstW
                    val wy = yWeights[j]
                    for (i in 0 until xs.count[x]) {
                        val w = wy * xWeights[i]
                        val o = (rowBase + xFirst + i) * 3
                        acc[o] += red * w
                        acc[o + 1] += green * w
                        acc[o + 2] += blue * w
                    }
                }
            }
        }
    }

    /** The averaged picture, interleaved RGB, 0 to 255. Call once, after every row was added. */
    fun result(): FloatArray = acc

    private companion object {
        const val EPS = 1e-9
    }
}

/** What U-2-Net small was trained to see, the way rembg feeds it (`rembg/sessions/u2net.py`, `normalize`). */
object ModelInput {
    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    /**
     * [rgb] (interleaved, 0 to 255, [width] x [height]) as the model's input: every value divided by the largest value
     * in the picture, then (v - mean) / std per channel, laid out planar R, G, B (NCHW without the batch axis). A
     * black picture is divided by 1 instead of 0.
     */
    fun normalise(rgb: FloatArray, width: Int, height: Int = width): FloatArray {
        val n = width * height
        require(rgb.size == n * 3) { "expected ${n * 3} values, got ${rgb.size}" }
        var peak = 0f
        for (v in rgb) if (v > peak) peak = v
        val inv = if (peak > 0f) 1f / peak else 1f
        val out = FloatArray(n * 3)
        for (i in 0 until n) {
            for (c in 0 until 3) out[c * n + i] = (rgb[i * 3 + c] * inv - MEAN[c]) / STD[c]
        }
        return out
    }
}

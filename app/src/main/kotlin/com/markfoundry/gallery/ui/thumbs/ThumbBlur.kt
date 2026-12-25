package com.markfoundry.gallery.ui.thumbs

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The blurred tile of a private folder (docs/PRIVATE-BLUR.md). It is made from the system thumbnail while the thumbnail
 * loads and replaces it: the sharp pixels never reach the image cache, so nothing can show them later, on any
 * Android version (the system's `RenderEffect` blur needs Android 12 and would keep the sharp bitmap in memory).
 * The picture is averaged down to [LONG_SIDE] pixels, softened with two box blurs and drawn enlarged (bilinear), which
 * leaves colour and light but no shape finer than about a tenth of the tile. Pure Kotlin on ARGB ints, so a test
 * can look at the pixels.
 */
object ThumbBlur {
    /** The long side of the blurred picture, in pixels. */
    const val LONG_SIDE = 24

    /** The most pixels a blurred tile's source is decoded at: it ends as [LONG_SIDE], so a full-size thumbnail (6.5 MB of pixels) is wasted work. */
    const val DECODE_PX = 96
    private const val RADIUS = 2
    private const val PASSES = 2

    /** A small picture and its size. */
    class Soft(val pixels: IntArray, val width: Int, val height: Int)

    /** The size to ask the system for when a tile is [requested] px: a blurred one never needs more than [DECODE_PX]. */
    fun decodePx(requested: Int, blurred: Boolean): Int = if (blurred) min(requested, DECODE_PX) else requested

    /** The size the blurred picture of a [width] x [height] source has: [LONG_SIDE] on the long side, the same shape, never enlarged. */
    fun sizeFor(width: Int, height: Int): Pair<Int, Int> {
        val w = max(width, 1)
        val h = max(height, 1)
        val long = max(w, h)
        if (long <= LONG_SIDE) return w to h
        val scale = LONG_SIDE.toDouble() / long
        return max(1, (w * scale).roundToInt()) to max(1, (h * scale).roundToInt())
    }

    /** [pixels] ([width] x [height], ARGB) averaged down to [toWidth] x [toHeight]: every source pixel counts by the share of its cell it covers. Opaque. */
    fun shrink(pixels: IntArray, width: Int, height: Int, toWidth: Int, toHeight: Int): IntArray {
        val out = IntArray(toWidth * toHeight)
        val cellW = width.toDouble() / toWidth
        val cellH = height.toDouble() / toHeight
        for (dy in 0 until toHeight) {
            val y0 = dy * cellH
            val y1 = y0 + cellH
            for (dx in 0 until toWidth) {
                val x0 = dx * cellW
                val x1 = x0 + cellW
                var r = 0.0
                var g = 0.0
                var b = 0.0
                var total = 0.0
                for (y in floor(y0).toInt() until min(ceil(y1).toInt(), height)) {
                    val wy = min(y1, y + 1.0) - max(y0, y.toDouble())
                    for (x in floor(x0).toInt() until min(ceil(x1).toInt(), width)) {
                        val weight = wy * (min(x1, x + 1.0) - max(x0, x.toDouble()))
                        val p = pixels[y * width + x]
                        r += ((p shr 16) and 0xFF) * weight
                        g += ((p shr 8) and 0xFF) * weight
                        b += (p and 0xFF) * weight
                        total += weight
                    }
                }
                out[dy * toWidth + dx] = if (total <= 0.0) OPAQUE else rgb((r / total).roundToInt(), (g / total).roundToInt(), (b / total).roundToInt())
            }
        }
        return out
    }

    /** [pixels] blurred by [PASSES] box blurs of [radius] in both directions; the edge pixels repeat. Opaque. */
    fun soften(pixels: IntArray, width: Int, height: Int, radius: Int = RADIUS, passes: Int = PASSES): IntArray {
        val r = IntArray(pixels.size) { (pixels[it] shr 16) and 0xFF }
        val g = IntArray(pixels.size) { (pixels[it] shr 8) and 0xFF }
        val b = IntArray(pixels.size) { pixels[it] and 0xFF }
        repeat(passes) {
            for (c in arrayOf(r, g, b)) {
                box(c, width, height, radius, horizontal = true)
                box(c, width, height, radius, horizontal = false)
            }
        }
        return IntArray(pixels.size) { rgb(r[it], g[it], b[it]) }
    }

    /** The whole recipe: shrink to [sizeFor], then soften. */
    fun blurred(pixels: IntArray, width: Int, height: Int): Soft {
        val (w, h) = sizeFor(width, height)
        return Soft(soften(shrink(pixels, width, height, w, h), w, h), w, h)
    }

    private const val OPAQUE = 0xFF shl 24

    private fun rgb(r: Int, g: Int, b: Int): Int = OPAQUE or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    private fun box(channel: IntArray, width: Int, height: Int, radius: Int, horizontal: Boolean) {
        val lines = if (horizontal) height else width
        val length = if (horizontal) width else height
        val step = if (horizontal) 1 else width
        val window = 2 * radius + 1
        val copy = IntArray(length)
        for (line in 0 until lines) {
            val start = if (horizontal) line * width else line
            for (i in 0 until length) copy[i] = channel[start + i * step]
            for (i in 0 until length) {
                var sum = 0
                for (k in -radius..radius) sum += copy[(i + k).coerceIn(0, length - 1)]
                channel[start + i * step] = (sum + window / 2) / window
            }
        }
    }
}

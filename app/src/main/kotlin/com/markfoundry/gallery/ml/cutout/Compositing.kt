package com.markfoundry.gallery.ml.cutout

import kotlin.math.roundToInt

/** Alpha maths on straight (not premultiplied) ARGB ints, the form `Bitmap.setPixels` and PNG use. */
object Compositing {
    const val WHITE = 0xFFFFFFFF.toInt()

    /** Below this alpha (of 255) a pixel is dropped: the model's faint haze would otherwise carry the old background's colour. */
    const val MIN_ALPHA = 4

    /**
     * [argb] with its alpha scaled by [matte] (0 to 255). A result below [MIN_ALPHA] is 0 in all four channels: a PNG
     * that dropped its alpha channel would otherwise show the background that was cut away.
     */
    fun withMatte(argb: Int, matte: Int): Int {
        val a = argb ushr 24
        val scaled = if (a == 255) matte else (a * matte + 127) / 255
        return if (scaled < MIN_ALPHA) 0 else (scaled shl 24) or (argb and 0x00FFFFFF)
    }

    /** Scales the alpha of the first [count] pixels of [pixels] by the matte bytes from [matteOffset] on. */
    fun applyMatteRow(pixels: IntArray, count: Int, matte: ByteArray, matteOffset: Int) {
        for (i in 0 until count) pixels[i] = withMatte(pixels[i], matte[matteOffset + i].toInt() and 0xFF)
    }

    /**
     * [src] over [dst], both straight ARGB. Over an opaque [dst] the result is opaque; over nothing it is [src]. A pixel
     * fainter than [MIN_ALPHA] counts as nothing, and what comes out of nothing is 0, never a colour with no alpha.
     */
    fun over(src: Int, dst: Int): Int {
        val sa = src ushr 24
        if (sa == 255) return src
        val da = dst ushr 24
        if (sa < MIN_ALPHA) return if (da < MIN_ALPHA) 0 else dst
        if (da < MIN_ALPHA) return src
        // Out alpha = sa + da (1 - sa); colour = (src sa + dst da (1 - sa)) / out alpha.
        val sf = sa / 255f
        val df = da / 255f * (1f - sf)
        val outA = sf + df
        fun channel(shift: Int): Int {
            val s = (src shr shift) and 0xFF
            val d = (dst shr shift) and 0xFF
            return ((s * sf + d * df) / outA).roundToInt().coerceIn(0, 255)
        }
        val a = (outA * 255f).roundToInt().coerceIn(0, 255)
        return (a shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}

/** The grey squares behind a transparent picture. */
object Checkerboard {
    /** The colour at ([x], [y]) of an endless board with [cell]-pixel squares, [light] first. */
    fun colorAt(x: Int, y: Int, cell: Int, light: Int, dark: Int): Int =
        if (((x / cell) + (y / cell)) % 2 == 0) light else dark

    /** One repeating tile (2 x 2 squares) as ARGB pixels, row-major, `2 * cell` wide. */
    fun tile(cell: Int, light: Int, dark: Int): IntArray {
        val side = 2 * cell
        return IntArray(side * side) { colorAt(it % side, it / side, cell, light, dark) }
    }
}

package com.markfoundry.gallery.ml.cutout

import kotlin.math.max
import kotlin.math.sqrt

data class PixelSize(val width: Int, val height: Int)

/** Every size cap of "Cut out subject", in one place so memory stays bounded and the tests can pin it. */
object CutoutSizing {
    /** U-2-Net small takes a 320 x 320 picture. */
    const val MODEL_SIZE = 320

    /** The decoded working copy and the exported PNG stay within this many pixels (a 12 MP photo is 48 MB as ARGB). */
    const val MAX_OUTPUT_PIXELS = 12_000_000

    /** The preview on screen: no phone shows more than this along one side. */
    const val PREVIEW_MAX_SIDE = 1600

    /** A sticker is made at most this big along its long side (outline, canvas padding included before the cap). */
    const val STICKER_MAX_SIDE = 2048

    /** [width] x [height] scaled down, never up, until it holds at most [maxPixels]; neither side below 1. */
    fun fit(width: Int, height: Int, maxPixels: Int = MAX_OUTPUT_PIXELS): PixelSize {
        val w = max(1, width)
        val h = max(1, height)
        val pixels = w.toLong() * h
        if (pixels <= maxPixels) return PixelSize(w, h)
        val scale = sqrt(maxPixels.toDouble() / pixels)
        var nw = max(1, (w * scale).toInt())
        var nh = max(1, (h * scale).toInt())
        // Truncation keeps the product at or under the cap; a very thin picture can still round a side up to 1.
        while (nw.toLong() * nh > maxPixels && nh > 1) nh--
        while (nw.toLong() * nh > maxPixels && nw > 1) nw--
        return PixelSize(nw, nh)
    }

    /** [width] x [height] scaled down, never up, until its long side is at most [maxSide]. */
    fun fitLongSide(width: Int, height: Int, maxSide: Int): PixelSize {
        val w = max(1, width)
        val h = max(1, height)
        val long = max(w, h)
        if (long <= maxSide) return PixelSize(w, h)
        val scale = maxSide.toDouble() / long
        return PixelSize(max(1, Math.round(w * scale).toInt()), max(1, Math.round(h * scale).toInt()))
    }

    /** How far the shape of a matte may be from the photo's (a crop box of a few pixels, rounding of a small preview). */
    private const val SHAPE_TOLERANCE = 0.03

    /**
     * A matte made on a [width] x [height] picture can belong to a photo of [photoWidth] x [photoHeight] (the library's figures, which
     * may be either way up and need not be the decoder's to the pixel): the shape is the same within [SHAPE_TOLERANCE]. An unknown
     * photo size (0) passes. It catches a photo whose shape changed (a crop); a turn of 90 degrees is only the other way up, and the
     * app's write count in the cache key is what catches that.
     */
    fun previewMatches(width: Int, height: Int, photoWidth: Int, photoHeight: Int): Boolean {
        if (photoWidth <= 0 || photoHeight <= 0 || width <= 0 || height <= 0) return true
        val matte = width.toDouble() / height
        val photo = photoWidth.toDouble() / photoHeight
        fun near(a: Double, b: Double) = kotlin.math.abs(a - b) <= SHAPE_TOLERANCE * b
        return near(matte, photo) || near(matte, 1.0 / photo)
    }
}

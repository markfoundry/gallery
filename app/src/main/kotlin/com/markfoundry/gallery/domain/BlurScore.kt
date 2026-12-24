package com.markfoundry.gallery.domain

import com.markfoundry.gallery.edit.Pixels
import com.markfoundry.gallery.edit.Raster
import com.markfoundry.gallery.edit.Resample
import kotlin.math.sqrt

/**
 * Blur estimate (5.36): the variance of the Laplacian of a grayscale copy whose long side is [SIDE] px.
 * Sharp edges give large second derivatives, so a high score is sharp. The score depends on content
 * (a plain wall is "smooth" without being out of focus), so pictures with almost no detail are not
 * judged at all, and the thresholds are deliberately cautious: the UI says "Blur is estimated".
 */
object BlurScore {
    const val SIDE = 128

    /** Under this the photo is "Very blurry". Calibrated on synthetic edges; check against real libraries. */
    const val VERY_BLURRY = 15f

    /** Under this (and above [VERY_BLURRY]) the photo is "Slightly blurry". */
    const val SLIGHTLY_BLURRY = 45f

    /** Grey standard deviation under which a picture has too little detail to judge. */
    const val MIN_DETAIL = 10f

    enum class Level(val label: String) { SHARP("Sharp"), SLIGHTLY("Slightly blurry"), VERY("Very blurry"), UNKNOWN("Not judged") }

    /** Luma plane of [src] scaled so its long side is at most [SIDE]: (width, height, plane). */
    fun grayPlane(src: Raster): Triple<Int, Int, FloatArray> {
        val (w, h) = Resample.fit(src.width, src.height, SIDE)
        val small = Resample.downscale(src, w, h)
        return Triple(w, h, FloatArray(w * h) { Pixels.luma(small.pixels[it]) })
    }

    /** Variance of the 4-neighbour Laplacian over the interior pixels. */
    fun score(gray: FloatArray, w: Int, h: Int): Float {
        if (w < 3 || h < 3) return 0f
        var sum = 0.0
        var sum2 = 0.0
        var n = 0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val lap = (gray[i - 1] + gray[i + 1] + gray[i - w] + gray[i + w] - 4 * gray[i]).toDouble()
            sum += lap
            sum2 += lap * lap
            n++
        }
        val mean = sum / n
        return (sum2 / n - mean * mean).toFloat()
    }

    /** Standard deviation of the grey values. */
    fun detail(gray: FloatArray): Float {
        if (gray.isEmpty()) return 0f
        val mean = gray.average()
        return sqrt(gray.sumOf { (it - mean) * (it - mean) } / gray.size).toFloat()
    }

    fun level(score: Float, detail: Float): Level = when {
        detail < MIN_DETAIL -> Level.UNKNOWN
        score < VERY_BLURRY -> Level.VERY
        score < SLIGHTLY_BLURRY -> Level.SLIGHTLY
        else -> Level.SHARP
    }
}

package com.markfoundry.gallery.convert

import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * "About 3.4 GB smaller (estimate)" before a run (plan f): a few eligible photos, spread over the size range, are
 * really converted into the cache, and their size ratio is applied to everything eligible. Also how much free space a
 * run needs: the HEICs are written while the JPGs still hold their space in Trash.
 */
object SpaceEstimate {
    const val SAMPLES = 6
    const val MIN_PASSED = 3
    const val FREE_MARGIN = 500_000_000L

    /** One sample: its JPG size and the HEIC's, or null when it did not pass (kept as JPG). */
    data class Sample(val jpgBytes: Long, val heicBytes: Long?)

    /** Indices into [sizes] of [n] photos evenly spaced by size rank, the smallest and the largest included. */
    fun samplePicks(sizes: List<Long>, n: Int = SAMPLES): List<Int> {
        if (sizes.size <= n) return sizes.indices.toList()
        val byRank = sizes.indices.sortedBy { sizes[it] }
        return (0 until n).map { k -> byRank[(k * (sizes.size - 1) / (n - 1).toDouble()).roundToInt()] }.distinct()
    }

    /** Bytes of HEIC per byte of JPG over the samples that passed; null with fewer than [MIN_PASSED]. */
    fun ratio(samples: List<Sample>): Double? {
        val ok = samples.filter { it.heicBytes != null && it.jpgBytes > 0 }
        if (ok.size < MIN_PASSED) return null
        return ok.sumOf { it.heicBytes!! }.toDouble() / ok.sumOf { it.jpgBytes }
    }

    fun saving(totalBytes: Long, ratio: Double): Long = (totalBytes * (1 - ratio)).roundToLong().coerceAtLeast(0)

    /** Free space a run must start with: every HEIC, plus a margin so the phone is never filled up. */
    fun neededFree(totalBytes: Long, ratio: Double): Long = (totalBytes * ratio).roundToLong() + FREE_MARGIN
}

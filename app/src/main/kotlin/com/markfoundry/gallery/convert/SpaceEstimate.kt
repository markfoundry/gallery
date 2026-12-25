package com.markfoundry.gallery.convert

import kotlin.math.roundToInt

/**
 * "About 3.4 GB smaller (estimate)" before a run (plan f): a few eligible photos, spread over the size range, are
 * really converted into the cache ([Decision] holds what came back and applies it to everything eligible, including
 * how much free space a run needs: the HEICs are written while the JPGs still hold their space in Trash).
 */
object SpaceEstimate {
    const val SAMPLES = 6
    /** Samples that must pass at the chosen quality for a run to be offered (the per-photo check does the rest). */
    const val MIN_PASSED = 2
    const val FREE_MARGIN = 500_000_000L

    /** Indices into [sizes] of [n] photos evenly spaced by size rank, the smallest and the largest included. */
    fun samplePicks(sizes: List<Long>, n: Int = SAMPLES): List<Int> {
        if (sizes.size <= n) return sizes.indices.toList()
        val byRank = sizes.indices.sortedBy { sizes[it] }
        return (0 until n).map { k -> byRank[(k * (sizes.size - 1) / (n - 1).toDouble()).roundToInt()] }.distinct()
    }
}

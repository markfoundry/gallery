package com.markfoundry.gallery.convert

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the sample picker knows of an eligible photo without reading it: its size, and two kinds worth one sample each. */
data class PickCandidate(val sizeBytes: Long, val portrait: Boolean = false, val night: Boolean = false)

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

    /** The smallest share of photos (by size) and the files under this many bytes are never sampled: a tiny file cannot sink the estimate. */
    const val LOW_SHARE = 0.15
    const val MIN_SAMPLE_BYTES = 400_000L

    /** A photo taken from this hour in the evening until [NIGHT_UNTIL_HOUR] in the morning (local time) is a "night shot". UNVERIFIED guess. */
    const val NIGHT_FROM_HOUR = 21
    const val NIGHT_UNTIL_HOUR = 5

    fun isNight(takenMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (takenMs <= 0) return false
        val hour = Instant.ofEpochMilli(takenMs).atZone(zone).hour
        return hour >= NIGHT_FROM_HOUR || hour < NIGHT_UNTIL_HOUR
    }

    /**
     * Indices into [pool] of [n] photos, smallest first: from the middle of the sizes (not the smallest [LOW_SHARE], not
     * under [MIN_SAMPLE_BYTES]; if that leaves fewer than [n], the [n] largest), evenly spread over that band with both
     * of its ends in, and, when the band has them, the portrait and the night shot nearest its middle (each takes the
     * place of the nearest even pick). Ties in size go by position, so the same library always gives the same picks.
     */
    fun samplePicks(pool: List<PickCandidate>, n: Int = SAMPLES): List<Int> {
        require(n >= 2) { "samplePicks: needs at least two samples" }
        val order = pool.indices.sortedWith(compareBy({ pool[it].sizeBytes }, { it }))
        if (order.size <= n) return order
        var band = order.drop((order.size * LOW_SHARE).toInt()).filter { pool[it].sizeBytes >= MIN_SAMPLE_BYTES }
        if (band.size < n) band = order.takeLast(n)
        val m = band.size
        val middle = (m - 1) / 2.0
        fun nearestMiddle(pos: List<Int>) = pos.minWithOrNull(compareBy({ abs(it - middle) }, { it }))

        val chosen = LinkedHashSet<Int>()
        val portrait = nearestMiddle(band.indices.filter { pool[band[it]].portrait })?.also { chosen += it }
        nearestMiddle(band.indices.filter { pool[band[it]].night && it != portrait })?.also { chosen += it }

        // n target ranks over the band, both ends included; each special pick takes over the nearest target.
        val targets = (0 until n).map { j -> (j * (m - 1) / (n - 1).toDouble()).roundToInt() }.toMutableList()
        for (pos in chosen) targets.remove(targets.minWithOrNull(compareBy({ abs(it - pos) }, { it }))!!)
        for (t in targets) {
            chosen += (0 until m).flatMap { d -> listOf(t - d, t + d) }.first { it in 0 until m && it !in chosen }
        }
        return chosen.sorted().map { band[it] }
    }
}

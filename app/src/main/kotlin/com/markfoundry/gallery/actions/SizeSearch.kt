package com.markfoundry.gallery.actions

import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Chooses the quality of a lossy re-encode (HEIC, lossy WebP) so the copy lands near the size of the file it replaces
 * and never passes [RotateRules.MAX_SIZE_RATIO] times it. The size is not known before an encode, so the quality is
 * found by a few encodes: the next one is predicted from the sizes so far (the size of a lossy file grows about 5 %
 * for each step of quality, and the prediction is refined between two tries that bracket the aim).
 */
object SizeSearch {
    class Found<T>(val quality: Int, val bytes: Long, val value: T)

    /** The size change per step of quality (ln), used until two tries bracket the aim. */
    private const val SLOPE = 0.05

    /**
     * [encode] makes the file at quality [low]..[high] and returns its size and a value (the file); null when it cannot.
     * Tries [start] first, stops when a copy lands within 0.9 to 1.1 times [source] bytes or after [maxTries] encodes, and
     * returns the highest quality that stayed within [aim] times [source], else the smallest within [cap] times it, else
     * null. Every value that is not returned goes to [discard].
     */
    fun <T> find(
        source: Long,
        start: Int,
        low: Int,
        high: Int,
        aim: Double = 1.1,
        cap: Double = RotateRules.MAX_SIZE_RATIO,
        maxTries: Int = 6,
        encode: (Int) -> Pair<Long, T>?,
        discard: (T) -> Unit,
    ): Found<T>? {
        require(low <= high && source > 0) { "SizeSearch.find: $low..$high for $source bytes" }
        val aimBytes = source * aim
        val capBytes = source * cap
        val windowBytes = source * (aim - 0.2)
        val centre = source * (aim - 0.1)
        var fit: Found<T>? = null
        var spare: Found<T>? = null
        var under: Pair<Int, Long>? = null
        var over: Pair<Int, Long>? = null
        val seen = HashSet<Int>()
        var q = start.coerceIn(low, high)
        var tries = 0
        while (tries < maxTries && seen.add(q)) {
            val (bytes, value) = encode(q) ?: break
            tries++
            if (bytes <= aimBytes) {
                val best = fit
                if (best == null || q > best.quality) {
                    best?.let { discard(it.value) }
                    fit = Found(q, bytes, value)
                } else {
                    discard(value)
                }
                if (under == null || q > under.first) under = q to bytes
                if (bytes >= windowBytes) break
            } else {
                val keep = spare
                if (bytes <= capBytes && (keep == null || bytes < keep.bytes)) {
                    keep?.let { discard(it.value) }
                    spare = Found(q, bytes, value)
                } else {
                    discard(value)
                }
                if (over == null || q < over.first) over = q to bytes
            }
            q = next(under, over, centre, low, high) ?: break
        }
        val result = fit ?: spare
        if (result !== spare) spare?.let { discard(it.value) }
        return result
    }

    private fun next(under: Pair<Int, Long>?, over: Pair<Int, Long>?, centre: Double, low: Int, high: Int): Int? = when {
        under != null && over != null -> {
            if (over.first - under.first <= 1) {
                null
            } else {
                val t = ln(centre / under.second) / ln(over.second.toDouble() / under.second)
                (under.first + (t * (over.first - under.first)).roundToInt()).coerceIn(under.first + 1, over.first - 1)
            }
        }
        under != null -> if (under.first >= high) null else (under.first + step(ln(centre / under.second))).coerceAtMost(high)
        over != null -> if (over.first <= low) null else (over.first - step(ln(over.second / centre))).coerceAtLeast(low)
        else -> null
    }

    private fun step(logRatio: Double): Int = ceil(logRatio / SLOPE).toInt().coerceAtLeast(1)
}

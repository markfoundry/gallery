package com.markfoundry.gallery.perf

/**
 * Turns "this scan may use [cores] cores on average" into sleeps between photos. After each unit of work the caller
 * says how much CPU the process spent ([cpuMs], all threads: the scan thread, ONNX's pool, the garbage collector it
 * causes) and how long the unit took on the wall clock ([wallMs]); the unit is owed `cpu / cores - wall` ms of sleep.
 *
 * - A debt under [minSleepMs] is carried to the next unit instead of slept in tiny pieces (timer slack would make them
 *   longer than asked), so work runs in slices of several photos when photos are fast: the slice size adapts itself.
 * - A unit that mostly waited (for the media provider's thumbnail, say) owes nothing, and never banks credit: waiting
 *   does not let the next unit run flat out.
 * - One sleep is at most [maxSleepMs]; a debt beyond that is dropped, so a stuck clock cannot freeze a scan.
 */
class DutyCycle(private val minSleepMs: Long = MIN_SLEEP_MS, private val maxSleepMs: Long = MAX_SLEEP_MS) {
    private var owed = 0.0

    /** Milliseconds to sleep now (0 when the debt is still small and was carried). */
    fun sleepAfter(cpuMs: Long, wallMs: Long, cores: Float): Long {
        require(cores >= 0.001f) { "DutyCycle.sleepAfter: cores must be at least 0.001, was $cores" }
        // Cores come as a Float (0.4f is 0.4000000059...): round to thousandths so 50 ms at 0.4 core is 125, not 124.99999.
        val share = Math.round(cores * 1000f) / 1000.0
        owed = (owed + cpuMs / share - wallMs + EPSILON).coerceAtLeast(0.0)
        if (owed < minSleepMs) return 0L
        if (owed > maxSleepMs) {
            owed = 0.0
            return maxSleepMs
        }
        val sleep = owed.toLong()
        owed -= sleep
        return sleep
    }

    fun reset() {
        owed = 0.0
    }

    companion object {
        const val MIN_SLEEP_MS = 25L
        const val MAX_SLEEP_MS = 4_000L
        private const val EPSILON = 1e-6
    }
}

/**
 * How long a paused scan waits before it looks at the phone again: [firstMs], doubling up to [maxMs]. [startMs]
 * continues an earlier run's backoff after a restart (clamped into the range).
 */
class Backoff(private val firstMs: Long = 5_000, private val maxMs: Long = 60_000, startMs: Long = firstMs) {
    private var next = startMs.coerceIn(firstMs, maxMs)

    fun next(): Long {
        val now = next
        next = (next * 2).coerceAtMost(maxMs)
        return now
    }

    /** What [next] will return, without moving on. */
    fun peek(): Long = next

    fun reset() {
        next = firstMs
    }
}

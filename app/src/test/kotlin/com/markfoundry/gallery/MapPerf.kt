package com.markfoundry.gallery

/**
 * The mean time of one [block] call in milliseconds, with sub-millisecond resolution: [runs] calls timed together, the
 * best of [rounds] such rounds (load only ever makes a round slower), after a warm-up that lets the JIT compile it.
 *
 * Budgets in the map tests are set from numbers measured with this on a development machine (25 Dec 2026, Apple
 * silicon, JIT warm), then given about 10x room: a phone core is several times slower than that machine, a loaded CI
 * host slower again, and a 60 Hz frame is 16.7 ms. A limit this far under a frame still fails for what makes a map
 * janky (work per dot instead of per row, an allocation per dot, a scan of every cell), because those cost 10x or more.
 */
inline fun bestMeanMs(runs: Int = 100, rounds: Int = 5, block: () -> Unit): Double {
    repeat(runs.coerceAtLeast(20)) { block() }
    var best = Long.MAX_VALUE
    repeat(rounds) {
        val start = System.nanoTime()
        repeat(runs) { block() }
        best = minOf(best, System.nanoTime() - start)
    }
    return best / runs / 1e6
}

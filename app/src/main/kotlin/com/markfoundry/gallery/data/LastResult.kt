package com.markfoundry.gallery.data

/**
 * The last result of [compute], kept for inputs that are the very same objects (docs/PERFORMANCE.md). A screen that
 * leaves the navigation host loses what it remembered; with this, coming back to the same library costs nothing
 * instead of a pass over every item in the frame the screen returns. Compared by identity, never with equals: each
 * load publishes a new list, and comparing two 15,000-item lists is itself a pass over both. [stamp] is a plain value
 * that must also match (an hour, say, for results that depend on the time).
 */
class LastResult<A : Any, B : Any, R>(private val compute: (A, B) -> R) {
    private class Kept<A, B, R>(val a: A, val b: B, val stamp: Long, val result: R)

    @Volatile
    private var kept: Kept<A, B, R>? = null

    private fun keptFor(a: A, b: B, stamp: Long) = kept?.takeIf { it.a === a && it.b === b && it.stamp == stamp }

    @Synchronized
    operator fun invoke(a: A, b: B, stamp: Long = 0L): R {
        keptFor(a, b, stamp)?.let { return it.result }
        val r = compute(a, b)
        kept = Kept(a, b, stamp, r)
        return r
    }

    /**
     * The kept result when [a], [b] and [stamp] are the very ones it was worked out for, else null. Never computes
     * and never waits, so the main thread can ask while another thread works one out.
     */
    fun peek(a: A, b: B, stamp: Long = 0L): R? = keptFor(a, b, stamp)?.result
}

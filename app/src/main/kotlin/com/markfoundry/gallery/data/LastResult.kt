package com.markfoundry.gallery.data

/**
 * The last result of [compute], kept for inputs that are the very same objects (docs/PERFORMANCE.md). A screen that
 * leaves the navigation host loses what it remembered; with this, coming back to the same library costs nothing
 * instead of a pass over every item in the frame the screen returns. Compared by identity, never with equals: each
 * load publishes a new list, and comparing two 15,000-item lists is itself a pass over both. [stamp] is a plain value
 * that must also match (an hour, say, for results that depend on the time).
 */
class LastResult<A : Any, B : Any, R>(private val compute: (A, B) -> R) {
    private var a: A? = null
    private var b: B? = null
    private var stamp = 0L
    private var result: R? = null
    private var has = false

    @Synchronized
    operator fun invoke(a: A, b: B, stamp: Long = 0L): R {
        @Suppress("UNCHECKED_CAST")
        if (has && a === this.a && b === this.b && stamp == this.stamp) return result as R
        val r = compute(a, b)
        this.a = a
        this.b = b
        this.stamp = stamp
        result = r
        has = true
        return r
    }
}

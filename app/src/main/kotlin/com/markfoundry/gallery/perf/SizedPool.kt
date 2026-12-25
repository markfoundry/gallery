package com.markfoundry.gallery.perf

/**
 * Reuses big arrays of an exact size (a decoded photo's pixels, the planar floats for a model): a library full of 12 MP
 * photos asks for the same few sizes over and over, and each fresh 5 to 8 MB array is garbage the collector must chase
 * (the owner's phone spent about a fifth of a core in it during a scan). Keeps at most [maxKept] arrays, none above
 * [maxBytes], the latest first; [clear] empties it on a memory trim. A taken array belongs to the caller until given back.
 */
class SizedPool<T : Any>(
    private val maxKept: Int,
    private val maxBytes: Long,
    private val bytesPer: Int,
    private val create: (Int) -> T,
    private val size: (T) -> Int,
) {
    private val held = ArrayList<T>()

    /** How many arrays are waiting to be reused. */
    val kept: Int @Synchronized get() = held.size

    /** An array of exactly [n] elements: a kept one when there is one, else a new one. Contents are NOT cleared. */
    @Synchronized
    fun take(n: Int): T {
        val i = held.indexOfLast { size(it) == n }
        return if (i >= 0) held.removeAt(i) else create(n)
    }

    @Synchronized
    fun give(array: T) {
        if (size(array).toLong() * bytesPer > maxBytes) return
        if (held.any { it === array }) return
        held += array
        while (held.size > maxKept) held.removeAt(0)
    }

    @Synchronized
    fun clear() {
        held.clear()
    }
}

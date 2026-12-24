package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem

/** A photo with its perceptual hash and blur score (higher is sharper). */
data class SimilarCandidate(val item: MediaItem, val pHash: Long, val blur: Float)

/** A burst or near-identical frames, in capture order. [best] is the suggested keeper ("Best" pill). */
data class SimilarSet(val best: MediaItem, val items: List<MediaItem>) {
    val others: List<MediaItem> get() = items.filter { it.id != best.id }
    val reclaimBytes: Long get() = others.sumOf { it.sizeBytes }

    /** The set's lowest id: stable when frames join or leave the burst, so "Ignore this set" survives a rescan. */
    val key: String get() = "s:${items.minOf { it.id }}"
}

/**
 * Similar shots (5.35): photos whose pHash differs in at most [MAX_DISTANCE] bits and that were taken
 * within [WINDOW_MS] of each other. Chains count (A~B and B~C put A, B, C in one set), which is what
 * a long burst looks like. Sorting by time makes it O(n x photos per window), so 50,000 items take
 * milliseconds unless the whole library was shot in the same few seconds.
 *
 * Best shot: a favourite, then the sharpest, then the newest, then the highest id.
 * Nothing is pre-selected for Similar: it is riskier than exact duplicates.
 */
object Similar {
    const val MAX_DISTANCE = 6
    const val WINDOW_MS = 10_000L

    val bestOrder: Comparator<SimilarCandidate> =
        compareByDescending<SimilarCandidate> { it.item.favorite }
            .thenByDescending { it.blur }
            .thenByDescending { it.item.takenMs }
            .thenByDescending { it.item.id }

    fun cluster(
        candidates: List<SimilarCandidate>,
        maxDistance: Int = MAX_DISTANCE,
        windowMs: Long = WINDOW_MS,
    ): List<SimilarSet> {
        val c = candidates.filter { it.item.takenMs > 0 }.sortedWith(compareBy<SimilarCandidate> { it.item.takenMs }.thenBy { it.item.id })
        val parent = IntArray(c.size) { it }
        fun find(i: Int): Int {
            var r = i
            while (parent[r] != r) r = parent[r]
            var k = i
            while (parent[k] != r) {
                val next = parent[k]
                parent[k] = r
                k = next
            }
            return r
        }
        for (i in c.indices) {
            val t = c[i].item.takenMs
            var j = i + 1
            while (j < c.size && c[j].item.takenMs - t <= windowMs) {
                if (java.lang.Long.bitCount(c[i].pHash xor c[j].pHash) <= maxDistance) {
                    val a = find(i)
                    val b = find(j)
                    if (a != b) parent[maxOf(a, b)] = minOf(a, b)
                }
                j++
            }
        }
        return c.indices.groupBy(::find).values
            .filter { it.size > 1 }
            .map { idx ->
                val members = idx.map { c[it] }
                SimilarSet(best = members.sortedWith(bestOrder).first().item, items = members.map { it.item })
            }
            .sortedByDescending { it.items.first().takenMs }
    }
}

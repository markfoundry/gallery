package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem

/** One library item with its content hash ([sha256] null until hashed) and whether it carries GPS. */
data class DuplicateCandidate(val item: MediaItem, val sha256: String?, val hasLocation: Boolean = false)

/** Byte-identical copies. [keeper] is suggested to keep; [others] are pre-selected for Trash (5.35). */
data class DuplicateSet(val sha256: String, val keeper: MediaItem, val others: List<MediaItem>) {
    val items: List<MediaItem> get() = listOf(keeper) + others
    val reclaimBytes: Long get() = others.sumOf { it.sizeBytes }

    /** Stable while the content exists, so "Ignore this set" outlives a rescan. */
    val key: String get() = "d:$sha256"
}

/**
 * Exact duplicates: same size first (free, from MediaStore), then SHA-256 of the content for only those
 * items, so most of a library is never read.
 *
 * Which copy to keep (design 5.35: "highest resolution, then largest file, then oldest date, then a
 * Camera folder"), in order:
 * 1. the largest resolution (width x height);
 * 2. the largest file;
 * 3. the oldest added (the first copy the phone had); unknown dates count as newest;
 * 4. the one in the camera folder (DCIM/Camera);
 * 5. the one with a location, then the lowest id, so the choice is stable.
 * For byte-identical files 1, 2 and 5's location are always ties (same pixels, same bytes, same EXIF);
 * they matter if the comparator is ever reused for near-duplicates. So in practice the oldest copy is
 * kept, and Camera decides between copies added at the same second.
 */
object Duplicates {
    fun isCameraFolder(item: MediaItem): Boolean = item.relativePath.startsWith("DCIM/Camera", ignoreCase = true)

    val keeperOrder: Comparator<DuplicateCandidate> =
        compareByDescending<DuplicateCandidate> { it.item.width.toLong() * it.item.height }
            .thenByDescending { it.item.sizeBytes }
            .thenBy { if (it.item.addedSec > 0) it.item.addedSec else Long.MAX_VALUE }
            .thenByDescending { isCameraFolder(it.item) }
            .thenByDescending { it.hasLocation }
            .thenBy { it.item.id }

    /** Items that share their byte size with at least one other item: the only ones worth hashing. */
    fun sizeCollisions(items: List<MediaItem>): List<MediaItem> =
        items.filter { it.sizeBytes > 0 }.groupBy { it.sizeBytes }.values.filter { it.size > 1 }.flatten()

    /** Sets of identical content, the most space to win first. Candidates without a hash are ignored. */
    fun find(candidates: List<DuplicateCandidate>): List<DuplicateSet> =
        candidates.asSequence()
            .filter { it.sha256 != null && it.item.sizeBytes > 0 }
            .groupBy { it.item.sizeBytes to it.sha256!! }
            .values
            .filter { it.size > 1 }
            .map { group ->
                val sorted = group.sortedWith(keeperOrder)
                DuplicateSet(sorted.first().sha256!!, sorted.first().item, sorted.drop(1).map { it.item })
            }
            .sortedWith(compareByDescending<DuplicateSet> { it.reclaimBytes }.thenBy { it.keeper.id })
            .toList()

    /**
     * What may go to Trash from [set] given the user's [selected] ids. It is impossible to trash a whole
     * set in one go (5.35): if everything is selected, the keeper stays.
     */
    fun trashable(set: DuplicateSet, selected: Set<Long>): List<MediaItem> = trashable(set.items, set.keeper.id, selected, insisted = false)

    /**
     * The same rule for any set of [items] whose suggested keeper is [keeperId]: when every item is selected the
     * keeper stays, unless the user [insisted] (5.35: they chose the keeper again after the warning).
     */
    fun trashable(items: List<MediaItem>, keeperId: Long, selected: Set<Long>, insisted: Boolean): List<MediaItem> {
        val chosen = items.filter { it.id in selected }
        return if (chosen.size == items.size && !insisted) chosen.filter { it.id != keeperId } else chosen
    }
}

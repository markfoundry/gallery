package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem

/** One library item with its content hash ([sha256] null until hashed) and whether it carries GPS. */
data class DuplicateCandidate(val item: MediaItem, val sha256: String?, val hasLocation: Boolean = false)

/** Byte-identical copies. [keeper] is suggested to keep; [others] are pre-selected for Trash (5.35). */
data class DuplicateSet(val sha256: String, val keeper: MediaItem, val others: List<MediaItem>) {
    val items: List<MediaItem> get() = listOf(keeper) + others
    val reclaimBytes: Long get() = others.sumOf { it.sizeBytes }
}

/**
 * Exact duplicates: same size first (free, from MediaStore), then SHA-256 of the content for only those
 * items, so most of a library is never read.
 *
 * Which copy to keep, in order:
 * 1. the largest resolution (width x height);
 * 2. the one with a location;
 * 3. the one in the camera folder (DCIM/Camera), the most likely original;
 * 4. the oldest added (the first copy the phone had);
 * 5. the lowest id, so the choice is stable.
 * For byte-identical files 1 and 2 are always ties (same pixels, same EXIF); they matter if the
 * comparator is ever reused for near-duplicates. The design lists "largest file, oldest, then Camera";
 * file size is also a tie here, and Camera is ranked before age because a copy saved by a messaging
 * app is often added before the camera original reaches the library after a restore.
 */
object Duplicates {
    fun isCameraFolder(item: MediaItem): Boolean = item.relativePath.startsWith("DCIM/Camera", ignoreCase = true)

    val keeperOrder: Comparator<DuplicateCandidate> =
        compareByDescending<DuplicateCandidate> { it.item.width.toLong() * it.item.height }
            .thenByDescending { it.hasLocation }
            .thenByDescending { isCameraFolder(it.item) }
            .thenBy { if (it.item.addedSec > 0) it.item.addedSec else Long.MAX_VALUE }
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
    fun trashable(set: DuplicateSet, selected: Set<Long>): List<MediaItem> {
        val chosen = set.items.filter { it.id in selected }
        return if (chosen.size == set.items.size) chosen.filter { it.id != set.keeper.id } else chosen
    }
}

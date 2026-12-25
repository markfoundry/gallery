package com.markfoundry.gallery.convert

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.cameraDateMs

/** A JPG that passed the quick rules and the file check. [portrait]: a Samsung portrait (its blur data would go). */
class Candidate(val item: MediaItem, val portrait: Boolean)

/** The library's JPGs as the screen shows them before a run: what can be converted, and why the rest stays. */
data class Eligible(val items: List<MediaItem>, val bytes: Long, val skipped: Map<SkipReason, Int>)

/** Pure steps between the library list, the screen's options and a run (plan g, h). */
object ConvertPlan {
    /** At most this many JPGs per system Trash or Restore dialog. */
    const val DIALOG_CHUNK = 200

    /** Runs over this many photos default to "Only while charging". */
    const val CHARGING_DEFAULT_OVER = 200

    /** The photos a run is about: JPGs in the library (not videos, not files handed over by another app). */
    fun jpgs(items: List<MediaItem>): List<MediaItem> = items.filter { !it.isVideo && it.source == null && it.mime.equals("image/jpeg", ignoreCase = true) }

    /** The options applied to the file check's result: the week rule and "Include portraits" cost no file read. */
    fun eligible(candidates: List<Candidate>, skipped: Map<SkipReason, Int>, nowMs: Long, portraits: Boolean, olderThanWeek: Boolean): Eligible {
        val counts = HashMap(skipped)
        val items = ArrayList<MediaItem>(candidates.size)
        for (c in candidates) {
            val reason = when {
                olderThanWeek && c.item.takenMs > nowMs - SkipRules.WEEK_MS -> SkipReason.TOO_RECENT
                !portraits && c.portrait -> SkipReason.PORTRAIT
                else -> null
            }
            if (reason == null) items += c.item else counts[reason] = (counts[reason] ?: 0) + 1
        }
        return Eligible(items, items.sumOf { it.sizeBytes }, counts)
    }

    /** What the journal keeps of a JPG: the camera's date only (a date set in Photos moves with the remap instead). */
    fun planned(item: MediaItem): Planned = Planned(item.id, FileId(item.name, item.relativePath, item.sizeBytes), item.width, item.height, item.cameraDateMs, item.favorite)

    /** A JPG of the journal as the library item the system Trash and Restore dialogs take. */
    fun itemOf(p: Planned): MediaItem = MediaItem(
        id = p.sourceId, isVideo = false, mime = "image/jpeg", name = p.file.name, takenMs = 0,
        dateSource = DateSource.UNKNOWN, sizeBytes = p.file.size, width = p.width, height = p.height,
        durationMs = 0, bucket = "", relativePath = p.file.path, favorite = p.favorite,
    )

    /** The same library twice gives the same key (ids, sizes and modified times). */
    fun fingerprint(items: List<MediaItem>): Long =
        items.fold(-0x340d631b7bdddcdbL) { h, it -> ((h xor it.id) * 0x100000001b3L xor it.sizeBytes) * 0x100000001b3L xor it.modifiedSec }

    /**
     * Of the JPGs waiting for Trash, those whose HEIC is still in the library ([heicTrashed] false) and those that must
     * keep their JPG: the HEIC was trashed or deleted meanwhile (Cleanup's review pairs the two), so it is not a copy.
     */
    fun trashable(waiting: List<Entry>, heicTrashed: (Long) -> Boolean?): Pair<List<Entry>, List<Entry>> =
        waiting.partition { e -> e.newId?.let(heicTrashed) == false }
}

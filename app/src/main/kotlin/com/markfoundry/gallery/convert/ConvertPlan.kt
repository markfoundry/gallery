package com.markfoundry.gallery.convert

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.cameraDateMs

/**
 * A JPG that passed the quick rules and the file check, with what it needs a choice of the user's for ([Allow]):
 * [portrait] (its blur data would go), [ultraHdr] (its gain map would go), [extraImages] (its extra pictures would go),
 * [oddSize] (its last pixel row or column would go).
 */
class Candidate(
    val item: MediaItem,
    val portrait: Boolean,
    val ultraHdr: Boolean = false,
    val extraImages: Boolean = false,
    val oddSize: Boolean = false,
)

/**
 * The library's JPGs as the screen shows them before a run: what can be converted ([items]), and why the rest stays.
 * [skipped] counts the photos under each reason; the choices overlap (one photo can be Ultra HDR and odd-sized and
 * stay for both), so it can add up to more than [stay], the number of different photos that stay as JPG.
 * `items.size + stay` is the number of JPGs the check looked at.
 */
data class Eligible(
    val items: List<MediaItem>,
    val bytes: Long,
    val skipped: Map<SkipReason, Int>,
    val stay: Int,
    /** How many of the [items] each choice concerns (what the confirm dialog may say is lost). */
    val choices: ConvertPlan.ChoiceCounts = ConvertPlan.ChoiceCounts(0, 0, 0, 0),
) {
    /** Bytes of the [items] of at least [minBytes]: the photos that look like the sample photos (see [Decision.smallestSample]). */
    fun bytesAtLeast(minBytes: Long): Long = items.sumOf { if (it.sizeBytes >= minBytes) it.sizeBytes else 0L }

    /** How many of the [items] are at least [minBytes]. */
    fun countAtLeast(minBytes: Long): Int = items.count { it.sizeBytes >= minBytes }
}

/** Pure steps between the library list, the screen's options and a run (plan g, h). */
object ConvertPlan {
    /** At most this many JPGs per system Trash or Restore dialog. */
    const val DIALOG_CHUNK = 200

    /** Runs over this many photos default to "Only while charging". */
    const val CHARGING_DEFAULT_OVER = 200

    /** The photos a run is about: JPGs in the library (not videos, not files handed over by another app). */
    fun jpgs(items: List<MediaItem>): List<MediaItem> = items.filter { !it.isVideo && it.source == null && it.mime.equals("image/jpeg", ignoreCase = true) }

    /** The reasons [c] stays for under these options, in the order they are listed; empty when it is eligible. */
    fun blockedBy(c: Candidate, nowMs: Long, allow: Allow, olderThanWeek: Boolean): List<SkipReason> = buildList {
        if (olderThanWeek && c.item.takenMs > nowMs - SkipRules.WEEK_MS) add(SkipReason.TOO_RECENT)
        if (c.ultraHdr && !allow.ultraHdr) add(SkipReason.ULTRA_HDR)
        if (c.extraImages && !allow.extraImages) add(SkipReason.EXTRA_IMAGES)
        if (c.portrait && !allow.portraits) add(SkipReason.PORTRAIT)
        if (c.oddSize && !allow.trimOdd) add(SkipReason.ODD_SIZE)
    }

    /**
     * The options applied to the file check's result, which holds [skipped] (what no option changes, one reason per
     * photo). The choices and the week rule cost no file read, so the screen can flip them freely.
     */
    fun eligible(candidates: List<Candidate>, skipped: Map<SkipReason, Int>, nowMs: Long, allow: Allow, olderThanWeek: Boolean): Eligible {
        val counts = HashMap(skipped)
        val items = ArrayList<MediaItem>(candidates.size)
        val chosen = ArrayList<Candidate>(candidates.size)
        var stay = skipped.values.sum()
        for (c in candidates) {
            val reasons = blockedBy(c, nowMs, allow, olderThanWeek)
            if (reasons.isEmpty()) {
                items += c.item
                chosen += c
            } else {
                stay++
                for (r in reasons) counts[r] = (counts[r] ?: 0) + 1
            }
        }
        return Eligible(items, items.sumOf { it.sizeBytes }, counts, stay, choiceCounts(chosen))
    }

    /** How many of the checked photos each choice concerns, whether or not it is on (for the options' texts). */
    data class ChoiceCounts(val portraits: Int, val ultraHdr: Int, val extraImages: Int, val oddSizes: Int) {
        /** No photo needs any choice. */
        val none: Boolean get() = portraits == 0 && ultraHdr == 0 && extraImages == 0 && oddSizes == 0
    }

    fun choiceCounts(candidates: List<Candidate>) = ChoiceCounts(
        portraits = candidates.count { it.portrait },
        ultraHdr = candidates.count { it.ultraHdr },
        extraImages = candidates.count { it.extraImages },
        oddSizes = candidates.count { it.oddSize },
    )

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

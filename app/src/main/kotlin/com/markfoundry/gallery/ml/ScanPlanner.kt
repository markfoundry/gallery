package com.markfoundry.gallery.ml

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Albums

/** A photo to scan, with the version that decides whether a stored scan is still current. */
data class ScanItem(val photoId: Long, val version: Long)

/** What a scan pass has to do. [done] of [total] scannable photos are already current. */
data class ScanPlan(val toScan: List<ScanItem>, val toForget: Set<Long>, val total: Int) {
    val done: Int get() = total - toScan.size
}

object ScanRules {
    /**
     * Photos only; never the Trash, a hidden album, or anything in (or on its way into) the Vault.
     * Everything outside this set loses its faces at the next pass, so hiding an album or trashing a
     * photo removes it from People too.
     */
    fun isScannable(item: MediaItem, hiddenAlbums: Set<String>, vaultIds: Set<Long>): Boolean =
        !item.isVideo &&
            item.mime.startsWith("image/") &&
            item.expiresSec == 0L &&
            item.id !in vaultIds &&
            Albums.keyOf(item) !in hiddenAlbums

    /** Changes when the file is edited (modified time), so an edited photo is scanned again. */
    fun version(item: MediaItem): Long = if (item.modifiedSec > 0) item.modifiedSec else item.sizeBytes

    /** The scannable part of the library, in library order (newest first: recent people appear first). */
    fun eligible(library: List<MediaItem>, hiddenAlbums: Set<String>, vaultIds: Set<Long>): List<ScanItem> =
        library.filter { isScannable(it, hiddenAlbums, vaultIds) }.map { ScanItem(it.id, version(it)) }
}

object ScanPlanner {
    /** New and changed photos to scan (in [eligible] order), and stored photos that left the scannable set. */
    fun plan(eligible: List<ScanItem>, markers: Map<Long, PhotoMarker>): ScanPlan {
        val ids = HashSet<Long>(eligible.size * 2)
        val toScan = ArrayList<ScanItem>()
        for (item in eligible) {
            if (!ids.add(item.photoId)) continue
            val m = markers[item.photoId]
            if (m == null || m.version != item.version) toScan += item
        }
        val forget = markers.keys.filterTo(LinkedHashSet()) { it !in ids }
        return ScanPlan(toScan, forget, ids.size)
    }
}

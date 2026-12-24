package com.markfoundry.gallery.ml

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Albums

/** A photo to scan, with the version that decides whether a stored scan is still current. */
data class ScanItem(val photoId: Long, val version: Long)

/**
 * The library as People sees it now. [seen]: every id the app can see, scannable or not (hidden albums,
 * the Trash, videos, Vault imports). [full]: the app can see the whole library, so a stored photo missing
 * from [seen] was deleted. Under partial access a missing photo may just be unselected, and keeps its faces.
 */
data class LibraryView(val eligible: List<ScanItem>, val seen: Set<Long>, val full: Boolean)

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

    /** [library] and [trashed] as People sees them; see [LibraryView]. */
    fun view(library: List<MediaItem>, trashed: List<MediaItem>, hiddenAlbums: Set<String>, vaultIds: Set<Long>, full: Boolean): LibraryView {
        val seen = HashSet<Long>(library.size + trashed.size + vaultIds.size)
        library.forEach { seen += it.id }
        trashed.forEach { seen += it.id }
        seen += vaultIds
        return LibraryView(eligible(library, hiddenAlbums, vaultIds), seen, full)
    }

    /** The scannable part of the library, in library order (newest first: recent people appear first). */
    fun eligible(library: List<MediaItem>, hiddenAlbums: Set<String>, vaultIds: Set<Long>): List<ScanItem> =
        library.filter { isScannable(it, hiddenAlbums, vaultIds) }.map { ScanItem(it.id, version(it)) }
}

object ScanPlanner {
    /**
     * New and changed photos to scan (in library order), and stored photos to forget: any that left the
     * scannable set under full access; under partial access only those still seen but now excluded
     * (hidden, trashed, vaulted), never the unselected ones.
     */
    fun plan(view: LibraryView, markers: Map<Long, PhotoMarker>): ScanPlan {
        val eligible = view.eligible
        val ids = HashSet<Long>(eligible.size * 2)
        val toScan = ArrayList<ScanItem>()
        for (item in eligible) {
            if (!ids.add(item.photoId)) continue
            val m = markers[item.photoId]
            if (m == null || m.version != item.version) toScan += item
        }
        val forget = markers.keys.filterTo(LinkedHashSet()) { it !in ids && (view.full || it in view.seen) }
        return ScanPlan(toScan, forget, ids.size)
    }
}

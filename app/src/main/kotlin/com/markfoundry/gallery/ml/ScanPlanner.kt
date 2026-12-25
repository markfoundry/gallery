package com.markfoundry.gallery.ml

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Albums

/** A photo to scan, with the version that decides whether a stored scan is still current. */
data class ScanItem(val photoId: Long, val version: Long)

/** heicconv: photo [from] is now the file [to] (a converted copy), whose [ScanPlanner.version] is [toVersion]. */
data class PhotoMove(val from: Long, val to: Long, val toVersion: Long)

/**
 * The library as People sees it now. [seen]: every id the app can see, scannable or not (hidden albums,
 * the Trash, videos, Vault imports). [full]: the app can see the whole library. A stored photo missing from [seen]
 * was deleted, did not load, sits on storage that is not mounted, or (under partial access) is only unselected: it
 * keeps its faces for [ForgetGuard.PARTIAL_GRACE_MS] in every case (see [ForgetGuard]). [anyLive]: the library itself
 * (not the Trash or the Vault) had at least one item; a failed library read next to a good Trash read leaves it false.
 * [volumes]: the external volumes Android had mounted when the library was read (`MediaStore.getExternalVolumeNames`),
 * null when unknown.
 */
data class LibraryView(
    val eligible: List<ScanItem>,
    val seen: Set<Long>,
    val full: Boolean,
    val anyLive: Boolean = seen.isNotEmpty(),
    val volumes: Set<String>? = null,
)

/** Why a pass kept faces it would otherwise have forgotten (see [ForgetGuard]). */
enum class HoldReason {
    /** Nothing at all was seen: a failed read looks exactly like this. */
    EMPTY_LIBRARY,

    /** More photos vanished at once than a normal deletion explains. */
    TOO_MANY,

    /** Storage People saw before (a memory card, a USB drive) is not mounted now: the photos may only be on it. */
    VOLUME_MISSING,
}

/**
 * What a scan pass has to do. [done] of [total] scannable photos are already current. [held]: stored photos that
 * vanished but were kept, for [hold]; only the user's "Forget them" lets them go. [missingSince]: since when (epoch ms)
 * each stored photo has been out of sight. [volumes]: the volumes People has seen photos on, to keep for the next pass.
 */
data class ScanPlan(
    val toScan: List<ScanItem>,
    val toForget: Set<Long>,
    val total: Int,
    val held: Set<Long> = emptySet(),
    val hold: HoldReason? = null,
    val missingSince: Map<Long, Long> = emptyMap(),
    val volumes: Set<String> = emptySet(),
) {
    val done: Int get() = total - toScan.size
}

/**
 * How much a pass may forget (review 25 Dec, P0 3; review 1225b, P1 1). A stored photo that is still seen but excluded
 * (Trash, hidden album, Vault) is positive evidence and always goes. One that is in no list at all is deleted, did not
 * load (MediaProvider restarting), sits on a memory card that is out, or under partial access is only unselected. It is
 * never forgotten at once: it is due only after [PARTIAL_GRACE_MS] out of sight, whatever the access. What is due then
 * goes only in amounts a deletion explains:
 * - none at all while storage People saw photos on before is not mounted (whatever the count: the photos may only be
 *   on that card);
 * - none at all when the library itself read as empty, even if the Trash answered (whatever its size: a 3-photo
 *   library is safe too);
 * - with everything mounted, any number up to [FLOOR]; above it, at most [MAX_FRACTION] of the stored photos.
 * Anything else is held until the user confirms.
 */
object ForgetGuard {
    const val FLOOR = 100
    const val MAX_FRACTION = 0.5
    const val PARTIAL_GRACE_MS = 30L * 24 * 60 * 60 * 1000

    fun hold(due: Int, stored: Int, seenNothing: Boolean, volumeMissing: Boolean = false): HoldReason? = when {
        due == 0 -> null
        seenNothing -> HoldReason.EMPTY_LIBRARY
        volumeMissing -> HoldReason.VOLUME_MISSING
        due > FLOOR && due > stored * MAX_FRACTION -> HoldReason.TOO_MANY
        else -> null
    }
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

    /** [library] and [trashed] as People sees them, read while [volumes] were mounted; see [LibraryView]. */
    fun view(
        library: List<MediaItem>,
        trashed: List<MediaItem>,
        hiddenAlbums: Set<String>,
        vaultIds: Set<Long>,
        full: Boolean,
        volumes: Set<String>? = null,
    ): LibraryView {
        val seen = HashSet<Long>(library.size + trashed.size + vaultIds.size)
        library.forEach { seen += it.id }
        trashed.forEach { seen += it.id }
        seen += vaultIds
        return LibraryView(eligible(library, hiddenAlbums, vaultIds), seen, full, anyLive = library.isNotEmpty(), volumes = volumes)
    }

    /** The scannable part of the library, in library order (newest first: recent people appear first). */
    fun eligible(library: List<MediaItem>, hiddenAlbums: Set<String>, vaultIds: Set<Long>): List<ScanItem> =
        library.filter { isScannable(it, hiddenAlbums, vaultIds) }.map { ScanItem(it.id, version(it)) }
}

object ScanPlanner {
    /**
     * New and changed photos to scan (in library order), and stored photos to forget: those still seen but excluded
     * (hidden, trashed, vaulted) at once; those that vanished as [ForgetGuard] allows, only after the grace counted
     * from [missingSince] at [nowMs]. [knownVolumes]: the volumes earlier passes saw (one missing from [LibraryView.volumes]
     * holds whatever is due). [forgetHeld]: the user confirmed, nothing is held.
     */
    fun plan(
        view: LibraryView,
        markers: Map<Long, PhotoMarker>,
        missingSince: Map<Long, Long> = emptyMap(),
        nowMs: Long = 0,
        forgetHeld: Boolean = false,
        knownVolumes: Set<String> = emptySet(),
    ): ScanPlan {
        val eligible = view.eligible
        val ids = HashSet<Long>(eligible.size * 2)
        val toScan = ArrayList<ScanItem>()
        for (item in eligible) {
            if (!ids.add(item.photoId)) continue
            val m = markers[item.photoId]
            if (m == null || m.version != item.version) toScan += item
        }
        val excluded = LinkedHashSet<Long>()
        val vanished = ArrayList<Long>()
        for (id in markers.keys) {
            if (id in ids) continue
            if (id in view.seen) excluded += id else vanished += id
        }
        // An empty library is what a failed read looks like, even when the Trash (or Vault) list answered.
        val seenNothing = !view.anyLive
        val since: Map<Long, Long> = when {
            // A failed read starts no timer: only ones already running carry on.
            seenNothing -> vanished.mapNotNull { id -> missingSince[id]?.let { id to it } }.toMap()
            else -> vanished.associateWith { missingSince[it] ?: nowMs }
        }
        val due = vanished.filter { id -> since[id]?.let { nowMs - it >= ForgetGuard.PARTIAL_GRACE_MS } == true }
        val mounted = view.volumes
        val volumeMissing = mounted != null && knownVolumes.any { it !in mounted }
        val hold = if (forgetHeld) null else ForgetGuard.hold(due.size, markers.size, seenNothing, volumeMissing)
        val forget = if (hold == null) excluded + due else excluded
        val held = if (hold == null) emptySet() else due.toSet()
        val volumes = when {
            // Unknown, or a read that saw nothing: what was known stays known.
            mounted == null || seenNothing -> knownVolumes
            // The user let the missing photos go, or nothing stored is missing: a volume that is out holds nothing kept.
            forgetHeld || vanished.isEmpty() -> mounted
            else -> knownVolumes + mounted
        }
        return ScanPlan(toScan, forget, ids.size, held, hold, since.filterKeys { it !in forget }, volumes)
    }
}

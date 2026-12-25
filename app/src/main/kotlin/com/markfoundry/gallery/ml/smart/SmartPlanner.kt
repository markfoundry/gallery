package com.markfoundry.gallery.ml.smart

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.ml.ForgetGuard
import com.markfoundry.gallery.ml.HoldReason
import java.util.Locale

/**
 * The library as one Smart search pass sees it, read fresh from MediaStore by the worker (never the saved copy the
 * screens start with): [items] the live library, [trashed] the Trash, [hiddenAlbums] by album key, [vaultIds] the
 * photos in or on their way into the Vault. A photo in any of these lists is seen; one in none is missing.
 */
data class SmartLibrary(
    val items: List<MediaItem>,
    val trashed: List<MediaItem> = emptyList(),
    val hiddenAlbums: Set<String> = emptySet(),
    val vaultIds: Set<Long> = emptySet(),
)

/**
 * What a pass has to do. [toEmbed]: new, edited, renumbered-and-not-matched, or due-for-retry photos, newest first.
 * [rekey]: a stored vector whose file MediaStore renumbered (old id to the file's key now; same id when only the name or
 * folder changed). [forget]: vectors to drop now. [missing]: marks to set (first missed at) or clear (0).
 * [done] of [total] eligible photos already have a current vector (or a fresh "could not be read" mark).
 * [hold]: why vanished photos past their grace were kept anyway (a read that saw nothing, too many at once).
 */
data class SmartPlan(
    val toEmbed: List<MediaItem>,
    val rekey: List<Pair<Long, PhotoKey>>,
    val forget: Set<Long>,
    val missing: Map<Long, Long>,
    val total: Int,
    val hold: HoldReason? = null,
) {
    val done: Int get() = total - toEmbed.size
}

object SmartPlanner {
    /**
     * Photos and videos (a video by the frame its thumbnail shows); never the Trash, a hidden album or the Vault. Hidden
     * and Vault photos lose their vectors at the next pass, as they lose their faces in People.
     */
    fun eligible(item: MediaItem, hiddenAlbums: Set<String>, vaultIds: Set<Long>): Boolean =
        (item.isVideo || item.mime.startsWith("image/")) &&
            item.expiresSec == 0L &&
            item.id !in vaultIds &&
            Albums.keyOf(item) !in hiddenAlbums

    /** Changes when the file is edited (its modified time), so an edited photo gets a new vector. */
    fun version(item: MediaItem): Long = if (item.modifiedSec > 0) item.modifiedSec else item.sizeBytes

    /**
     * 64-bit FNV-1a of the file name and its lower-cased folder (`data/SameFile` compares folders without case and names
     * with it). Equal for the same name in the same folder; a collision between two different files is about 1 in 10^19.
     */
    fun print(name: String, relativePath: String): Long {
        var h = -0x340d631b7bdddcdbL // FNV offset basis 0xcbf29ce484222325
        val text = name + "\u0000" + relativePath.lowercase(Locale.ROOT)
        for (b in text.toByteArray(Charsets.UTF_8)) {
            h = h xor (b.toLong() and 0xFF)
            h *= 0x100000001b3L
        }
        return h
    }

    fun key(item: MediaItem): PhotoKey = PhotoKey(item.id, item.sizeBytes, version(item), print(item.name, item.relativePath))

    /** `SameFile.byId` on stored keys: same size (a move, a rename), or same name and folder (an edit in place). */
    fun sameById(stored: PhotoKey, now: PhotoKey): Boolean = stored.size == now.size || stored.print == now.print

    /** `SameFile.byPrint`: folder, name and size all match (MediaStore rebuilt, so the id changed). */
    fun sameByPrint(stored: PhotoKey, now: PhotoKey): Boolean = stored.size == now.size && stored.print == now.print

    fun plan(library: SmartLibrary, stored: Map<Long, StoredMeta>, nowMs: Long): SmartPlan {
        val eligible = library.items
            .filter { eligible(it, library.hiddenAlbums, library.vaultIds) }
            .distinctBy { it.id }
            .sortedWith(compareByDescending<MediaItem> { it.takenMs }.thenByDescending { it.id })
        val eligibleIds = eligible.mapTo(HashSet(eligible.size * 2)) { it.id }
        val seen = HashSet<Long>(library.items.size + library.trashed.size + library.vaultIds.size)
        library.items.forEach { seen += it.id }
        library.trashed.forEach { seen += it.id }
        seen += library.vaultIds

        // Stored photos no eligible photo has the id of: a renumbered file may be among them.
        val byPrint = HashMap<Pair<Long, Long>, Long>()
        for ((id, m) in stored) if (id !in eligibleIds) byPrint.putIfAbsent(m.key.size to m.key.print, id)
        val used = HashSet<Long>()

        val toEmbed = ArrayList<MediaItem>()
        val rekey = ArrayList<Pair<Long, PhotoKey>>()
        val missing = HashMap<Long, Long>()
        for (item in eligible) {
            val key = key(item)
            val rec = stored[item.id]?.takeIf { sameById(it.key, key) }
            if (rec != null) {
                used += item.id
                if (rec.missingSinceMs != 0L) missing[item.id] = 0L
                when {
                    rec.key.version != key.version -> toEmbed += item
                    !rec.hasVector && nowMs - rec.unreadableAtMs >= SmartTuning.RETRY_UNREADABLE_MS -> toEmbed += item
                    // Moved or renamed: the vector stays, the key follows the file.
                    rec.key != key -> rekey += item.id to key
                }
                continue
            }
            val old = byPrint[key.size to key.print]?.takeIf { it !in used }
            val moved = old?.let { stored[it] }
            if (old != null && moved != null && moved.key.version == key.version) {
                used += old
                byPrint.remove(key.size to key.print)
                rekey += old to key
                continue
            }
            toEmbed += item
        }

        // Stored photos no one claimed: excluded ones go now, vanished ones after their grace, as ForgetGuard allows.
        val excluded = HashSet<Long>()
        val vanished = ArrayList<Long>()
        for (id in stored.keys) {
            if (id in used || id in eligibleIds) continue
            if (id in seen) excluded += id else vanished += id
        }
        val seenNothing = library.items.isEmpty()
        val due = ArrayList<Long>()
        for (id in vanished) {
            val since = stored.getValue(id).missingSinceMs
            when {
                // A read that saw nothing starts no timer.
                since == 0L && seenNothing -> Unit
                since == 0L -> missing[id] = nowMs
                nowMs - since >= ForgetGuard.PARTIAL_GRACE_MS -> due += id
            }
        }
        val hold = ForgetGuard.hold(due.size, stored.size, seenNothing)
        val forget = if (hold == null) excluded + due else excluded
        for (id in forget) missing.remove(id)
        return SmartPlan(toEmbed, rekey, forget, missing, eligible.size, hold)
    }
}

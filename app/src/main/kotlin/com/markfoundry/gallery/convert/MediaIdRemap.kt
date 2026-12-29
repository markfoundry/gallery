package com.markfoundry.gallery.convert

import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.data.DateKey
import com.markfoundry.gallery.data.DateOverrides
import com.markfoundry.gallery.data.SameFile
import com.markfoundry.gallery.domain.AlbumMember
import com.markfoundry.gallery.domain.AlbumMerge
import com.markfoundry.gallery.domain.MemoryPrefs
import com.markfoundry.gallery.domain.VirtualAlbum
import com.markfoundry.gallery.domain.VirtualAlbums

/**
 * One photo that became another file: the JPG [oldId] is now the HEIC [newId]. Stores that check an entry against
 * the file it was made for ([SameFile]) need the new file's [new] name, folder and size too, or they would drop it.
 * [reversed] is what Undo all applies.
 */
data class IdChange(val oldId: Long, val newId: Long, val old: FileId, val new: FileId) {
    fun reversed(): IdChange = IdChange(newId, oldId, new, old)
}

/**
 * A store of the app's own that keys something by MediaStore id (plan g, MediaIdRemap). [remap] moves every entry of
 * `oldId` to `newId`; it must be idempotent (a restart may apply a change twice) and may be called with reversed
 * changes (Undo). It runs off the main thread, after the HEIC is published and checked and before the JPG goes to
 * Trash. It answers true when the data is on the new id and safe, false when it could not be moved or saved (the tags store
 * while it cannot read its file, or when its write failed). A false or a throw is logged and reported, and the converter then
 * keeps the JPG: it is not sent to Trash and the HEIC is taken back, so nothing keyed to the JPG is stranded. A store that only holds something it can rebuild (a
 * cache) must answer true: a false stops the photo.
 */
interface MediaIdStore {
    /** Unique; registering another store with the same name replaces it. */
    val name: String

    fun remap(changes: List<IdChange>): Boolean

    /**
     * False while the store already knows it would refuse ([remap] false) every photo, so the converter stops before it spends an
     * encode on one (the tags store while its file cannot be read, or something waits to be written). Cheap, called before each photo.
     */
    fun ready(): Boolean = true
}

/**
 * The hook every id-keyed store registers with. The converter's built-in stores (dates set in Photos, albums of the user's
 * own, memory covers, People, tags) are registered by [ConvertEngine] at start. Another area adds its
 * own with one line (docs/HEIC-CONVERT.md), for example the Smart search vector index:
 * `MediaIdRemap.register(SmartIndexRemap(context))`.
 */
object MediaIdRemap {
    private const val TAG = "MediaIdRemap"

    class Registry {
        private val stores = LinkedHashMap<String, MediaIdStore>()

        @Synchronized
        fun register(store: MediaIdStore) {
            stores[store.name] = store
        }

        @Synchronized
        fun names(): List<String> = stores.keys.toList()

        /** The names of stores that are not [MediaIdStore.ready] (one that throws counts as not ready: its answer is not known). */
        fun notReady(): List<String> = synchronized(this) { stores.values.toList() }.filter { s -> !runCatching { s.ready() }.getOrDefault(false) }.map { it.name }

        /** Runs every store; returns the names of those that threw or answered false. */
        fun apply(changes: List<IdChange>): List<String> {
            if (changes.isEmpty()) return emptyList()
            val all = synchronized(this) { stores.values.toList() }
            return all.mapNotNull { store ->
                val result = runCatching { store.remap(changes) }
                val ok = result.getOrNull() == true
                if (ok) {
                    null
                } else {
                    runCatching { Log.w(TAG, "apply: ${store.name} did not take ${changes.size} photos", result.exceptionOrNull()) }
                    store.name
                }
            }
        }
    }

    private val shared = Registry()

    fun register(store: MediaIdStore) = shared.register(store)

    fun names(): List<String> = shared.names()

    fun apply(changes: List<IdChange>): List<String> = shared.apply(changes)

    fun notReady(): List<String> = shared.notReady()
}

/** Dates set in Photos (`date_overrides.json`): the entry for the JPG becomes the HEIC's, with its name and size. */
object DateRemap {
    fun apply(d: DateOverrides, changes: List<IdChange>): DateOverrides {
        if (d.isEmpty || changes.isEmpty()) return d
        var changed = false
        val out = d.entries.map { e ->
            val c = changes.firstOrNull { c -> c.oldId == e.key.id && SameFile.byId(e.key.name, e.key.path, e.key.size, c.old.name, c.old.path, c.old.size) }
            if (c == null) {
                e
            } else {
                changed = true
                e.copy(key = DateKey(c.newId, c.new.path, c.new.name, c.new.size))
            }
        }
        // The HEIC already had its own date (applied twice): keep one entry per id.
        return if (changed) DateOverrides.of(out.distinctBy { it.key.id }) else d
    }
}

/** Albums of the user's own (`virtual_albums.json`): members and covers move to the HEIC, in place. */
object AlbumRemap {
    fun apply(a: VirtualAlbums, changes: List<IdChange>): VirtualAlbums {
        if (changes.isEmpty()) return a
        val byOld = changes.associateBy { it.oldId }
        var changed = false
        val albums = a.albums.map { album ->
            if (album.members.none { it.id in byOld }) return@map album
            val have = album.members.mapTo(HashSet()) { it.id }
            val members = album.members.mapNotNull { m ->
                val c = byOld[m.id] ?: return@mapNotNull m
                if (!SameFile.byId(m.name, m.path, m.size, c.old.name, c.old.path, c.old.size)) return@mapNotNull m
                changed = true
                // The album already holds the HEIC too: one member is enough.
                if (c.newId in have) null else AlbumMember(c.newId, m.addedMs, c.new.name, c.new.size, missingSinceMs = 0, path = c.new.path)
            }
            album.copy(members = members, coverId = album.coverId?.let { id -> byOld[id]?.newId ?: id })
        }
        return if (changed) VirtualAlbums(albums) else a
    }

    /**
     * One album an Undo holds (a deleted one), moved by each of [batches] in turn, as the store was
     * ([AlbumIdJournal.since]): a conversion and its roll-back leave it as it was.
     */
    fun apply(album: VirtualAlbum, batches: List<List<IdChange>>): VirtualAlbum =
        batches.fold(album) { a, batch -> apply(VirtualAlbums(listOf(a)), batch).albums.single() }

    /** What a merge's Undo holds, moved the same way, so it matches the albums as they are now ([VirtualAlbums.unmerge]). */
    fun apply(merge: AlbumMerge, batches: List<List<IdChange>>): AlbumMerge {
        if (batches.isEmpty()) return merge
        val before = apply(merge.before, batches)
        val after = apply(merge.after, batches)
        val had = before.members.mapTo(HashSet()) { it.id }
        return merge.copy(source = apply(merge.source, batches), before = before, after = after, added = after.members.map { it.id }.filterNot { it in had })
    }
}

/** Covers chosen for memories (`memories.json`). */
object MemoryCoverRemap {
    fun apply(p: MemoryPrefs, changes: List<IdChange>): MemoryPrefs {
        if (changes.isEmpty() || p.covers.isEmpty()) return p
        val byOld = changes.associate { it.oldId to it.newId }
        if (p.covers.values.none { it in byOld }) return p
        return p.copy(covers = p.covers.mapValuesTo(LinkedHashMap()) { (_, id) -> byOld[id] ?: id })
    }
}

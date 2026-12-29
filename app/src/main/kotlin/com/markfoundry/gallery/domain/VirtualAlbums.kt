package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.SameFile
import org.json.JSONArray
import org.json.JSONObject

/**
 * One photo in an album of the user's own: its library id, when it was added, and the name, size and folder ([path])
 * the file had when last seen. They guard against a library rebuilt with new ids (an id that now points at another
 * file is not shown) and let [VirtualAlbums.reconcile] find the photo again under its new id, by the rule the dates
 * set in Photos use too ([SameFile]). [missingSinceMs]: when a full read of the library first found it neither in the
 * library nor in Trash (0 = seen). A member saved before folders were recorded has a blank [path] until it is seen.
 */
data class AlbumMember(val id: Long, val addedMs: Long, val name: String, val size: Long, val missingSinceMs: Long = 0, val path: String = "") {
    /** [item] (with this member's id) is still this file: see [SameFile.byId]. */
    fun matches(item: MediaItem): Boolean = SameFile.byId(name, path, size, item.name, item.relativePath, item.sizeBytes)

    /** [item] (with another id) is this file again: see [SameFile.byPrint]. */
    internal fun sameAs(item: MediaItem): Boolean = SameFile.byPrint(name, path, size, item.name, item.relativePath, item.sizeBytes)

    internal fun seenAs(item: MediaItem): AlbumMember =
        if (item.name == name && item.sizeBytes == size && item.relativePath == path && missingSinceMs == 0L) {
            this
        } else {
            copy(name = item.name, size = item.sizeBytes, path = item.relativePath, missingSinceMs = 0)
        }

    companion object {
        fun of(item: MediaItem, nowMs: Long) = AlbumMember(item.id, nowMs, item.name, item.sizeBytes, path = item.relativePath)
    }
}

/**
 * An album the user made: photos from anywhere, nothing moved or copied (PLAN: "one photo, many albums"). [members]
 * are in the order they were added, each id once. [usedMs] is the last time photos were added (the picker lists the
 * most recently used first). [coverId] is the photo the user chose as cover; null means the newest photo.
 */
data class VirtualAlbum(
    val id: String,
    val name: String,
    val createdMs: Long,
    val usedMs: Long,
    val members: List<AlbumMember> = emptyList(),
    val coverId: Long? = null,
) {
    /** Its key among albums ([Album.key], `AlbumPrefs`): never a folder's key. */
    val key: String get() = VirtualAlbums.keyOf(id)

    fun holds(mediaId: Long): Boolean = members.any { it.id == mediaId }
}

/** What an "Add to album" did, so Undo takes back exactly that (and the album too when the add made it). */
data class AlbumAdd(val key: String, val added: List<Long>, val created: Boolean)

/**
 * What a merge did ([VirtualAlbums.merge]), so Undo puts both albums back: the [source] as it was and its place
 * ([index]), the target [before] the merge and as the merge left it ([after]), and the ids it [added] to the target.
 */
data class AlbumMerge(val source: VirtualAlbum, val index: Int, val before: VirtualAlbum, val after: VirtualAlbum, val added: List<Long>)

/** Whether an album already holds the photos being added (the picker's rows, design 5.6). */
enum class Holds { NONE, SOME, ALL }

/** One row of the "Add to album" picker: the album as shown (count and cover from the library) and what it holds. */
data class PickerRow(val key: String, val name: String, val count: Int, val cover: MediaItem?, val holds: Holds)

/**
 * Every album the user made, stored in one small JSON file of the app's own (see `OrganizeStores.virtualAlbums`).
 * Deleting an album, or taking a photo out of one, never touches a file. Pure: every change returns a new value.
 */
data class VirtualAlbums(val albums: List<VirtualAlbum> = emptyList()) {
    fun byKey(key: String): VirtualAlbum? = if (isKey(key)) albums.firstOrNull { it.key == key } else null

    /** A new album holding [items] (in that order), added and used at [nowMs]. */
    fun create(id: String, name: String, items: List<MediaItem>, nowMs: Long): Pair<VirtualAlbums, AlbumAdd> {
        val album = VirtualAlbum(id, cleanName(name).ifEmpty { DEFAULT_NAME }, nowMs, nowMs, items.distinctBy { it.id }.map { AlbumMember.of(it, nowMs) })
        return VirtualAlbums(albums + album) to AlbumAdd(album.key, album.members.map { it.id }, created = true)
    }

    /** Adds the [items] the album does not hold yet, after the others. Unknown [key]: nothing changes. */
    fun add(key: String, items: List<MediaItem>, nowMs: Long): Pair<VirtualAlbums, AlbumAdd> {
        val album = byKey(key) ?: return this to AlbumAdd(key, emptyList(), created = false)
        val have = album.members.mapTo(HashSet()) { it.id }
        val fresh = items.filter { have.add(it.id) }.map { AlbumMember.of(it, nowMs) }
        val next = album.copy(members = album.members + fresh, usedMs = nowMs)
        return replace(next) to AlbumAdd(key, fresh.map { it.id }, created = false)
    }

    /** Undo of [add] or [create]: takes out what it added (nothing else), and the album it made once that is empty. */
    fun undo(change: AlbumAdd): VirtualAlbums {
        val album = byKey(change.key) ?: return this
        val gone = change.added.toHashSet()
        val left = album.members.filterNot { it.id in gone }
        if (change.created && left.isEmpty()) return VirtualAlbums(albums - album)
        return replace(album.copy(members = left, coverId = album.coverId?.takeUnless { it in gone }))
    }

    /** Takes [ids] out of the album; returns the members taken (for [putBack]). The photos stay where they are. */
    fun remove(key: String, ids: Collection<Long>): Pair<VirtualAlbums, List<AlbumMember>> {
        val album = byKey(key) ?: return this to emptyList()
        val set = ids.toHashSet()
        val (taken, kept) = album.members.partition { it.id in set }
        if (taken.isEmpty()) return this to emptyList()
        return replace(album.copy(members = kept, coverId = album.coverId?.takeUnless { it in set })) to taken
    }

    /** Undo of [remove]: the members come back where they were (by the time they were first added). */
    fun putBack(key: String, members: List<AlbumMember>): VirtualAlbums {
        val album = byKey(key) ?: return this
        val have = album.members.mapTo(HashSet()) { it.id }
        val back = members.filter { have.add(it.id) }
        if (back.isEmpty()) return this
        return replace(album.copy(members = (album.members + back).sortedBy { it.addedMs }))
    }

    /**
     * Every album without the photos [ids] (moved to the Vault: they leave the user's albums), and a cover that was one
     * of them back to the newest photo. The same value when none of them is in an album.
     */
    fun without(ids: Set<Long>): VirtualAlbums {
        if (ids.isEmpty() || albums.none { a -> a.members.any { it.id in ids } }) return this
        return VirtualAlbums(
            albums.map { a ->
                if (a.members.none { it.id in ids }) a else a.copy(members = a.members.filterNot { it.id in ids }, coverId = a.coverId?.takeUnless { it in ids })
            },
        )
    }

    fun rename(key: String, name: String): VirtualAlbums {
        val album = byKey(key) ?: return this
        val clean = cleanName(name)
        return if (clean.isEmpty() || clean == album.name) this else replace(album.copy(name = clean))
    }

    /** Null [mediaId]: the newest photo again. A photo the album does not hold is ignored. */
    fun setCover(key: String, mediaId: Long?): VirtualAlbums {
        val album = byKey(key) ?: return this
        if (mediaId != null && !album.holds(mediaId)) return this
        return if (album.coverId == mediaId) this else replace(album.copy(coverId = mediaId))
    }

    /** Removes the album (never its photos); returns it for [restore]. */
    fun delete(key: String): Pair<VirtualAlbums, VirtualAlbum?> {
        val album = byKey(key) ?: return this to null
        return VirtualAlbums(albums - album) to album
    }

    /** Undo of [delete]: back at its old place, unless an album with its id exists again. */
    fun restore(album: VirtualAlbum, at: Int = albums.size): VirtualAlbums =
        if (albums.any { it.id == album.id }) this else VirtualAlbums(albums.toMutableList().apply { add(at.coerceIn(0, size), album) })

    /**
     * "Merge into another album" (b46): every member of [from] joins [into] once, in the order they were added, a photo
     * in both keeping the earlier time it was added; then [from] goes. Members in Trash or missing come along as they
     * are, so a photo restored later shows in [into]. [into] keeps its name, cover and creation time, and is used at
     * [nowMs] when photos joined. Photos never move. Refused (the same value, no change) when either album is missing
     * or both are the same.
     */
    fun merge(from: String, into: String, nowMs: Long): Pair<VirtualAlbums, AlbumMerge?> {
        val source = byKey(from)
        val target = byKey(into)
        if (source == null || target == null || source.id == target.id) return this to null
        val had = target.members.associateBy { it.id }
        val earlier = HashMap<Long, Long>()
        val fresh = ArrayList<AlbumMember>()
        for (m in source.members) {
            val there = had[m.id]
            if (there == null) fresh += m else if (m.addedMs < there.addedMs) earlier[m.id] = m.addedMs
        }
        val members = (target.members.map { m -> earlier[m.id]?.let { m.copy(addedMs = it) } ?: m } + fresh).sortedBy { it.addedMs }
        val after = target.copy(members = members, usedMs = if (fresh.isEmpty()) target.usedMs else maxOf(target.usedMs, nowMs))
        val next = VirtualAlbums(albums.mapNotNull { if (it.id == source.id) null else if (it.id == target.id) after else it })
        return next to AlbumMerge(source, albums.indexOf(source), target, after, fresh.map { it.id })
    }

    /**
     * Undo of [merge]: the source back at its place, and the target as it was. A target changed since keeps those
     * changes: only what the merge added goes and the times it moved earlier go back. A target deleted since stays deleted.
     */
    fun unmerge(change: AlbumMerge): VirtualAlbums {
        val now = albums.firstOrNull { it.id == change.before.id }
        val back = when (now) {
            null -> this
            change.after -> replace(change.before)
            else -> {
                val added = change.added.toHashSet()
                val was = change.before.members.withIndex().associate { (i, m) -> m.id to (i to m.addedMs) }
                // The target's own members in their old order, then any added since the merge in theirs.
                val members = now.members.filterNot { it.id in added }
                    .map { m -> was[m.id]?.let { m.copy(addedMs = it.second) } ?: m }
                    .sortedBy { was[it.id]?.first ?: Int.MAX_VALUE }
                val used = if (now.usedMs == change.after.usedMs) change.before.usedMs else now.usedMs
                replace(now.copy(members = members, coverId = now.coverId?.takeUnless { it in added }, usedMs = used))
            }
        }
        return back.restore(change.source, change.index)
    }

    /** Most recently used first, then by name: the "Add to album" picker (design 5.6). */
    fun recentFirst(): List<VirtualAlbum> =
        albums.sortedWith(compareByDescending<VirtualAlbum> { it.usedMs }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.id })

    /**
     * The picker's rows for adding [chosen]: every album, most recently used first, with its count and cover as
     * shown ([shown], from [resolve]) and whether it already holds some or all of [chosen].
     */
    fun pickerRows(shown: List<Album>, chosen: Collection<Long>): List<PickerRow> {
        val byKey = shown.associateBy { it.key }
        val want = chosen.toHashSet()
        return recentFirst().map { album ->
            val have = album.members.count { it.id in want }
            val holds = when {
                want.isEmpty() || have == 0 -> Holds.NONE
                have >= want.size -> Holds.ALL
                else -> Holds.SOME
            }
            val s = byKey[album.key]
            PickerRow(album.key, album.name, s?.count ?: 0, s?.cover, holds)
        }
    }

    /**
     * The albums as their screens show them: each one's members that are in [live] (newest first, as [live] is), so a
     * photo in Trash is simply absent and back once restored. A member whose id now names another file is left out.
     * One pass over [live] whatever the number of albums.
     */
    fun resolve(live: List<MediaItem>): List<Album> {
        if (albums.isEmpty()) return emptyList()
        val wanted = HashMap<Long, MutableList<Pair<Int, AlbumMember>>>()
        albums.forEachIndexed { a, album -> for (m in album.members) wanted.getOrPut(m.id) { ArrayList(1) } += a to m }
        val lists = List(albums.size) { ArrayList<MediaItem>() }
        if (wanted.isNotEmpty()) {
            for (item in live) {
                val refs = wanted[item.id] ?: continue
                for ((a, m) in refs) if (m.matches(item)) lists[a] += item
            }
        }
        return albums.mapIndexed { a, album ->
            val items = lists[a]
            Album(
                key = album.key,
                name = album.name,
                path = "",
                items = items,
                chosenCover = album.coverId?.let { c -> items.firstOrNull { it.id == c } },
            )
        }
    }

    /**
     * Brings the albums in line with one trustworthy read of the library: full access, both the library and Trash
     * read (the caller checks both). Null when nothing changes. Per member:
     * - in the library or in Trash: kept, its name and size refreshed, any missing mark cleared;
     * - in neither, but exactly one library item has its folder, name and size (the library was rebuilt with new ids):
     *   it takes that id;
     * - in neither: marked missing at [nowMs] the first time; dropped once it was missing for [PRUNE_GRACE_MS] (so a
     *   removed SD card, or the two queries of one read racing a restore, never drops anything), or at once when this
     *   app deleted it for good ([deleted]).
     *
     * An empty read never drops anything, and a pass that would drop more than [PRUNE_FLOOR] members and more than
     * half of all of them drops none (review P0 3: an absence is not proof).
     */
    fun reconcile(live: List<MediaItem>, trashed: List<MediaItem>, nowMs: Long, deleted: Set<Long> = emptySet()): VirtualAlbums? {
        val all = albums.sumOf { it.members.size }
        if (all == 0 || (live.isEmpty() && trashed.isEmpty())) return null
        val ids = HashSet<Long>(all * 2)
        albums.forEach { a -> a.members.forEach { ids += it.id } }
        val inLibrary = HashMap<Long, MediaItem>()
        val inTrash = HashMap<Long, MediaItem>()
        for (item in live) if (item.id in ids) inLibrary[item.id] = item
        for (item in trashed) if (item.id in ids) inTrash[item.id] = item

        fun seen(m: AlbumMember): MediaItem? = inLibrary[m.id]?.takeIf(m::matches) ?: inTrash[m.id]?.takeIf(m::matches)

        // Name and size of members seen nowhere: one more pass over the library only when there are such members,
        // looking at the name only for an item of a size one of them had.
        val prints = HashSet<Pair<String, Long>>()
        albums.forEach { a -> a.members.forEach { if (seen(it) == null) prints += it.name to it.size } }
        val byFingerprint = HashMap<Pair<String, Long>, MutableList<MediaItem>>()
        if (prints.isNotEmpty()) {
            val sizes = prints.map { it.second }.toLongArray().also { it.sort() }
            for (item in live) {
                if (sizes.binarySearch(item.sizeBytes) < 0) continue
                val p = item.name to item.sizeBytes
                if (p in prints) byFingerprint.getOrPut(p) { ArrayList(1) } += item
            }
        }

        var dropping = 0
        val planned = albums.map { album ->
            val taken = album.members.mapTo(HashSet()) { it.id }
            album.members.map { m ->
                val item = seen(m)
                // Taken by the one library item with its folder, name and size, when exactly one is free.
                val again = if (item == null) byFingerprint[m.name to m.size]?.singleOrNull { it.id !in taken && m.sameAs(it) } else null
                when {
                    item != null -> Plan(m, m.seenAs(item))
                    again != null -> {
                        taken += again.id
                        Plan(m, AlbumMember(again.id, m.addedMs, m.name, m.size, path = again.relativePath))
                    }
                    m.id in deleted -> Plan(m, null)
                    m.missingSinceMs == 0L -> Plan(m, m.copy(missingSinceMs = nowMs))
                    nowMs - m.missingSinceMs >= PRUNE_GRACE_MS -> Plan(m, null, graceDrop = true).also { dropping++ }
                    else -> Plan(m, m)
                }
            }
        }
        val hold = dropping > PRUNE_FLOOR && dropping > all * PRUNE_MAX_FRACTION
        val next = VirtualAlbums(
            albums.mapIndexed { a, album ->
                val members = planned[a].mapNotNull { p -> if (p.graceDrop && hold) p.before else p.after }
                val remapped = planned[a].firstOrNull { it.before.id == album.coverId && it.after != null }?.after?.id
                val cover = album.coverId?.let { c -> if (members.any { it.id == c }) c else remapped?.takeIf { r -> members.any { it.id == r } } }
                if (members == album.members && cover == album.coverId) album else album.copy(members = members, coverId = cover)
            },
        )
        return if (next == this) null else next
    }

    private class Plan(val before: AlbumMember, val after: AlbumMember?, val graceDrop: Boolean = false)

    private fun replace(album: VirtualAlbum): VirtualAlbums = VirtualAlbums(albums.map { if (it.id == album.id) album else it })

    fun toJson(): String = JSONObject()
        .put("version", VERSION)
        .put(
            "albums",
            JSONArray().apply {
                for (a in albums) {
                    put(
                        JSONObject()
                            .put("id", a.id)
                            .put("name", a.name)
                            .put("created", a.createdMs)
                            .put("used", a.usedMs)
                            .apply { a.coverId?.let { put("cover", it) } }
                            // Compact rows: [id, added, size, name, missingSince, folder].
                            .put("members", JSONArray().apply { for (m in a.members) put(JSONArray().put(m.id).put(m.addedMs).put(m.size).put(m.name).put(m.missingSinceMs).put(m.path)) }),
                    )
                }
            },
        )
        .toString()

    companion object {
        const val VERSION = 1
        const val PREFIX = "v:"
        const val DEFAULT_NAME = "Untitled album"
        const val MAX_NAME = 60

        /** A member missing from every read this long is dropped (30 days: Trash's own time, and a long SD-card trip). */
        const val PRUNE_GRACE_MS = 30L * 24 * 60 * 60 * 1000
        const val PRUNE_FLOOR = 50
        const val PRUNE_MAX_FRACTION = 0.5

        /** Folder keys are relative paths ("DCIM/Camera/") or bucket names; this prefix is neither. */
        fun keyOf(id: String): String = PREFIX + id

        fun isKey(key: String): Boolean = key.startsWith(PREFIX)

        /** Trimmed, inner runs of spaces made one, at most [MAX_NAME] characters. */
        fun cleanName(raw: String): String = raw.trim().replace(Regex("\\s+"), " ").take(MAX_NAME).trim()

        /** Why [raw] cannot name an album (another of the user's albums has it), or null when it can. */
        fun nameProblem(raw: String, albums: VirtualAlbums, exceptKey: String? = null): String? {
            val n = cleanName(raw)
            return when {
                n.isEmpty() -> "Give the album a name"
                albums.albums.any { it.key != exceptKey && it.name.equals(n, ignoreCase = true) } -> "You already have an album called “$n”"
                else -> null
            }
        }

        /** Never throws: unreadable albums and members are skipped, an unreadable file is no albums. */
        fun fromJson(text: String?): VirtualAlbums {
            val o = try {
                JSONObject(text ?: return VirtualAlbums())
            } catch (_: Exception) {
                return VirtualAlbums()
            }
            return fromJsonObject(o)
        }

        /** [fromJson] of an object already parsed (the store parses its file once). Never throws. */
        fun fromJsonObject(o: JSONObject?): VirtualAlbums {
            if (o == null) return VirtualAlbums()
            val list = o.optJSONArray("albums") ?: return VirtualAlbums()
            val seen = HashSet<String>()
            val out = ArrayList<VirtualAlbum>(list.length())
            for (i in 0 until list.length()) {
                val a = list.optJSONObject(i) ?: continue
                val id = (a.opt("id") as? String)?.takeIf { it.isNotBlank() && seen.add(it) } ?: continue
                val members = ArrayList<AlbumMember>()
                val have = HashSet<Long>()
                val rows = a.optJSONArray("members")
                if (rows != null) {
                    for (j in 0 until rows.length()) {
                        val r = rows.optJSONArray(j) ?: continue
                        val mediaId = r.optLong(0, -1)
                        if (mediaId < 0 || !have.add(mediaId)) continue
                        members += AlbumMember(mediaId, r.optLong(1, 0), r.optString(3, ""), r.optLong(2, -1), r.optLong(4, 0).coerceAtLeast(0), r.optString(5, ""))
                    }
                }
                val cover = if (a.has("cover")) a.optLong("cover", -1).takeIf { c -> c >= 0 && c in have } else null
                out += VirtualAlbum(
                    id = id,
                    name = cleanName(a.optString("name", "")).ifEmpty { DEFAULT_NAME },
                    createdMs = a.optLong("created", 0),
                    usedMs = a.optLong("used", 0),
                    members = members,
                    coverId = cover,
                )
            }
            return VirtualAlbums(out)
        }
    }
}

/**
 * Ids this app just deleted for good (the Trash's "Delete permanently"), so the next [VirtualAlbums.reconcile]
 * drops them from albums at once instead of after the grace. In memory only; an entry older than [MAX_AGE_MS] is
 * forgotten and the grace applies.
 */
class RecentlyDeleted(private val now: () -> Long) {
    private val at = HashMap<Long, Long>()

    @Synchronized
    fun add(ids: Collection<Long>) {
        val t = now()
        ids.forEach { at[it] = t }
    }

    @Synchronized
    fun ids(): Set<Long> {
        val t = now()
        at.values.removeAll { t - it > MAX_AGE_MS }
        return at.keys.toSet()
    }

    @Synchronized
    fun forget(ids: Collection<Long>) {
        ids.forEach { at.remove(it) }
    }

    companion object {
        const val MAX_AGE_MS = 10 * 60_000L
    }
}

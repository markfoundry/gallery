package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.SameFile
import java.util.Locale

/** One tag the user made. [colour] is 0 (none) or 1 to [ColourLabels.COUNT], the same six hues as the colour labels. */
data class Tag(val id: Long, val name: String, val colour: Int = 0)

/** A file as the library knows it: name, folder (RELATIVE_PATH) and size. The same triple [SameFile] compares. */
data class FilePrint(val name: String, val path: String, val size: Long)

/**
 * One photo that became another file (a converted copy): [oldId] is now [newId]. Same shape as the converter's own
 * change, so wiring it in is one line (docs/TAGS.md). [reversed] is what Undo applies.
 */
data class TagIdChange(val oldId: Long, val newId: Long, val old: FilePrint, val new: FilePrint) {
    fun reversed(): TagIdChange = TagIdChange(newId, oldId, new, old)
}

/** Which file tags and a rating belong to: its MediaStore id and, to find it again under a new id, name, folder and size. */
data class TagKey(val id: Long, val path: String, val name: String, val size: Long) {
    companion object {
        fun of(item: MediaItem) = TagKey(item.id, item.relativePath, item.name, item.sizeBytes)
    }
}

/**
 * What the app knows about one file: its [tagIds], its [stars] (0 for none, 1 to 5), its colour [label] (0 for none,
 * 1 to [ColourLabels.COUNT]) and, once the file has gone from the library, since when ([missingSinceMs], 0 while it is
 * there). A file with nothing left is not kept at all.
 */
data class TaggedFile(
    val key: TagKey,
    val tagIds: Set<Long> = emptySet(),
    val stars: Int = 0,
    val label: Int = 0,
    val missingSinceMs: Long = 0,
) {
    val isEmpty: Boolean get() = tagIds.isEmpty() && stars == 0 && label == 0
}

/** What a change asks the database to do, in order (data/TagStore.kt runs them in one transaction). */
sealed interface TagOp {
    /** Insert or update a tag by id. */
    data class PutTag(val tag: Tag) : TagOp

    /** Delete a tag; its links to photos go with it. */
    data class DeleteTag(val id: Long) : TagOp

    /** Replace everything stored for [file]'s id (and for [replacing], the id it had before, when it moved). */
    data class PutFile(val file: TaggedFile, val replacing: Long? = null) : TagOp

    /** Forget these photos (their tags, rating and label). */
    data class DeleteFiles(val ids: List<Long>) : TagOp
}

/** The new [library], what to write ([ops]) and, for create, rename, recolour and merge, the [tag] concerned. */
class TagChange(val library: TagLibrary, val ops: List<TagOp> = emptyList(), val tag: Tag? = null)

/** A tag with how many of the given photos have it and the first of them (the newest, in a newest-first list). */
data class TagSummary(val tag: Tag, val count: Int, val cover: MediaItem?)

/** The six colour labels (and tag colours); 0 is "none". Names are for TalkBack and menus. */
object ColourLabels {
    const val COUNT = 6
    val names = listOf("None", "Red", "Orange", "Yellow", "Green", "Blue", "Purple")

    fun name(label: Int): String = names[label.coerceIn(0, COUNT)]
}

object TagNames {
    const val MAX = 40
    private val spaces = Regex("""\s+""")

    /** Trimmed, runs of spaces made one, no control characters, no leading "#", at most [MAX] characters. */
    fun clean(raw: String): String =
        raw.replace(spaces, " ").filterNot { it.isISOControl() }.trim().trimStart('#').trim().take(MAX).trim()

    /** What two names are compared by: all of Unicode's case folding that [lowercase] knows, not only ASCII. */
    fun key(name: String): String = name.lowercase(Locale.ROOT)
}

/** The rules of the tag sheet (one photo or many), kept apart so they can be tested. */
object TagSheetLogic {
    fun holds(states: Map<Long, Holds>, tagId: Long): Holds = states[tagId] ?: Holds.NONE

    /** Tapping a tag row: a tag that some or no photos have goes on all of them; one that all have comes off all of them. */
    fun adds(holds: Holds): Boolean = holds != Holds.ALL
}

/**
 * Every tag, rating and colour label the user set, as one immutable value (the screens read it from a flow; a change
 * makes a new one). Photos are found by the rule everything else of the app's own uses ([SameFile]): by their
 * MediaStore id while the size is unchanged or the name and folder are, else by folder, name and size, so a rebuilt
 * MediaStore or a renumbered file keeps its tags. Deleting a tag never touches a photo. Lookups are two hash probes
 * per photo and nothing for an empty library, so a 50,000-item index is read without cost.
 */
class TagLibrary private constructor(val tags: List<Tag>, private val files: Map<Long, TaggedFile>) {
    private val byId: Map<Long, Tag> = tags.associateBy { it.id }
    private val byName: Map<String, Tag> = tags.associateBy { TagNames.key(it.name) }
    private val bySize: Map<Long, List<TaggedFile>> by lazy { files.values.groupBy { it.key.size } }

    val isEmpty: Boolean get() = tags.isEmpty() && files.isEmpty()

    /** Every photo with something set, for saving and for tests. */
    val entries: Collection<TaggedFile> get() = files.values

    fun tag(id: Long): Tag? = byId[id]

    fun named(name: String): Tag? = byName[TagNames.key(TagNames.clean(name))]

    /** Why [raw] cannot name a tag (another tag has it, or it is empty), or null. [exceptId]: the tag being renamed. */
    fun nameProblem(raw: String, exceptId: Long? = null): String? {
        val n = TagNames.clean(raw)
        return when {
            n.isEmpty() -> "Give the tag a name"
            byName[TagNames.key(n)]?.let { it.id != exceptId } == true -> "You already have a tag called “$n”"
            else -> null
        }
    }

    // --- Reading ---

    fun entryOf(item: MediaItem): TaggedFile? = find(item.id, item.relativePath, item.name, item.sizeBytes)

    private fun find(id: Long, path: String, name: String, size: Long): TaggedFile? {
        if (files.isEmpty()) return null
        files[id]?.takeIf { SameFile.byId(it.key.name, it.key.path, it.key.size, name, path, size) }?.let { return it }
        return bySize[size]?.firstOrNull { SameFile.byPrint(it.key.name, it.key.path, it.key.size, name, path, size) }
    }

    /** Each item's entry, or null; one pass. */
    fun entriesFor(items: List<MediaItem>): Array<TaggedFile?> = Array(items.size) { entryOf(items[it]) }

    /** The item's tags, by name. */
    fun tagsOf(item: MediaItem): List<Tag> {
        val e = entryOf(item) ?: return emptyList()
        return e.tagIds.mapNotNull { byId[it] }.sortedBy { TagNames.key(it.name) }
    }

    fun starsOf(item: MediaItem): Int = entryOf(item)?.stars ?: 0

    fun labelOf(item: MediaItem): Int = entryOf(item)?.label ?: 0

    /** The rating all of [items] share, or null when they differ (mixed). */
    fun commonStars(items: List<MediaItem>): Int? = common(items) { it.stars }

    fun commonLabel(items: List<MediaItem>): Int? = common(items) { it.label }

    private fun common(items: List<MediaItem>, value: (TaggedFile) -> Int): Int? {
        var seen: Int? = null
        for (item in items) {
            val v = entryOf(item)?.let(value) ?: 0
            if (seen == null) seen = v else if (seen != v) return null
        }
        return seen ?: 0
    }

    /** Per tag that at least one of [items] has: whether all or only some do. A tag none has is not in the map. */
    fun states(items: List<MediaItem>): Map<Long, Holds> {
        if (items.isEmpty() || files.isEmpty()) return emptyMap()
        val counts = HashMap<Long, Int>()
        for (item in items) entryOf(item)?.tagIds?.forEach { counts.merge(it, 1, Int::plus) }
        return counts.mapValues { (_, n) -> if (n >= items.size) Holds.ALL else Holds.SOME }
    }

    /** The photos of [items] that have the tag, in their order. */
    fun itemsWith(tagId: Long, items: List<MediaItem>): List<MediaItem> {
        if (files.isEmpty() || tagId !in byId) return emptyList()
        val out = ArrayList<MediaItem>()
        for (item in items) if (entryOf(item)?.tagIds?.contains(tagId) == true) out += item
        return out
    }

    /** How many of [items] have each tag (a tag none has is not in the map). */
    fun counts(items: List<MediaItem>): Map<Long, Int> {
        if (files.isEmpty()) return emptyMap()
        val counts = HashMap<Long, Int>()
        for (item in items) entryOf(item)?.tagIds?.forEach { counts.merge(it, 1, Int::plus) }
        return counts
    }

    /** Every tag by name with how many of [items] have it and the first of those (the newest when [items] is newest first). One pass. */
    fun summaries(items: List<MediaItem>): List<TagSummary> {
        val counts = HashMap<Long, Int>()
        val covers = HashMap<Long, MediaItem>()
        if (files.isNotEmpty()) {
            for (item in items) {
                val ids = entryOf(item)?.tagIds ?: continue
                for (id in ids) {
                    counts.merge(id, 1, Int::plus)
                    covers.putIfAbsent(id, item)
                }
            }
        }
        return tags.map { TagSummary(it, counts[it.id] ?: 0, covers[it.id]) }
    }

    // --- Tags ---

    /** A new tag, or the one that has this name already (nothing changes then). Null when [raw] cannot name a tag. */
    fun create(raw: String, colour: Int = 0): TagChange? {
        val n = TagNames.clean(raw)
        if (n.isEmpty()) return null
        byName[TagNames.key(n)]?.let { return TagChange(this, tag = it) }
        val tag = Tag((tags.maxOfOrNull { it.id } ?: 0L) + 1, n, colour.coerceIn(0, ColourLabels.COUNT))
        return TagChange(withTags(tags + tag), listOf(TagOp.PutTag(tag)), tag)
    }

    /** Null when [raw] is taken by another tag or empty. Changing only the case of the name is allowed. */
    fun rename(id: Long, raw: String): TagChange? {
        val old = byId[id] ?: return null
        if (nameProblem(raw, exceptId = id) != null) return null
        val tag = old.copy(name = TagNames.clean(raw))
        if (tag == old) return TagChange(this, tag = old)
        return TagChange(withTags(tags.map { if (it.id == id) tag else it }), listOf(TagOp.PutTag(tag)), tag)
    }

    fun recolour(id: Long, colour: Int): TagChange {
        val old = byId[id] ?: return TagChange(this)
        val tag = old.copy(colour = colour.coerceIn(0, ColourLabels.COUNT))
        if (tag == old) return TagChange(this, tag = old)
        return TagChange(withTags(tags.map { if (it.id == id) tag else it }), listOf(TagOp.PutTag(tag)), tag)
    }

    /** Deletes the tag and takes it off every photo. The photos themselves are not touched; one left with nothing is forgotten. */
    fun delete(id: Long): TagChange {
        if (id !in byId) return TagChange(this)
        val next = HashMap(files)
        val emptied = ArrayList<Long>()
        for ((fid, f) in files) {
            if (id !in f.tagIds) continue
            val nf = f.copy(tagIds = f.tagIds - id)
            if (nf.isEmpty) {
                next.remove(fid)
                emptied += fid
            } else {
                next[fid] = nf
            }
        }
        val ops = ArrayList<TagOp>()
        ops += TagOp.DeleteTag(id)
        if (emptied.isNotEmpty()) ops += TagOp.DeleteFiles(emptied)
        return TagChange(TagLibrary(tags.filter { it.id != id }, next), ops)
    }

    /** Every photo with [fromId] gets [intoId] instead (once, when it had both), then [fromId] goes. Null for unknown or equal tags. */
    fun merge(fromId: Long, intoId: Long): TagChange? {
        val into = byId[intoId] ?: return null
        if (fromId == intoId || fromId !in byId) return null
        val next = HashMap(files)
        val ops = ArrayList<TagOp>()
        for ((fid, f) in files) {
            if (fromId !in f.tagIds) continue
            val nf = f.copy(tagIds = f.tagIds - fromId + intoId)
            next[fid] = nf
            ops += TagOp.PutFile(nf)
        }
        ops += TagOp.DeleteTag(fromId)
        return TagChange(TagLibrary(tags.filter { it.id != fromId }, next), ops, into)
    }

    // --- Photos ---

    /** Puts every tag in [tagIds] (those that exist) on every photo of [items]. */
    fun addTags(items: List<MediaItem>, tagIds: Collection<Long>): TagChange {
        val ids = tagIds.filter { it in byId }.toSet()
        if (ids.isEmpty()) return TagChange(this)
        return edit(items) { it.copy(tagIds = it.tagIds + ids) }
    }

    fun removeTags(items: List<MediaItem>, tagIds: Collection<Long>): TagChange {
        val ids = tagIds.toSet()
        if (ids.isEmpty() || files.isEmpty()) return TagChange(this)
        return edit(items, onlyKnown = true) { it.copy(tagIds = it.tagIds - ids) }
    }

    /** 0 clears the rating. */
    fun setStars(items: List<MediaItem>, stars: Int): TagChange {
        val s = stars.coerceIn(0, MAX_STARS)
        return edit(items) { it.copy(stars = s) }
    }

    /** 0 clears the label. */
    fun setLabel(items: List<MediaItem>, label: Int): TagChange {
        val l = label.coerceIn(0, ColourLabels.COUNT)
        return edit(items) { it.copy(label = l) }
    }

    /**
     * Applies [change] to the entry of every item (a new one for a photo with none), keyed by the item as it is now
     * (so a photo found by its print takes its current id). Writes only what changed; a photo left with nothing is forgotten.
     */
    private inline fun edit(items: List<MediaItem>, onlyKnown: Boolean = false, change: (TaggedFile) -> TaggedFile): TagChange {
        val next = HashMap(files)
        val ops = ArrayList<TagOp>()
        val forgotten = ArrayList<Long>()
        for (item in items) {
            val old = entryOf(item)
            if (old == null && onlyKnown) continue
            val key = TagKey.of(item)
            val edited = change((old ?: TaggedFile(key)).copy(key = key, missingSinceMs = 0))
            if (edited == old) continue
            if (edited.isEmpty) {
                if (old != null) {
                    next.remove(old.key.id)
                    forgotten += old.key.id
                }
                continue
            }
            val replacing = old?.key?.id?.takeIf { it != item.id }
            if (replacing != null) next.remove(replacing)
            next[item.id] = edited
            ops += TagOp.PutFile(edited, replacing)
        }
        if (forgotten.isNotEmpty()) ops += TagOp.DeleteFiles(forgotten)
        return if (ops.isEmpty()) TagChange(this) else TagChange(TagLibrary(tags, next), ops)
    }

    // --- Staying in step ---

    /**
     * Moves what is kept for each [changes] old file to its new one (a JPG converted to HEIC, and Undo). Safe to apply
     * twice; only an entry that really is the old file (same rule as [SameFile]) moves. A new file that already has
     * tags of its own gets both sets; its own rating and label win over the old file's.
     */
    fun remap(changes: List<TagIdChange>): TagChange {
        if (files.isEmpty() || changes.isEmpty()) return TagChange(this)
        val next = HashMap(files)
        val ops = ArrayList<TagOp>()
        for (c in changes) {
            if (c.oldId == c.newId) continue
            val entry = next[c.oldId]?.takeIf { SameFile.byId(it.key.name, it.key.path, it.key.size, c.old.name, c.old.path, c.old.size) } ?: continue
            val there = next[c.newId]
            val moved = TaggedFile(
                key = TagKey(c.newId, c.new.path, c.new.name, c.new.size),
                tagIds = entry.tagIds + (there?.tagIds ?: emptySet()),
                stars = there?.stars?.takeIf { it > 0 } ?: entry.stars,
                label = there?.label?.takeIf { it > 0 } ?: entry.label,
            )
            next.remove(c.oldId)
            next[c.newId] = moved
            ops += TagOp.PutFile(moved, replacing = c.oldId)
        }
        return if (ops.isEmpty()) TagChange(this) else TagChange(TagLibrary(tags, next), ops)
    }

    /**
     * Brings the entries in line with one trustworthy read of the library (the caller checks full access and that both
     * the library and Trash were read). Null when nothing changes. Per photo:
     * - in the library: its folder, name, size and id are refreshed, any missing mark cleared;
     * - in Trash: kept as it is, mark cleared (the photo comes back with its tags when restored);
     * - in neither but exactly one library photo has its name, folder and size (new ids): it takes that id;
     * - in neither: marked missing at [nowMs]; dropped after [PRUNE_GRACE_MS] (a removed SD card must not cost the
     *   tags), or at once when this app deleted it for good ([deleted]).
     * An empty read never drops anything, and a pass that would drop more than [PRUNE_FLOOR] photos and more than half
     * of all drops none (an absence is not proof).
     */
    fun reconcile(live: List<MediaItem>, trashed: List<MediaItem>, nowMs: Long, deleted: Set<Long> = emptySet()): TagChange? {
        if (files.isEmpty() || (live.isEmpty() && trashed.isEmpty())) return null
        val inLibrary = HashMap<Long, MediaItem>()
        val inTrash = HashMap<Long, MediaItem>()
        for (item in live) if (item.id in files) inLibrary[item.id] = item
        for (item in trashed) if (item.id in files) inTrash[item.id] = item

        fun seenLive(f: TaggedFile) = inLibrary[f.key.id]?.takeIf { SameFile.byId(f.key.name, f.key.path, f.key.size, it.name, it.relativePath, it.sizeBytes) }
        fun seenTrash(f: TaggedFile) = inTrash[f.key.id]?.takeIf { SameFile.byId(f.key.name, f.key.path, f.key.size, it.name, it.relativePath, it.sizeBytes) }

        val unseen = files.values.filter { seenLive(it) == null && seenTrash(it) == null }
        val sizes = unseen.mapTo(HashSet()) { it.key.size }
        val bySize = HashMap<Long, MutableList<MediaItem>>()
        if (sizes.isNotEmpty()) for (item in live) if (item.sizeBytes in sizes) bySize.getOrPut(item.sizeBytes) { ArrayList(1) } += item
        val taken = HashSet<Long>()

        class Plan(val before: TaggedFile, val after: TaggedFile?, val replacing: Long? = null, val graceDrop: Boolean = false)

        var dropping = 0
        val plans = files.values.map { f ->
            val item = seenLive(f)
            if (item != null) return@map Plan(f, f.copy(key = TagKey.of(item), missingSinceMs = 0))
            if (seenTrash(f) != null) return@map Plan(f, f.copy(missingSinceMs = 0))
            val again = bySize[f.key.size]?.singleOrNull { it.id !in files && it.id !in taken && SameFile.byPrint(f.key.name, f.key.path, f.key.size, it.name, it.relativePath, it.sizeBytes) }
            when {
                again != null -> {
                    taken += again.id
                    Plan(f, f.copy(key = TagKey.of(again), missingSinceMs = 0), replacing = f.key.id)
                }
                f.key.id in deleted -> Plan(f, null)
                f.missingSinceMs == 0L -> Plan(f, f.copy(missingSinceMs = nowMs))
                nowMs - f.missingSinceMs >= PRUNE_GRACE_MS -> Plan(f, null, graceDrop = true).also { dropping++ }
                else -> Plan(f, f)
            }
        }
        val hold = dropping > PRUNE_FLOOR && dropping > files.size * PRUNE_MAX_FRACTION
        val next = HashMap<Long, TaggedFile>()
        val ops = ArrayList<TagOp>()
        val dropped = ArrayList<Long>()
        for (p in plans) {
            val after = if (p.graceDrop && hold) p.before else p.after
            if (after == null) {
                dropped += p.before.key.id
                continue
            }
            next[after.key.id] = after
            if (after != p.before) ops += TagOp.PutFile(after, p.replacing)
        }
        if (dropped.isNotEmpty()) ops += TagOp.DeleteFiles(dropped)
        return if (ops.isEmpty()) null else TagChange(TagLibrary(tags, next), ops)
    }

    private fun withTags(list: List<Tag>) = TagLibrary(list.sortedBy { TagNames.key(it.name) }, files)

    companion object {
        const val MAX_STARS = 5

        /** A photo missing from every read this long is forgotten (30 days: Trash's own time, and a long SD-card trip). */
        const val PRUNE_GRACE_MS = 30L * 24 * 60 * 60 * 1000
        const val PRUNE_FLOOR = 50
        const val PRUNE_MAX_FRACTION = 0.5

        val EMPTY = TagLibrary(emptyList(), emptyMap())

        /** From what was saved: tags by name, files by id (the last of two with one id wins). */
        fun of(tags: Collection<Tag>, files: Collection<TaggedFile>): TagLibrary {
            val sorted = tags.distinctBy { it.id }.sortedBy { TagNames.key(it.name) }
            val ids = sorted.mapTo(HashSet()) { it.id }
            val kept = HashMap<Long, TaggedFile>()
            for (f in files) {
                val clean = f.copy(tagIds = f.tagIds.filterTo(HashSet()) { it in ids }, stars = f.stars.coerceIn(0, MAX_STARS), label = f.label.coerceIn(0, ColourLabels.COUNT))
                if (!clean.isEmpty) kept[f.key.id] = clean
            }
            return if (sorted.isEmpty() && kept.isEmpty()) EMPTY else TagLibrary(sorted, kept)
        }
    }
}

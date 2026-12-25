package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.SameFile
import java.text.Normalizer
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

/**
 * Where the app last saw a file: the MediaStore [id] (a hint, it changes when MediaStore is rebuilt) and the folder, name
 * and size by which the file is found again. The id does NOT identify the entry: [TaggedFile.fileId] does.
 */
data class TagKey(val id: Long, val path: String, val name: String, val size: Long) {
    companion object {
        fun of(item: MediaItem) = TagKey(item.id, item.relativePath, item.name, item.sizeBytes)
    }
}

/**
 * What the app knows about one file: its [tagIds], its [stars] (0 for none, 1 to 5), its colour [label] (0 for none,
 * 1 to [ColourLabels.COUNT]) and, once the file has gone from the library, since when ([missingSinceMs], 0 while it is
 * there). A file with nothing left is not kept at all.
 *
 * [fileId] is the entry's own number, never reused and never the MediaStore id: two photos that swap MediaStore ids (a
 * rebuild) are two entries that each update their [key], and an edit can never land on another photo's entry.
 */
data class TaggedFile(
    val fileId: Long,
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

    /** Insert or update the entry [file] by its fileId: its print, its tag links and its rating. Nothing else is touched. */
    data class PutFile(val file: TaggedFile) : TagOp

    /** Forget these entries (their tags, rating and label), by fileId. */
    data class DeleteFiles(val fileIds: List<Long>) : TagOp

    /** The next tag id and file id to hand out; the database only ever raises them, so an id is never used twice. */
    data class SetCounters(val nextTagId: Long, val nextFileId: Long) : TagOp

    /** The external volumes that held tagged photos when last looked at (what clean-up checks before it forgets anything). */
    data class SetVolumes(val names: Set<String>) : TagOp

    /** Whether the notice "the saved tags were unreadable and a copy was kept" is still to be shown (kept until it is dismissed). */
    data class SetKeptCopy(val on: Boolean) : TagOp
}

/** One entry before and after a change ([before] null: it was made by the change, [after] null: the change forgot it). */
class FileDelta(val before: TaggedFile?, val after: TaggedFile?)

/**
 * What undoes a delete, a merge or a bulk edit, as reverse operations that are applied to whatever the library is NOW
 * ([TagLibrary.undo]): the [tags] to bring back and, per entry, what the change did to it. Anything that happened since
 * (a rename, a recolour, a photo that moved to another id) stays.
 */
class TagUndo(val tags: List<Tag>, val deltas: List<FileDelta>)

/** The new [library], what to write ([ops]) and, for create, rename, recolour and merge, the [tag] concerned; [undo] says how to take the change back. */
class TagChange(val library: TagLibrary, val ops: List<TagOp> = emptyList(), val tag: Tag? = null, val undo: TagUndo? = null)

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

    /**
     * Unicode NFC (so "é" typed as one letter or as e and an accent is one name), runs of spaces made one, no control
     * characters, no leading "#", trimmed, at most [MAX] characters.
     */
    fun clean(raw: String): String =
        Normalizer.normalize(raw, Normalizer.Form.NFC).replace(spaces, " ").filterNot { it.isISOControl() }.trim().trimStart('#').trim().take(MAX).trim()

    /** What two names are compared by: NFC, then all of Unicode's case folding that [lowercase] knows, not only ASCII. */
    fun key(name: String): String = Normalizer.normalize(name, Normalizer.Form.NFC).lowercase(Locale.ROOT)
}

/** The rules of the tag sheet (one photo or many), kept apart so they can be tested. */
object TagSheetLogic {
    fun holds(states: Map<Long, Holds>, tagId: Long): Holds = states[tagId] ?: Holds.NONE

    /** Tapping a tag row: a tag that some or no photos have goes on all of them; one that all have comes off all of them. */
    fun adds(holds: Holds): Boolean = holds != Holds.ALL
}

/** A file's name and size: the part of its print that is looked up by hash (the folder is compared after). */
private data class NameSize(val name: String, val size: Long)

/**
 * Every tag, rating and colour label the user set, as one immutable value (the screens read it from a flow; a change
 * makes a new one). A photo is found by its folder, name and size first and by its MediaStore id second (the rule the rest
 * of the app uses, [SameFile]), so a rebuilt MediaStore or a renumbered file keeps its tags, and two photos that swap ids
 * each keep their own. Deleting a tag never touches a photo. Lookups are hash probes into two indexes built once per
 * library ([warm] builds them, off the main thread), nothing for an empty library.
 */
class TagLibrary private constructor(
    val tags: List<Tag>,
    private val files: Map<Long, TaggedFile>,
    /** The next tag id: only ever raised, so the id of a deleted tag is never given to another tag. */
    val nextTagId: Long,
    val nextFileId: Long,
    /** The external volumes known to hold tagged photos (see [reconcile]). */
    val volumes: Set<String>,
    /** The saved tags were damaged and a copy of that file was kept; the screens say so once, until the user dismisses it. */
    val keptCopy: Boolean = false,
) {
    private val byId: Map<Long, Tag> = tags.associateBy { it.id }
    private val byName: Map<String, Tag> = tags.associateBy { TagNames.key(it.name) }

    private class Index(val byNameSize: Map<NameSize, List<TaggedFile>>, val byMedia: Map<Long, List<TaggedFile>>)

    private val index: Index by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val ns = HashMap<NameSize, MutableList<TaggedFile>>(files.size * 2)
        val media = HashMap<Long, MutableList<TaggedFile>>(files.size * 2)
        for (f in files.values) {
            ns.getOrPut(NameSize(f.key.name, f.key.size)) { ArrayList(1) } += f
            media.getOrPut(f.key.id) { ArrayList(1) } += f
        }
        Index(ns, media)
    }

    /** Builds the lookup indexes now (the store calls this off the main thread, so no screen pays for them). */
    fun warm(): TagLibrary = also { if (files.isNotEmpty()) index }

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

    /**
     * The entry for the file with this id and print: first the entry whose folder, name and size are the file's (the one that
     * also has its id when several do), then the entry that was last seen under this id and is still that file by the id rule.
     */
    private fun find(id: Long, path: String, name: String, size: Long): TaggedFile? =
        byPrint(id, path, name, size, exactId = false, skip = null) ?: byIdRule(id, path, name, size, skip = null)

    /** The entry with this folder, name and size, not one of [skip]; with [exactId] only one that also has this id. */
    private fun byPrint(id: Long, path: String, name: String, size: Long, exactId: Boolean, skip: Set<Long>?): TaggedFile? {
        if (files.isEmpty()) return null
        var first: TaggedFile? = null
        index.byNameSize[NameSize(name, size)]?.let { same ->
            for (f in same) {
                if ((skip != null && f.fileId in skip) || !SameFile.byPrint(f.key.name, f.key.path, f.key.size, name, path, size)) continue
                if (f.key.id == id) return f
                if (!exactId && first == null) first = f
            }
        }
        return first
    }

    /** The entry last seen under this id that is still that file by [SameFile.byId], not one of [skip]. */
    private fun byIdRule(id: Long, path: String, name: String, size: Long, skip: Set<Long>?): TaggedFile? {
        if (files.isEmpty()) return null
        return index.byMedia[id]?.firstOrNull { (skip == null || it.fileId !in skip) && SameFile.byId(it.key.name, it.key.path, it.key.size, name, path, size) }
    }

    /**
     * The entries of [items] for an edit, each entry for at most one of them: every photo's own entry (print and id) first, then
     * entries that only match by print, then by the id rule. A photo that only matches an entry already taken by another gets
     * none (the edit makes it a new one), so one bulk edit can never write two photos into one entry.
     */
    private fun resolveForEdit(items: List<MediaItem>): Array<TaggedFile?> {
        val found = arrayOfNulls<TaggedFile>(items.size)
        if (files.isEmpty()) return found
        val claimed = HashSet<Long>()
        for (pass in 0..2) {
            for (i in items.indices) {
                if (found[i] != null) continue
                val item = items[i]
                val e = when (pass) {
                    0 -> byPrint(item.id, item.relativePath, item.name, item.sizeBytes, exactId = true, skip = claimed)
                    1 -> byPrint(item.id, item.relativePath, item.name, item.sizeBytes, exactId = false, skip = claimed)
                    else -> byIdRule(item.id, item.relativePath, item.name, item.sizeBytes, skip = claimed)
                } ?: continue
                found[i] = e
                claimed += e.fileId
            }
        }
        return found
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

    /** Shows or dismisses the notice that a damaged tags file was set aside; null when it already is as asked. */
    fun setKeptCopy(on: Boolean): TagChange? =
        if (on == keptCopy) null else TagChange(derive(keptCopy = on), listOf(TagOp.SetKeptCopy(on)))

    /** A new tag, or the one that has this name already (nothing changes then). Null when [raw] cannot name a tag. */
    fun create(raw: String, colour: Int = 0): TagChange? {
        val n = TagNames.clean(raw)
        if (n.isEmpty()) return null
        byName[TagNames.key(n)]?.let { return TagChange(this, tag = it) }
        val tag = Tag(nextTagId, n, colour.coerceIn(0, ColourLabels.COUNT))
        val next = derive(tags = tags + tag, nextTagId = nextTagId + 1)
        return TagChange(next, listOf(TagOp.PutTag(tag), TagOp.SetCounters(next.nextTagId, next.nextFileId)), tag)
    }

    /** Null when [raw] is taken by another tag or empty. Changing only the case of the name is allowed. */
    fun rename(id: Long, raw: String): TagChange? {
        val old = byId[id] ?: return null
        if (nameProblem(raw, exceptId = id) != null) return null
        val tag = old.copy(name = TagNames.clean(raw))
        if (tag == old) return TagChange(this, tag = old)
        return TagChange(derive(tags = tags.map { if (it.id == id) tag else it }), listOf(TagOp.PutTag(tag)), tag)
    }

    fun recolour(id: Long, colour: Int): TagChange {
        val old = byId[id] ?: return TagChange(this)
        val tag = old.copy(colour = colour.coerceIn(0, ColourLabels.COUNT))
        if (tag == old) return TagChange(this, tag = old)
        return TagChange(derive(tags = tags.map { if (it.id == id) tag else it }), listOf(TagOp.PutTag(tag)), tag)
    }

    /**
     * Deletes the tag and takes it off every photo. The photos themselves are not touched; one left with nothing is
     * forgotten. The change's [TagChange.undo] brings the tag back with the photos that had it.
     */
    fun delete(id: Long): TagChange {
        val tag = byId[id] ?: return TagChange(this)
        val next = HashMap(files)
        val emptied = ArrayList<Long>()
        val deltas = ArrayList<FileDelta>()
        for (f in files.values) {
            if (id !in f.tagIds) continue
            val nf = f.copy(tagIds = f.tagIds - id)
            if (nf.isEmpty) {
                next.remove(f.fileId)
                emptied += f.fileId
                deltas += FileDelta(f, null)
            } else {
                next[f.fileId] = nf
                deltas += FileDelta(f, nf)
            }
        }
        val ops = ArrayList<TagOp>()
        ops += TagOp.DeleteTag(id)
        if (emptied.isNotEmpty()) ops += TagOp.DeleteFiles(emptied)
        return TagChange(derive(tags = tags.filter { it.id != id }, files = next), ops, undo = TagUndo(listOf(tag), deltas))
    }

    /**
     * Every photo with [fromId] gets [intoId] instead (once, when it had both), then [fromId] goes. Null for unknown or equal
     * tags. The change's [TagChange.undo] gives [fromId] back to exactly the photos that had it, and takes [intoId] off the
     * ones that only got it from the merge.
     */
    fun merge(fromId: Long, intoId: Long): TagChange? {
        val from = byId[fromId] ?: return null
        val into = byId[intoId] ?: return null
        if (fromId == intoId) return null
        val next = HashMap(files)
        val ops = ArrayList<TagOp>()
        val deltas = ArrayList<FileDelta>()
        for (f in files.values) {
            if (fromId !in f.tagIds) continue
            val nf = f.copy(tagIds = f.tagIds - fromId + intoId)
            next[f.fileId] = nf
            ops += TagOp.PutFile(nf)
            deltas += FileDelta(f, nf)
        }
        ops += TagOp.DeleteTag(fromId)
        return TagChange(derive(tags = tags.filter { it.id != fromId }, files = next), ops, into, TagUndo(listOf(from), deltas))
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
     * Applies [change] to the entry of every item (a new one, with a new fileId, for a photo with none). The entry is
     * found by [find] and always written under ITS OWN fileId: no other photo's entry can be overwritten, whatever
     * MediaStore ids the photos have. The entry's key is refreshed to the item as it is now. Writes only what changed; a photo
     * left with nothing is forgotten. The result carries the undo of the whole edit.
     */
    private inline fun edit(items: List<MediaItem>, onlyKnown: Boolean = false, change: (TaggedFile) -> TaggedFile): TagChange {
        val next = HashMap(files)
        val ops = ArrayList<TagOp>()
        val forgotten = ArrayList<Long>()
        val deltas = ArrayList<FileDelta>()
        var nextFile = nextFileId
        val distinct = items.distinctBy { it.id }
        val resolved = resolveForEdit(distinct)
        for ((i, item) in distinct.withIndex()) {
            val old = resolved[i]
            if (old == null && onlyKnown) continue
            val key = TagKey.of(item)
            val edited = change((old ?: TaggedFile(nextFile, key)).copy(key = key, missingSinceMs = 0))
            if (old != null && edited.tagIds == old.tagIds && edited.stars == old.stars && edited.label == old.label) continue
            if (edited.isEmpty) {
                if (old != null) {
                    next.remove(old.fileId)
                    forgotten += old.fileId
                    deltas += FileDelta(old, null)
                }
                continue
            }
            if (old == null) nextFile++
            next[edited.fileId] = edited
            ops += TagOp.PutFile(edited)
            deltas += FileDelta(old, edited)
        }
        if (forgotten.isNotEmpty()) ops += TagOp.DeleteFiles(forgotten)
        if (ops.isEmpty()) return TagChange(this)
        if (nextFile != nextFileId) ops += TagOp.SetCounters(nextTagId, nextFile)
        return TagChange(derive(files = next, nextFileId = nextFile), ops, undo = TagUndo(emptyList(), deltas))
    }

    // --- Taking a change back ---

    /**
     * The reverse of an earlier change ([u], from [TagChange.undo]), applied to the library as it is now. Tags that were
     * deleted or merged away come back with their own ids (a tag with the same name made since takes their place). Per
     * entry, only what the change did is undone: the tags it added come off, the tags it removed go back on, and a rating
     * or label goes back only if it still is what the change set. An entry the change made, and nothing else holds,
     * is forgotten again; one it forgot is made again from what it was.
     */
    fun undo(u: TagUndo): TagChange? {
        var tagList = tags
        var nextTag = nextTagId
        val idFor = HashMap<Long, Long>()
        val ops = ArrayList<TagOp>()
        for (t in u.tags) {
            val existing = byId[t.id] ?: byName[TagNames.key(t.name)]
            if (existing != null) {
                idFor[t.id] = existing.id
            } else {
                tagList = tagList + t
                nextTag = maxOf(nextTag, t.id + 1)
                idFor[t.id] = t.id
                ops += TagOp.PutTag(t)
            }
        }
        val liveTags = HashSet<Long>().also { s -> tagList.mapTo(s) { it.id } }
        fun mapped(ids: Set<Long>) = ids.mapNotNullTo(HashSet()) { (idFor[it] ?: it).takeIf { id -> id in liveTags } }

        val next = HashMap(files)
        val forgotten = ArrayList<Long>()
        // Entries the change touched that still exist keep their own deltas; no other delta may take them over.
        val claimed = HashSet<Long>()
        for (d in u.deltas) (d.before ?: d.after)?.fileId?.takeIf { it in files }?.let { claimed += it }
        for (d in u.deltas) {
            val before = d.before
            val after = d.after
            val ownId = (before ?: after)?.fileId ?: continue
            // An entry that is gone may have been made again for the same photo since (its tags were all taken off, then
            // others put on): the reverse goes to THAT entry, so the photo never ends with two. Only an entry with the same
            // print AND the same MediaStore id counts (another file with the same print, on another volume, is not this photo).
            // When there is none the old entry is made again, under its own fileId.
            val replacement = if (ownId !in files && before != null) {
                byPrint(before.key.id, before.key.path, before.key.name, before.key.size, exactId = true, skip = claimed)?.also { claimed += it.fileId }
            } else {
                null
            }
            val id = replacement?.fileId ?: ownId
            val cur = replacement ?: files[id]
            val base = cur ?: before?.copy(tagIds = emptySet(), stars = 0, label = 0) ?: continue
            val added = mapped((after?.tagIds ?: emptySet()) - (before?.tagIds ?: emptySet()))
            val removed = mapped((before?.tagIds ?: emptySet()) - (after?.tagIds ?: emptySet()))
            val starsSet = (after?.stars ?: 0).takeIf { it != (before?.stars ?: 0) }
            val labelSet = (after?.label ?: 0).takeIf { it != (before?.label ?: 0) }
            val reverted = base.copy(
                tagIds = base.tagIds - added + removed,
                stars = if (starsSet != null && base.stars == starsSet) before?.stars ?: 0 else base.stars,
                label = if (labelSet != null && base.label == labelSet) before?.label ?: 0 else base.label,
            )
            if (cur != null && reverted == cur) continue
            if (reverted.isEmpty) {
                if (cur != null) {
                    next.remove(id)
                    forgotten += id
                }
                continue
            }
            next[id] = reverted
            ops += TagOp.PutFile(reverted)
        }
        if (forgotten.isNotEmpty()) ops += TagOp.DeleteFiles(forgotten)
        if (ops.isEmpty()) return null
        if (nextTag != nextTagId) ops += TagOp.SetCounters(nextTag, nextFileId)
        return TagChange(derive(tags = tagList, files = next, nextTagId = nextTag), ops)
    }

    // --- Staying in step ---

    /**
     * Moves what is kept for each [changes] old file to its new one (a JPG converted to HEIC, and Undo): the entry keeps its
     * own fileId and gets the new file's id and print. Safe to apply twice; only an entry that really is the old file (same
     * rule as [SameFile]) moves. A new file that already has an entry of its own gets both sets of tags and the two
     * entries become one; its own rating and label win over the old file's.
     */
    fun remap(changes: List<TagIdChange>): TagChange {
        if (files.isEmpty() || changes.isEmpty()) return TagChange(this)
        val next = HashMap(files)
        val ops = ArrayList<TagOp>()
        val forgotten = ArrayList<Long>()
        val touched = HashSet<Long>()
        for (c in changes) {
            if (c.oldId == c.newId) continue
            val entry = find(c.oldId, c.old.path, c.old.name, c.old.size)?.takeIf { it.fileId !in touched } ?: continue
            val there = find(c.newId, c.new.path, c.new.name, c.new.size)?.takeIf { it.fileId != entry.fileId && it.fileId !in touched }
            val moved = entry.copy(
                key = TagKey(c.newId, c.new.path, c.new.name, c.new.size),
                tagIds = entry.tagIds + (there?.tagIds ?: emptySet()),
                stars = there?.stars?.takeIf { it > 0 } ?: entry.stars,
                label = there?.label?.takeIf { it > 0 } ?: entry.label,
                missingSinceMs = 0,
            )
            touched += entry.fileId
            next[entry.fileId] = moved
            ops += TagOp.PutFile(moved)
            if (there != null) {
                touched += there.fileId
                next.remove(there.fileId)
                forgotten += there.fileId
            }
        }
        if (forgotten.isNotEmpty()) ops += TagOp.DeleteFiles(forgotten)
        return if (ops.isEmpty()) TagChange(this) else TagChange(derive(files = next), ops)
    }

    /**
     * Brings the entries in line with one trustworthy read of the library (the caller checks full access and that both
     * the library and Trash were read; [mounted] is the set of external volumes that read saw, null when unknown). A read
     * that shows no library at all is a failed read even when Trash answered: nothing changes. Per entry:
     * - in the library: found by its folder, name and size first, then by its id (an edit or a rename), each library
     *   photo for at most one entry (two photos that swapped ids each follow their own print); its key is refreshed and any
     *   missing mark cleared. While a volume is out or the mounted volumes are not known, the print alone is not enough for an
     *   entry whose id is not in the read (the photo may be a twin on another volume): it waits, marked missing;
     * - in Trash (by id): kept as it is, mark cleared (the photo comes back with its tags when restored);
     * - in neither: marked missing at [nowMs]; dropped after [PRUNE_GRACE_MS] (a removed SD card must not cost the
     *   tags), or at once when this app deleted it for good: [deleted] has the id AND the print of each file just deleted,
     *   and the entry must be that file (a MediaStore id given to another photo since is no proof).
     * Nothing is dropped, however long it has been missing, while a volume that held tagged photos is not mounted (an SD
     * card taken out), while the mounted volumes are not known ([mounted] null: MediaStore would not say), or when more than
     * half of all would go: an absence is not proof. Otherwise at most [PRUNE_PER_PASS]
     * go in one pass, the ones missing longest first, so a backlog drains over a few passes instead of waiting for ever.
     */
    fun reconcile(live: List<MediaItem>, trashed: List<MediaItem>, nowMs: Long, deleted: Map<Long, FilePrint> = emptyMap(), mounted: Set<String>? = null): TagChange? {
        if (live.isEmpty()) return null
        // With nothing tagged yet there is nothing to match, but the volumes are still noted: photos tagged on a card after this
        // read, and the card pulled before the next one, must still find the card known.
        if (files.isEmpty()) {
            if (mounted == null || mounted == volumes) return null
            return TagChange(derive(volumes = mounted), listOf(TagOp.SetVolumes(mounted)))
        }
        val entries = files.values
        val wantedNames = HashSet<NameSize>(entries.size * 2)
        val wantedIds = HashSet<Long>(entries.size * 2)
        for (f in entries) {
            wantedNames += NameSize(f.key.name, f.key.size)
            wantedIds += f.key.id
        }
        val liveByName = HashMap<NameSize, MutableList<MediaItem>>()
        val liveById = HashMap<Long, MediaItem>()
        for (item in live) {
            val ns = NameSize(item.name, item.sizeBytes)
            if (ns in wantedNames) liveByName.getOrPut(ns) { ArrayList(1) } += item
            if (item.id in wantedIds) liveById[item.id] = item
        }
        val trashById = HashMap<Long, MediaItem>()
        for (item in trashed) if (item.id in wantedIds) trashById[item.id] = item

        // Three passes over ALL entries, so no entry can take a photo before another entry has claimed its own: first an
        // entry whose folder, name, size AND id are a live photo's, then the folder, name and size alone (the id changed),
        // then the id rule (an edit or a rename). Two files with one print (the same name and size in the same folder on two
        // volumes: a print has no volume, MediaItem carries none) therefore never swap when one is gone.
        val taken = HashSet<Long>()
        val liveHit = HashMap<Long, MediaItem>()
        val ordered = entries.sortedBy { it.fileId }
        for (f in ordered) {
            val item = liveById[f.key.id] ?: continue
            if (item.id in taken || !SameFile.byPrint(f.key.name, f.key.path, f.key.size, item.name, item.relativePath, item.sizeBytes)) continue
            taken += item.id
            liveHit[f.fileId] = item
        }
        // A volume that held tagged photos is not mounted, or the read could not say which are (then perhaps one is out): hold.
        val volumeMissing = mounted == null || volumes.any { it !in mounted }
        // The print alone is no proof while a volume is out: the copy of a photo on the missing card may be the entry's, and a twin
        // on another volume (same folder, name and size) must not take it over. Such an entry waits, marked missing, and nothing drops it.
        if (!volumeMissing) {
            for (f in ordered) {
                if (f.fileId in liveHit) continue
                val candidates = liveByName[NameSize(f.key.name, f.key.size)] ?: continue
                val pick = candidates.firstOrNull { it.id !in taken && SameFile.byPrint(f.key.name, f.key.path, f.key.size, it.name, it.relativePath, it.sizeBytes) } ?: continue
                taken += pick.id
                liveHit[f.fileId] = pick
            }
        }
        for (f in ordered) {
            if (f.fileId in liveHit) continue
            val item = liveById[f.key.id] ?: continue
            if (item.id in taken || !SameFile.byId(f.key.name, f.key.path, f.key.size, item.name, item.relativePath, item.sizeBytes)) continue
            taken += item.id
            liveHit[f.fileId] = item
        }
        val inTrash = HashSet<Long>()
        for (f in entries) {
            if (f.fileId in liveHit) continue
            val item = trashById[f.key.id] ?: continue
            if (SameFile.byId(f.key.name, f.key.path, f.key.size, item.name, item.relativePath, item.sizeBytes)) inTrash += f.fileId
        }

        class Plan(val before: TaggedFile, val after: TaggedFile?, val graceDrop: Boolean = false)

        var unseen = 0
        val plans = entries.map { f ->
            val item = liveHit[f.fileId]
            if (item == null && f.fileId !in inTrash) unseen++
            when {
                item != null -> Plan(f, f.copy(key = TagKey.of(item), missingSinceMs = 0))
                f.fileId in inTrash -> Plan(f, f.copy(missingSinceMs = 0))
                deleted[f.key.id]?.let { SameFile.byPrint(f.key.name, f.key.path, f.key.size, it.name, it.path, it.size) } == true -> Plan(f, null)
                f.missingSinceMs == 0L -> Plan(f, f.copy(missingSinceMs = nowMs))
                nowMs - f.missingSinceMs >= PRUNE_GRACE_MS -> Plan(f, null, graceDrop = true)
                else -> Plan(f, f)
            }
        }
        val due = plans.filter { it.graceDrop }
        val hold = volumeMissing || due.size > files.size * PRUNE_MAX_FRACTION
        // The ones that go this pass: the longest missing first, at most PRUNE_PER_PASS.
        val dropNow = if (hold) emptySet() else due.sortedWith(compareBy({ it.before.missingSinceMs }, { it.before.fileId })).take(PRUNE_PER_PASS).mapTo(HashSet()) { it.before.fileId }
        // Volumes: when nothing is missing the mounted ones are the known ones; with something missing, a volume once known stays known.
        val knownVolumes = when {
            mounted == null -> volumes
            unseen == 0 -> mounted
            else -> volumes + mounted
        }
        val next = HashMap<Long, TaggedFile>()
        val ops = ArrayList<TagOp>()
        val dropped = ArrayList<Long>()
        for (p in plans) {
            val after = if (p.graceDrop && p.before.fileId !in dropNow) p.before else p.after
            if (after == null) {
                dropped += p.before.fileId
                continue
            }
            next[after.fileId] = after
            if (after != p.before) ops += TagOp.PutFile(after)
        }
        if (dropped.isNotEmpty()) ops += TagOp.DeleteFiles(dropped)
        if (knownVolumes != volumes) ops += TagOp.SetVolumes(knownVolumes)
        return if (ops.isEmpty()) null else TagChange(derive(files = next, volumes = knownVolumes), ops)
    }

    private fun derive(
        tags: List<Tag> = this.tags,
        files: Map<Long, TaggedFile> = this.files,
        nextTagId: Long = this.nextTagId,
        nextFileId: Long = this.nextFileId,
        volumes: Set<String> = this.volumes,
        keptCopy: Boolean = this.keptCopy,
    ) = TagLibrary(if (tags === this.tags) tags else tags.sortedBy { TagNames.key(it.name) }, files, nextTagId, nextFileId, volumes, keptCopy)

    companion object {
        const val MAX_STARS = 5

        /** A photo missing from every read this long is forgotten (30 days: Trash's own time, and a long SD-card trip). */
        const val PRUNE_GRACE_MS = 30L * 24 * 60 * 60 * 1000
        const val PRUNE_PER_PASS = 50
        const val PRUNE_MAX_FRACTION = 0.5

        val EMPTY = TagLibrary(emptyList(), emptyMap(), 1, 1, emptySet())

        /** The print of each of [ids] that [items] (a read from before they were deleted) has: what [reconcile] needs as `deleted`. */
        fun printsOf(ids: Set<Long>, items: List<MediaItem>): Map<Long, FilePrint> {
            if (ids.isEmpty()) return emptyMap()
            val out = HashMap<Long, FilePrint>()
            for (item in items) if (item.id in ids) out[item.id] = FilePrint(item.name, item.relativePath, item.sizeBytes)
            return out
        }

        /**
         * From what was saved: tags by name, entries by fileId (the last of two with one fileId wins). The counters are
         * raised past every id in use, whatever was saved.
         */
        fun of(
            tags: Collection<Tag>,
            files: Collection<TaggedFile>,
            nextTagId: Long = 1,
            nextFileId: Long = 1,
            volumes: Set<String> = emptySet(),
            keptCopy: Boolean = false,
        ): TagLibrary {
            val sorted = tags.distinctBy { it.id }.sortedBy { TagNames.key(it.name) }
            val ids = sorted.mapTo(HashSet()) { it.id }
            val kept = HashMap<Long, TaggedFile>()
            for (f in files) {
                val clean = f.copy(tagIds = f.tagIds.filterTo(HashSet()) { it in ids }, stars = f.stars.coerceIn(0, MAX_STARS), label = f.label.coerceIn(0, ColourLabels.COUNT))
                if (!clean.isEmpty) kept[f.fileId] = clean
            }
            val nt = maxOf(nextTagId, (sorted.maxOfOrNull { it.id } ?: 0L) + 1, 1L)
            val nf = maxOf(nextFileId, (files.maxOfOrNull { it.fileId } ?: 0L) + 1, 1L)
            return TagLibrary(sorted, kept, nt, nf, volumes, keptCopy)
        }
    }
}

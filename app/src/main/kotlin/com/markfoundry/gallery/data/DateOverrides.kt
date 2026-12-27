package com.markfoundry.gallery.data

import android.content.Context
import com.markfoundry.gallery.settings.DurableJson
import java.io.File
import java.util.concurrent.Executor
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Which file an override is for: its MediaStore id and, to find it again under a new id, its folder, name and size. */
data class DateKey(val id: Long, val path: String, val name: String, val size: Long) {
    companion object {
        fun of(item: MediaItem) = DateKey(item.id, item.relativePath, item.name, item.sizeBytes)
    }
}

/**
 * A taken-at time the user set (epoch ms), for the file [key] names. [estimated]: shifted from a date that was only an
 * estimate, so it is still shown as one ([DateSource.SET_ESTIMATE]) and never written into a new file.
 */
data class DateOverride(val key: DateKey, val ms: Long, val estimated: Boolean = false) {
    val id: Long get() = key.id
}

/** What one change did, so Undo can put every item back as it was (with its earlier date, or none). */
class DateChange internal constructor(internal val before: List<Pair<DateKey, DateOverride?>>) {
    /** Items whose date changed. */
    val count: Int get() = before.size

    companion object {
        /** A change that changed nothing (its Undo does nothing). */
        val NONE = DateChange(emptyList())
    }
}

/**
 * The dates the user set in Photos (design 5.10), "In Photos only": kept in the app's own file, not in the photo or
 * its EXIF. [DateResolver] ranks them above every date the file has. "Write to the file" (owner request 12-25) puts
 * the date into the file instead and clears the entry here ([DateOverrideStore.reset]).
 *
 * An item finds its date by the rule albums use too ([SameFile]): by its MediaStore id when the size is unchanged (a
 * move, a rename) or the name and folder are (an edit in place), so an id MediaStore gave to another file after a
 * rebuild does not take the date. Otherwise by folder, name and size, so a date survives a new id for the same file (a
 * rebuilt MediaStore, a file put back where it was). A file renamed or moved by another app under a new id loses its
 * date. Entries stay while a photo is gone for now (Trash, an SD card, partial access), so it keeps its date for when it
 * is back; only a Move to Vault drops them ([without]).
 *
 * Immutable; [millisFor] is cheap enough for every row of a 50,000-item index (two hash lookups, none when empty).
 */
class DateOverrides private constructor(val entries: List<DateOverride>) {
    private val byId = HashMap<Long, MutableList<DateOverride>>(entries.size * 2)
    private val bySize = HashMap<Long, MutableList<DateOverride>>(entries.size * 2)

    init {
        for (e in entries) {
            byId.getOrPut(e.key.id) { ArrayList(1) } += e
            bySize.getOrPut(e.key.size) { ArrayList(1) } += e
        }
    }

    val isEmpty: Boolean get() = entries.isEmpty()

    fun find(id: Long, path: String, name: String, size: Long): DateOverride? {
        if (entries.isEmpty()) return null
        byId[id]?.firstOrNull { SameFile.byId(it.key.name, it.key.path, it.key.size, name, path, size) }?.let { return it }
        return bySize[size]?.firstOrNull { SameFile.byPrint(it.key.name, it.key.path, it.key.size, name, path, size) }
    }

    fun millisFor(id: Long, path: String, name: String, size: Long): Long? = find(id, path, name, size)?.ms

    fun find(key: DateKey): DateOverride? = find(key.id, key.path, key.name, key.size)

    /**
     * Sets the date of each item (or removes it, for null); ids in [estimated] get a date that is still an estimate.
     * The entry that applied to an item is replaced by one with the item's current id, folder, name and size. Returns
     * the new state and what [undo] needs; items whose date did not change are not in it.
     */
    fun set(changes: List<Pair<DateKey, Long?>>, estimated: Set<Long> = emptySet()): Pair<DateOverrides, DateChange> {
        val removed = HashSet<DateOverride>()
        val added = ArrayList<DateOverride>()
        val before = ArrayList<Pair<DateKey, DateOverride?>>()
        for ((key, ms) in changes) {
            val old = find(key)?.takeIf { it !in removed }
            val guess = key.id in estimated
            if (old?.ms == ms && old?.key == key && old?.estimated == guess) continue
            if (old == null && ms == null) continue
            if (old != null) removed += old
            if (ms != null) added += DateOverride(key, ms, guess)
            before += key to old
        }
        if (before.isEmpty()) return this to DateChange(emptyList())
        return DateOverrides(entries.filterNot { it in removed } + added) to DateChange(before)
    }

    /** Without the dates of [ids] (photos moved to the Vault: the Vault keeps their date itself). */
    fun without(ids: Set<Long>): DateOverrides {
        if (ids.isEmpty() || entries.none { it.id in ids }) return this
        return of(entries.filterNot { it.id in ids })
    }

    /** Puts back what [change] replaced: each item's earlier entry, or none. */
    fun undo(change: DateChange): DateOverrides {
        if (change.before.isEmpty()) return this
        val removed = HashSet<DateOverride>()
        val added = ArrayList<DateOverride>()
        for ((key, old) in change.before) {
            find(key)?.let { removed += it }
            if (old != null) added += old
        }
        return DateOverrides(entries.filterNot { it in removed } + added.distinct())
    }

    fun toJson(): String {
        val list = JSONArray()
        for (e in entries) {
            list.put(
                JSONObject()
                    .put("id", e.key.id)
                    .put("path", e.key.path)
                    .put("name", e.key.name)
                    .put("size", e.key.size)
                    .put("ms", e.ms)
                    .apply { if (e.estimated) put("est", true) },
            )
        }
        return JSONObject().put("version", VERSION).put("dates", list).toString()
    }

    override fun equals(other: Any?): Boolean = other is DateOverrides && other.entries == entries

    override fun hashCode(): Int = entries.hashCode()

    companion object {
        /** Bump when the file's meaning changes; a file with a higher one is read but never written over. */
        const val VERSION = 1

        val EMPTY = DateOverrides(emptyList())

        fun of(entries: List<DateOverride>): DateOverrides = if (entries.isEmpty()) EMPTY else DateOverrides(entries)

        /** Entries without an id, a name or a date after 1970 are skipped (a damaged line, not a damaged file). */
        fun fromJson(text: String?): DateOverrides {
            if (text.isNullOrBlank()) return EMPTY
            val list = JSONObject(text).optJSONArray("dates") ?: return EMPTY
            val out = ArrayList<DateOverride>(list.length())
            for (i in 0 until list.length()) {
                val o = list.optJSONObject(i) ?: continue
                val id = o.optLong("id", -1)
                val name = o.optString("name")
                val ms = o.optLong("ms", 0)
                if (id < 0 || name.isEmpty() || ms <= 0) continue
                out += DateOverride(DateKey(id, o.optString("path"), name, o.optLong("size", -1)), ms, o.optBoolean("est", false))
            }
            return of(out)
        }
    }
}

/**
 * The dates the user set, in `date_overrides.json` in app-private storage (fsynced writes through a temp file, a
 * damaged file kept as .bak, a newer version's file never written over: [JsonFileState]). Separate from the library
 * index's database, so "Rebuild library index", a damaged index and losing media access never touch it. One per
 * process ([get]); the library index reads it and [LibraryViewModel] regroups the grid on every change.
 */
class DateOverrideStore internal constructor(private val state: JsonFileState<DateOverrides>) {
    val flow: StateFlow<DateOverrides> get() = state.flow

    /** The saved dates were read whole ([JsonFileState.healthy]). */
    val healthy: Boolean get() = state.healthy

    /**
     * Sets each item's date to its epoch ms, in Photos only (the file is not changed); [estimated]: ids whose new date
     * was shifted from an estimate.
     */
    fun set(dates: List<Pair<MediaItem, Long>>, estimated: Set<Long> = emptySet()): DateChange =
        change(dates.map { (item, ms) -> DateKey.of(item) to ms }, estimated)

    /** Back to the dates the files have (also after a date was written into the file: it carries the date now). */
    fun reset(items: List<MediaItem>): DateChange = change(items.map { DateKey.of(it) to null })

    /** Dates for files known by their key only (a copy just added, not yet in the library list). */
    fun setKeys(dates: List<Pair<DateKey, Long>>, estimated: Set<Long> = emptySet()): DateChange = change(dates, estimated)

    fun undo(change: DateChange) = state.update { it.undo(change) }

    /** Drops the dates of [ids] (after Move to Vault, review 1225b, P2 9): nothing about them stays in plain text here. */
    fun forget(ids: Set<Long>) = state.update { it.without(ids) }

    // heicconv: a JPG replaced by its HEIC keeps its date (convert/MediaIdRemap.kt, DateRemap). Written only on a change.
    internal fun remap(change: (DateOverrides) -> DateOverrides) {
        if (change(state.flow.value) !== state.flow.value) state.update(change)
    }

    private fun change(changes: List<Pair<DateKey, Long?>>, estimated: Set<Long> = emptySet()): DateChange {
        var out = DateChange(emptyList())
        state.update { current ->
            val (next, change) = current.set(changes, estimated)
            out = change
            next
        }
        return out
    }

    companion object {
        const val FILE_NAME = "date_overrides.json"

        @Volatile private var instance: DateOverrideStore? = null

        fun get(context: Context): DateOverrideStore = instance ?: synchronized(this) {
            instance ?: at(File(context.applicationContext.filesDir, FILE_NAME)).also { instance = it }
        }

        internal fun at(file: File, writer: Executor = JsonFileState.SHARED_WRITER) = DateOverrideStore(
            JsonFileState(
                file, DateOverrides::fromJson, DateOverrides::toJson,
                isValid = DurableJson::isObject,
                isNewer = { DurableJson.newerThan(it, "version", DateOverrides.VERSION) },
                writer = writer,
            ),
        )
    }
}

package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.settings.DurableJson
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import org.json.JSONArray
import org.json.JSONObject

/** The free-up list could not be written: the phone has no room (or the folder is gone). The step it was for does not happen. */
class FreeUpStoreFull(cause: Throwable? = null) : IOException("the free-up list could not be written", cause)

/**
 * The free-up store (design 3.1) in `no_backup/freeup/`, a folder of its own: `BackupLedger.clear` must never take the record of
 * what was freed and where its only copy is. Two files, in the HEIC converter's form:
 * - `journal.jsonl`: one line per change, a whole record each ("put") or a removal ("rm"), appended and synced before the step that
 *   relies on it is taken; the record in memory changes only once the line is on disk. A line cut short by a kill is skipped when
 *   read (its step was never taken: the line comes first), and the next line starts on a new one.
 * - `items.json`: every record, written whole through a synced temporary file and a rename ([compact]), after which the journal
 *   starts again. A kill between the two replays the journal over the snapshot, which changes nothing: each line is a whole record.
 *
 * A write that fails throws [FreeUpStoreFull] and changes nothing. Safe for the worker and the screen at once (one lock).
 *
 * A snapshot that cannot be read (put aside as `items.json.bak` by this load, or unreadable where it is), or a record this version
 * cannot read whole, makes the store [damaged] for the process: it is not compacted, so nothing it could not read is written over
 * or dropped, and the journal keeps every change. A `.bak` put aside in an earlier run is never written by the store.
 * Beside them: `options.json`, the choices of the last check (the move takes the same ones), and `away.json`, when each drive was
 * last seen unplugged (a copy written before that cannot be read back from the phone's memory).
 */
class FreeUpStore(val dir: File) {
    private val journal = File(dir, JOURNAL)
    private val snapshot = File(dir, SNAPSHOT)
    private var records: LinkedHashMap<String, FreeUpRecord>? = null
    private val _version = kotlinx.coroutines.flow.MutableStateFlow(0L)

    /** Goes up at every change of the records (a put, a removal, a reload): what shows them (the Photos grid's moved tiles) reads them again. */
    val version: kotlinx.coroutines.flow.StateFlow<Long> get() = _version

    /** The snapshot could not be read whole: see the class comment. */
    @Volatile
    var damaged: Boolean = false
        private set

    @Synchronized
    private fun loaded(): LinkedHashMap<String, FreeUpRecord> = records ?: load().also { records = it }

    private fun load(): LinkedHashMap<String, FreeUpRecord> {
        val out = LinkedHashMap<String, FreeUpRecord>()
        val snap = DurableJson.load(snapshot, DurableJson::isObject)
        // A record this version cannot read whole (a newer version wrote it) is left out, and must not be compacted away.
        var unread = 0
        snap.text?.let { text ->
            val items = JSONObject(text).optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) decode(items.optJSONObject(i))?.let { out[it.storeKey] = it } ?: unread++
        }
        if (journal.isFile) {
            journal.forEachLine { line ->
                // A line cut by a kill is not JSON: it never held a whole record.
                val o = runCatching { JSONObject(line) }.getOrNull() ?: return@forEachLine
                when (o.optString("op")) {
                    "put" -> decode(o.optJSONObject("r"))?.let { out[it.storeKey] = it } ?: unread++
                    "rm" -> o.optString("k").takeIf { it.isNotEmpty() }?.let { out.remove(it) }
                }
            }
        }
        if (snap.readOnly || snap.movedAside != null || unread > 0) damaged = true
        return out
    }

    /** Every record, in the order they were first written. */
    @Synchronized
    fun all(): List<FreeUpRecord> = loaded().values.toList()

    /** The records of the destination [target]. */
    @Synchronized
    fun of(target: String): List<FreeUpRecord> = loaded().values.filter { it.target == target }

    @Synchronized
    fun get(target: String, mediaId: Long): FreeUpRecord? = loaded()[FreeUpRecord.keyOf(target, mediaId)]

    /** Writes [changed] (one synced append for all of them), then holds them. Throws [FreeUpStoreFull]: then none changed. */
    @Synchronized
    fun put(changed: Collection<FreeUpRecord>) {
        if (changed.isEmpty()) return
        val map = loaded()
        append(changed.map { JSONObject().put("v", VERSION).put("op", "put").put("r", encode(it)) })
        for (r in changed) map[r.storeKey] = r
        _version.value++
    }

    fun put(record: FreeUpRecord) = put(listOf(record))

    /** Forgets the records of [keys] ([FreeUpRecord.storeKey]). Throws [FreeUpStoreFull]: then none was forgotten. */
    @Synchronized
    fun remove(keys: Collection<String>) {
        val map = loaded()
        val present = keys.filter { it in map }
        if (present.isEmpty()) return
        append(present.map { JSONObject().put("v", VERSION).put("op", "rm").put("k", it) })
        present.forEach { map.remove(it) }
        _version.value++
    }

    /**
     * Writes every record into the snapshot and starts the journal again; with no journal there is nothing new, and nothing is written
     * (a phone that never used Free up space gets no files). False when it could not (the journal then stays as it is).
     */
    @Synchronized
    fun compact(): Boolean {
        if (!journal.exists()) return true
        val map = loaded()
        // Never over a snapshot that could not be read: what it held stays where it is.
        if (damaged) return false
        dir.mkdirs()
        val items = JSONArray()
        map.values.forEach { items.put(encode(it)) }
        if (!DurableJson.write(snapshot, JSONObject().put("version", VERSION).put("items", items).toString())) return false
        return !journal.exists() || journal.delete()
    }

    /**
     * Keeps [options] for the move that follows the check. A marker ([OPTIONS_SAVING]) is made first and taken away only once the new
     * choices are in place (written through a temporary file and renamed over the old ones): while it is there, after a failed write
     * or a kill in between and after a restart too, no choices are believed and the move moves nothing, never by an earlier check's
     * choices. False when any step failed. A folder that cannot be written at all keeps the old file and no marker; the worker then
     * starts no check whose choices are not the ones kept ([FreeUpRules.choicesEnd]), so the old choices only meet old records.
     */
    @Synchronized
    fun saveOptions(options: FreeUpOptions, quickStopped: Boolean = false, refuse: String? = null): Boolean {
        val saving = File(dir, OPTIONS_SAVING)
        // The copies kept as refused go on with every save (a new start's too): only a read-back that matches takes one away.
        val refused = refusedCopies() + listOfNotNull(refuse)
        val json = encodeOptions(options).apply {
            if (quickStopped) put(QUICK_STOPPED, true)
            if (refused.isNotEmpty()) put(QUICK_REFUSED, JSONArray(refused.sorted()))
        }
        val ok = (dir.mkdirs() || dir.isDirectory) && (saving.exists() || runCatching { saving.createNewFile() }.getOrDefault(false)) &&
            DurableJson.write(File(dir, OPTIONS), json.toString()) && saving.delete()
        // Not saved: none are believed in this process either (the marker may not have been made).
        optionsLost = !ok
        return ok
    }

    @Volatile
    private var optionsLost = false

    /**
     * The choices of the last check; null when there are none, they cannot be read whole, or a save of new ones did not finish. Never
     * the defaults: they can offer more than the last check chose (every folder, an age under the one chosen), and the move must offer
     * no more than that.
     */
    /**
     * The kept choices were written by a Quick check that stopped itself (its read-back of a copy failed), not by a start: the next
     * start's save takes the mark away. False when no choices can be read.
     */
    @Synchronized
    fun quickStopped(): Boolean {
        if (optionsLost || File(dir, OPTIONS_SAVING).exists()) return false
        return DurableJson.load(File(dir, OPTIONS), DurableJson::isObject).text?.let { runCatching { JSONObject(it).optBoolean(QUICK_STOPPED, false) }.getOrDefault(false) } ?: false
    }

    /**
     * The copies a Quick check's read-back refused ([refusedKey]), kept in the same file and the same write as the choices its stop
     * put back to Full: so a kill, or a full phone, between that write and the copy's own record cannot let it pass a later Quick
     * check. Read whatever the state of the choices (more refused is the safe side); empty when the file cannot be read.
     */
    @Synchronized
    fun refusedCopies(): Set<String> {
        val text = DurableJson.load(File(dir, OPTIONS), DurableJson::isObject).text ?: return emptySet()
        val kept = runCatching { JSONObject(text).optJSONArray(QUICK_REFUSED) }.getOrNull() ?: return emptySet()
        return (0 until kept.length()).mapTo(HashSet()) { kept.optString(it) }
    }

    /**
     * [key] is kept as refused whatever the state of the choices: added to their file as it is (a save that did not finish, choices
     * this version cannot read), or to a file that holds nothing else when there is none to read, which is still no choices
     * ([decodeOptions]). The marker of an unfinished save stays. False when it could not be written.
     */
    @Synchronized
    fun refuse(key: String): Boolean {
        val file = File(dir, OPTIONS)
        val o = DurableJson.load(file, DurableJson::isObject).text?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        o.put(QUICK_REFUSED, JSONArray((refusedCopies() + key).sorted()))
        return (dir.mkdirs() || dir.isDirectory) && DurableJson.write(file, o.toString())
    }

    /** [key] was read back and is the same: it is no longer kept as refused. A write that fails leaves it refused. */
    @Synchronized
    fun unrefuse(key: String) {
        val file = File(dir, OPTIONS)
        val text = DurableJson.load(file, DurableJson::isObject).text ?: return
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return
        val left = refusedCopies() - key
        if (left.isEmpty()) o.remove(QUICK_REFUSED) else o.put(QUICK_REFUSED, JSONArray(left.sorted()))
        DurableJson.write(file, o.toString())
    }

    @Synchronized
    fun options(): FreeUpOptions? {
        if (optionsLost || File(dir, OPTIONS_SAVING).exists()) return null
        return DurableJson.load(File(dir, OPTIONS), DurableJson::isObject).text?.let { decodeOptions(JSONObject(it)) }
    }

    /** When the drive with [volumeId] was last seen unplugged, and in which boot; null when never (or written by round 2, no boot). */
    @Synchronized
    fun awayAt(volumeId: String): AwayNote? {
        val o = awayMap()?.optJSONObject(volumeId.lowercase(java.util.Locale.ROOT)) ?: return null
        val at = o.optLong("at", 0L)
        return if (at > 0) AwayNote(at, o.optInt("boot", -1)) else null
    }

    /** Notes that the drive with [volumeId] is not mounted at [atMs] in boot [boot] (written at most once a minute in one boot). */
    @Synchronized
    fun markAway(volumeId: String, atMs: Long, boot: Int) {
        val key = volumeId.lowercase(java.util.Locale.ROOT)
        val map = awayMap() ?: JSONObject()
        val last = map.optJSONObject(key)
        if (last != null && last.optInt("boot", -1) == boot && atMs - last.optLong("at", 0L) in 0 until 60_000L) return
        dir.mkdirs()
        DurableJson.write(File(dir, AWAY), map.put(key, JSONObject().put("at", atMs).put("boot", boot)).toString())
    }

    private fun awayMap(): JSONObject? = DurableJson.load(File(dir, AWAY), DurableJson::isObject).text?.let { JSONObject(it) }

    /** Reads the files again (another process, or a test that cut the journal). */
    @Synchronized
    fun reload() {
        records = null
        _version.value++
    }

    private fun append(lines: List<JSONObject>) {
        try {
            dir.mkdirs()
            // A line cut by a kill must not swallow the next one.
            val needsBreak = journal.isFile && journal.length() > 0 && RandomAccessFile(journal, "r").use { it.seek(it.length() - 1); it.read() != '\n'.code }
            val text = buildString {
                if (needsBreak) append('\n')
                lines.forEach { append(it.toString()).append('\n') }
            }
            FileOutputStream(journal, true).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
        } catch (e: IOException) {
            throw FreeUpStoreFull(e)
        }
    }

    companion object {
        /** The folder under `noBackupFilesDir`. */
        const val DIR = "freeup"
        const val JOURNAL = "journal.jsonl"
        const val SNAPSHOT = "items.json"
        const val OPTIONS = "options.json"

        /** There while new choices are being saved, and left after a save that failed: no choices are believed then. */
        const val OPTIONS_SAVING = "options.saving"
        const val AWAY = "away.json"

        /** In `options.json`, beside the choices: they were put back to the full read-back by a Quick check that stopped itself. */
        const val QUICK_STOPPED = "quickStopped"

        /** In `options.json` too: the copies a Quick check's read-back refused ([refusedCopies]). */
        const val QUICK_REFUSED = "quickRefused"

        /** One copy of one destination, as [refusedCopies] keeps it. */
        fun refusedKey(target: String, destPath: String): String = "$target\n$destPath"
        const val VERSION = 1

        fun encodeOptions(o: FreeUpOptions): JSONObject = JSONObject().put("age", o.ageDays).put("kinds", o.kinds.name)
            .put("favourites", o.includeFavourites).put("private", o.includePrivate).put("videosInFull", o.checkVideosInFull)
            .put("method", methodName(o.method))
            .apply { o.folders?.let { put("folders", JSONArray(it.sorted())) } }

        /** Null when anything is missing or unknown: no choice is guessed. A missing "folders" is every folder, as written. */
        fun decodeOptions(o: JSONObject): FreeUpOptions? = try {
            FreeUpOptions(
                ageDays = o.getInt("age"),
                kinds = FreeUpKinds.valueOf(o.getString("kinds")),
                folders = if (o.has("folders")) o.getJSONArray("folders").let { a -> (0 until a.length()).mapTo(HashSet()) { a.getString(it) } } else null,
                includeFavourites = o.getBoolean("favourites"),
                includePrivate = o.getBoolean("private"),
                // Written since round 5 only: missing is off, as it was before.
                checkVideosInFull = o.optBoolean("videosInFull", false),
                // Written since the Quick check only: missing is the full read-back, as it was before. A value this version does
                // not know makes the whole file unreadable (nothing moves): a method is never guessed.
                method = if (o.has("method")) methodOf(o.getString("method")) else CheckMethod.FULL,
            )
        } catch (e: Exception) {
            null
        }

        private fun methodName(m: CheckMethod): String = when (m) {
            CheckMethod.FULL -> "full"
            CheckMethod.QUICK -> "quick"
        }

        private fun methodOf(name: String): CheckMethod = when (name) {
            "full" -> CheckMethod.FULL
            "quick" -> CheckMethod.QUICK
            else -> throw IllegalArgumentException("an unknown check method")
        }

        fun encode(r: FreeUpRecord): JSONObject = JSONObject()
            .put("target", r.target).put("stamp", r.stamp).put("id", r.mediaId).put("key", r.key).put("name", r.name).put("folder", r.folder)
            .put("mime", r.mime).put("video", r.video).put("untyped", r.untyped).put("size", r.sizeBytes).put("modified", r.modifiedMs)
            .put("gen", r.generation).put("sha", r.sha256).put("dest", r.destPath).put("fav", r.favorite).put("taken", r.takenMs)
            .put("group", r.group).put("state", r.state.name).put("why", r.why?.name ?: "").put("verified", r.verifiedAt)
            .put("batch", r.batch).put("sent", r.sentAt).put("trashed", r.trashedAt).put("expires", r.expiresSec).put("freed", r.freedAt)
            .put("volume", r.volume).put("groupSize", r.groupSize).put("destName", r.destName).put("firstSent", r.firstSentAt)
            .put("lookedAfter", r.lookedAfter).put("copyTag", r.copyTag).put("readLevel", r.readLevel.name)
            .apply { if (r.revoked) put("revoked", true) }

        /** Null for a record that cannot be read whole (a state or a field this version does not know): it is left out, never guessed. */
        fun decode(o: JSONObject?): FreeUpRecord? {
            if (o == null) return null
            return try {
                val why = o.optString("why")
                FreeUpRecord(
                    target = o.getString("target"), stamp = o.getString("stamp"), mediaId = o.getLong("id"), key = o.getString("key"),
                    name = o.getString("name"), folder = o.getString("folder"), mime = o.getString("mime"), video = o.getBoolean("video"),
                    untyped = o.getBoolean("untyped"), sizeBytes = o.getLong("size"), modifiedMs = o.getLong("modified"),
                    generation = o.getLong("gen"), sha256 = o.getString("sha"), destPath = o.getString("dest"), favorite = o.getBoolean("fav"),
                    takenMs = o.getLong("taken"), group = o.getString("group"), state = FreeUpState.valueOf(o.getString("state")),
                    why = if (why.isEmpty()) null else FreeUpWhy.valueOf(why), verifiedAt = o.getLong("verified"), batch = o.getString("batch"),
                    sentAt = o.getLong("sent"), trashedAt = o.getLong("trashed"), expiresSec = o.getLong("expires"), freedAt = o.getLong("freed"),
                    // Kept since round 2: a record from before has none (an unknown volume, a group never whole).
                    volume = o.optString("volume", ""), groupSize = o.optInt("groupSize", 0), destName = o.optString("destName", ""), firstSentAt = o.optLong("firstSent", 0L),
                    // Since F1: a record from before has had no look after its move (a drive's never has one).
                    lookedAfter = o.optBoolean("lookedAfter", false),
                    // Since round 6: a record from before has none, and its copy is looked at by its length (and hash) alone.
                    copyTag = o.optString("copyTag", ""),
                    // Since round 6 too: a record from before, or one of a level this version does not know, was not read back as far as
                    // this check asks; it is checked again (FreeUpRules.isValid), and never left out for it.
                    readLevel = ReadLevel.entries.firstOrNull { it.name == o.optString("readLevel") } ?: ReadLevel.NONE,
                    // Since the Quick check, with the Quick level itself: written only when true, missing is false. A version from before
                    // knows neither and reads the level as none (checked again); none knows the level and not this.
                    revoked = o.optBoolean("revoked", false),
                ).takeIf { it.target.isNotEmpty() && it.mediaId > 0 }
            } catch (e: Exception) {
                null
            }
        }
    }
}

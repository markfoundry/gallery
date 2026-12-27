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
 */
class FreeUpStore(val dir: File) {
    private val journal = File(dir, JOURNAL)
    private val snapshot = File(dir, SNAPSHOT)
    private var records: LinkedHashMap<String, FreeUpRecord>? = null

    @Synchronized
    private fun loaded(): LinkedHashMap<String, FreeUpRecord> = records ?: load().also { records = it }

    private fun load(): LinkedHashMap<String, FreeUpRecord> {
        val out = LinkedHashMap<String, FreeUpRecord>()
        val snap = DurableJson.load(snapshot, DurableJson::isObject)
        snap.text?.let { text ->
            val items = JSONObject(text).optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) decode(items.optJSONObject(i))?.let { out[it.storeKey] = it }
        }
        if (journal.isFile) {
            journal.forEachLine { line ->
                val o = runCatching { JSONObject(line) }.getOrNull() ?: return@forEachLine
                when (o.optString("op")) {
                    "put" -> decode(o.optJSONObject("r"))?.let { out[it.storeKey] = it }
                    "rm" -> o.optString("k").takeIf { it.isNotEmpty() }?.let { out.remove(it) }
                }
            }
        }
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
    }

    /**
     * Writes every record into the snapshot and starts the journal again; with no journal there is nothing new, and nothing is written
     * (a phone that never used Free up space gets no files). False when it could not (the journal then stays as it is).
     */
    @Synchronized
    fun compact(): Boolean {
        if (!journal.exists()) return true
        val map = loaded()
        dir.mkdirs()
        val items = JSONArray()
        map.values.forEach { items.put(encode(it)) }
        if (!DurableJson.write(snapshot, JSONObject().put("version", VERSION).put("items", items).toString())) return false
        return !journal.exists() || journal.delete()
    }

    /** Reads the files again (another process, or a test that cut the journal). */
    @Synchronized
    fun reload() {
        records = null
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
        const val VERSION = 1

        fun encode(r: FreeUpRecord): JSONObject = JSONObject()
            .put("target", r.target).put("stamp", r.stamp).put("id", r.mediaId).put("key", r.key).put("name", r.name).put("folder", r.folder)
            .put("mime", r.mime).put("video", r.video).put("untyped", r.untyped).put("size", r.sizeBytes).put("modified", r.modifiedMs)
            .put("gen", r.generation).put("sha", r.sha256).put("dest", r.destPath).put("fav", r.favorite).put("taken", r.takenMs)
            .put("group", r.group).put("state", r.state.name).put("why", r.why?.name ?: "").put("verified", r.verifiedAt)
            .put("batch", r.batch).put("sent", r.sentAt).put("trashed", r.trashedAt).put("expires", r.expiresSec).put("freed", r.freedAt)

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
                ).takeIf { it.target.isNotEmpty() && it.mediaId > 0 }
            } catch (e: Exception) {
                null
            }
        }
    }
}

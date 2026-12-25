package com.markfoundry.gallery.convert

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import org.json.JSONObject

/** A file as the library knows it: its name, folder (RELATIVE_PATH) and size. */
data class FileId(val name: String, val path: String, val size: Long)

/** A JPG a run will convert, with what a restart needs to find and judge it again. */
data class Planned(val sourceId: Long, val file: FileId, val width: Int, val height: Int, val takenMs: Long, val favorite: Boolean)

/**
 * What the converter may take besides plain photos (HEIC-CONVERT.md, "Choices"). Portraits lose Samsung's blur data;
 * Ultra HDR photos lose their extra highlight brightness (only the base picture is converted); photos with extra
 * images inside lose those pictures; an odd-size photo loses its last pixel row or column. The defaults are what a new
 * run starts with: only the first and last are on.
 */
data class Allow(
    val portraits: Boolean = true,
    val ultraHdr: Boolean = false,
    val extraImages: Boolean = false,
    val trimOdd: Boolean = true,
) {
    companion object {
        /** Everything allowed: what the file check asks, to learn each photo's flags before the options filter them. */
        val ALL = Allow(portraits = true, ultraHdr = true, extraImages = true, trimOdd = true)
    }
}

data class RunOptions(
    val preset: QualityPreset,
    val includePortraits: Boolean,
    val onlyOlderThanWeek: Boolean,
    val onlyWhileCharging: Boolean,
    val includeUltraHdr: Boolean = false,
    val includeExtraImages: Boolean = false,
    val trimOddSizes: Boolean = true,
) {
    val allow: Allow get() = Allow(includePortraits, includeUltraHdr, includeExtraImages, trimOddSizes)
}

/**
 * Where one photo is (plan g). [TODO]: not started, or rolled back. [INSERTED]: our pending row exists ([Entry.newId]).
 * [PUBLISHED]: the HEIC is in the library and checked. [REMAPPED]: the app's own stores point at the HEIC; the JPG
 * waits for Trash. [TRASHED]: done. [KEPT]: the JPG stays ([Entry.reason]). [DROPPED] is never stored as a state: a
 * rolled-back photo is [TODO] again. [UNDONE]: Undo all put the JPG back and removed the HEIC.
 */
enum class Step { TODO, INSERTED, PUBLISHED, REMAPPED, TRASHED, KEPT, DROPPED, UNDONE }

data class Entry(
    val planned: Planned,
    val step: Step,
    val newId: Long? = null,
    val target: FileId? = null,
    /** The HEIC's `ScanPlanner.version` (its DATE_MODIFIED in seconds), for People. */
    val version: Long? = null,
    val reason: SkipReason? = null,
    /** The JPG as it was when the HEIC was made (edited since the run was planned: not [Planned.file]); null in a journal that did not record it. */
    val from: FileId? = null,
) {
    val sourceId: Long get() = planned.sourceId

    /** The JPG the stores were told about: what every reversal of this photo's remap must use. */
    val jpg: FileId get() = from ?: planned.file

    /** The remap this photo went through (JPG to HEIC); null while there is no HEIC. */
    fun remapChange(): IdChange? = newId?.let { id -> target?.let { IdChange(sourceId, id, jpg, it) } }
}

/** What a restart must do for a photo the app died in the middle of. */
sealed interface Recovery {
    /** Our row was made but the HEIC never published: delete it. */
    data class DeleteRow(val sourceId: Long, val newId: Long) : Recovery

    /** The HEIC was published but its remap may be half done: reverse the remap, delete the HEIC; the JPG never moved. */
    data class UndoRemapAndDelete(val sourceId: Long, val newId: Long) : Recovery
}

/** A run as its journal tells it. [entries] keep the run's order. */
class RunState(
    val id: String,
    val startedMs: Long,
    val options: RunOptions,
    val quality: Int?,
    val entries: Map<Long, Entry>,
    val ended: Boolean,
    val cancelled: Boolean = false,
) {
    fun waitingForTrash(): List<Entry> = entries.values.filter { it.step == Step.REMAPPED }

    fun todo(): List<Entry> = entries.values.filter { it.step == Step.TODO }

    fun converted(): List<Entry> = entries.values.filter { it.step == Step.TRASHED }

    fun kept(): List<Entry> = entries.values.filter { it.step == Step.KEPT }

    /** Bytes smaller once Trash empties: only JPGs confirmed in Trash count (plan h). */
    fun savedBytes(): Long = converted().sumOf { (it.planned.file.size - (it.target?.size ?: it.planned.file.size)).coerceAtLeast(0) }

    /** Photos whose HEIC exists (waiting or done), which Undo all would take back. */
    fun undoable(): List<Entry> = entries.values.filter { it.step == Step.REMAPPED || it.step == Step.TRASHED }

    val total: Int get() = entries.size
}

/**
 * The run's journal (plan g): `no_backup/heic-convert/journal.jsonl`, one small JSON object per line, appended and
 * fsynced before the step it records is relied on (a crash can cut only the line being written, which [load] skips).
 * [begin] starts a new file with the run and its photos; [compact] rewrites it as one line per photo at the end.
 */
class ConvertJournal(val file: File) {
    @Synchronized
    fun begin(runId: String, atMs: Long, options: RunOptions, items: List<Planned>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        FileOutputStream(tmp).use { out ->
            val w = out.bufferedWriter()
            w.write(runLine(runId, atMs, options).toString()); w.write("\n")
            for (p in items) { w.write(plan(JSONObject().put("e", "plan"), p).toString()); w.write("\n") }
            w.flush()
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) throw java.io.IOException("ConvertJournal.begin: could not write ${file.name}")
    }

    fun quality(q: Int) = append(JSONObject().put("e", "q").put("q", q))

    fun inserted(sourceId: Long, newId: Long) = append(JSONObject().put("e", "ins").put("id", sourceId).put("new", newId))

    /** [from]: the JPG as it is now, when it may differ from the planned one (an edit since); a reversal uses it. */
    fun published(sourceId: Long, newId: Long, file: FileId, version: Long, from: FileId? = null) =
        append(source(target(JSONObject().put("e", "pub").put("id", sourceId).put("new", newId), file).put("ver", version), from))

    fun remapped(sourceId: Long) = append(JSONObject().put("e", "map").put("id", sourceId))

    fun trashed(sourceId: Long) = append(JSONObject().put("e", "trash").put("id", sourceId))

    fun kept(sourceId: Long, reason: SkipReason) = append(JSONObject().put("e", "keep").put("id", sourceId).put("why", reason.name))

    fun dropped(sourceId: Long) = append(JSONObject().put("e", "drop").put("id", sourceId))

    fun undone(sourceId: Long) = append(JSONObject().put("e", "undo").put("id", sourceId))

    fun ended(atMs: Long, cancelled: Boolean) = append(JSONObject().put("e", "end").put("at", atMs).put("cancelled", cancelled))

    /** The run, or null when there is no journal or it has no run line. */
    @Synchronized
    fun load(): RunState? {
        if (!file.isFile) return null
        var id: String? = null
        var started = 0L
        var options: RunOptions? = null
        var quality: Int? = null
        var ended = false
        var cancelled = false
        val entries = LinkedHashMap<Long, Entry>()
        file.forEachLine { line ->
            val o = runCatching { JSONObject(line) }.getOrNull() ?: return@forEachLine
            val sid = o.optLong("id", -1)
            val e = entries[sid]
            when (o.optString("e")) {
                "run" -> {
                    id = o.optString("run").ifEmpty { null }
                    started = o.optLong("at")
                    // A run started before the choices existed has none of their keys: it ran with the old behaviour (nothing trimmed).
                    options = runCatching {
                        RunOptions(
                            QualityPreset.valueOf(o.getString("preset")), o.getBoolean("portraits"), o.getBoolean("older"), o.getBoolean("charging"),
                            includeUltraHdr = o.optBoolean("uhdr", false), includeExtraImages = o.optBoolean("extra", false), trimOddSizes = o.optBoolean("trim", false),
                        )
                    }.getOrNull()
                    entries.clear()
                }
                "plan" -> planOf(o)?.let { entries[it.sourceId] = Entry(it, Step.TODO) }
                "state" -> planOf(o)?.let { p ->
                    val step = runCatching { Step.valueOf(o.getString("step")) }.getOrNull() ?: return@let
                    entries[p.sourceId] = Entry(
                        p, step,
                        newId = o.optLong("new", -1).takeIf { it >= 0 },
                        target = targetOf(o),
                        version = o.optLong("ver", -1).takeIf { it >= 0 },
                        reason = reasonOf(o),
                        from = sourceOf(o),
                    )
                }
                "q" -> quality = o.optInt("q").takeIf { it > 0 }
                "ins" -> if (e != null) entries[sid] = e.copy(step = Step.INSERTED, newId = o.optLong("new"))
                "pub" -> if (e != null) entries[sid] = e.copy(step = Step.PUBLISHED, newId = o.optLong("new"), target = targetOf(o), version = o.optLong("ver"), from = sourceOf(o))
                "map" -> if (e != null) entries[sid] = e.copy(step = Step.REMAPPED)
                "trash" -> if (e != null) entries[sid] = e.copy(step = Step.TRASHED)
                "keep" -> if (e != null) entries[sid] = Entry(e.planned, Step.KEPT, reason = reasonOf(o))
                "drop" -> if (e != null) entries[sid] = Entry(e.planned, Step.TODO)
                "undo" -> if (e != null) entries[sid] = e.copy(step = Step.UNDONE)
                "end" -> {
                    ended = true
                    cancelled = o.optBoolean("cancelled")
                }
            }
        }
        val runId = id ?: return null
        val opts = options ?: return null
        return RunState(runId, started, opts, quality, entries, ended, cancelled)
    }

    /** Rewrites the journal as the run line, one state line per photo, the quality and the end (atomic rename). */
    @Synchronized
    fun compact() {
        val run = load() ?: return
        val tmp = File(file.path + ".tmp")
        FileOutputStream(tmp).use { out ->
            val w = out.bufferedWriter()
            w.write(runLine(run.id, run.startedMs, run.options).toString()); w.write("\n")
            for (e in run.entries.values) {
                val o = plan(JSONObject().put("e", "state"), e.planned).put("step", e.step.name)
                e.newId?.let { o.put("new", it) }
                e.target?.let { target(o, it) }
                e.version?.let { o.put("ver", it) }
                e.reason?.let { o.put("why", it.name) }
                source(o, e.from)
                w.write(o.toString()); w.write("\n")
            }
            run.quality?.let { w.write(JSONObject().put("e", "q").put("q", it).toString()); w.write("\n") }
            if (run.ended) { w.write(JSONObject().put("e", "end").put("at", 0).put("cancelled", run.cancelled).toString()); w.write("\n") }
            w.flush()
            out.fd.sync()
        }
        tmp.renameTo(file)
    }

    /** The screen and the worker write to one journal: one line at a time, never during [compact]. */
    @Synchronized
    private fun append(o: JSONObject) {
        file.parentFile?.mkdirs()
        // A line cut by a crash must not swallow the next one.
        val needsBreak = file.isFile && file.length() > 0 && RandomAccessFile(file, "r").use { it.seek(it.length() - 1); it.read() != '\n'.code }
        FileOutputStream(file, true).use { out ->
            val bytes = ((if (needsBreak) "\n" else "") + o.toString() + "\n").toByteArray(Charsets.UTF_8)
            out.write(bytes)
            out.fd.sync()
        }
    }

    private fun runLine(id: String, at: Long, options: RunOptions) = JSONObject().put("e", "run").put("run", id).put("at", at)
        .put("preset", options.preset.name).put("portraits", options.includePortraits).put("older", options.onlyOlderThanWeek)
        .put("charging", options.onlyWhileCharging).put("uhdr", options.includeUltraHdr).put("extra", options.includeExtraImages)
        .put("trim", options.trimOddSizes)

    private fun plan(o: JSONObject, p: Planned) = o.put("id", p.sourceId).put("name", p.file.name).put("path", p.file.path).put("size", p.file.size)
        .put("w", p.width).put("h", p.height).put("taken", p.takenMs).put("fav", p.favorite)

    private fun target(o: JSONObject, f: FileId) = o.put("tname", f.name).put("tpath", f.path).put("tsize", f.size)

    private fun source(o: JSONObject, f: FileId?) = if (f == null) o else o.put("sname", f.name).put("spath", f.path).put("ssize", f.size)

    private fun planOf(o: JSONObject): Planned? {
        val id = o.optLong("id", -1)
        val name = o.optString("name")
        if (id < 0 || name.isEmpty()) return null
        return Planned(id, FileId(name, o.optString("path"), o.optLong("size")), o.optInt("w"), o.optInt("h"), o.optLong("taken"), o.optBoolean("fav"))
    }

    private fun targetOf(o: JSONObject): FileId? = o.optString("tname").takeIf { it.isNotEmpty() }?.let { FileId(it, o.optString("tpath"), o.optLong("tsize")) }

    private fun sourceOf(o: JSONObject): FileId? = o.optString("sname").takeIf { it.isNotEmpty() }?.let { FileId(it, o.optString("spath"), o.optLong("ssize")) }

    private fun reasonOf(o: JSONObject): SkipReason? = o.optString("why").takeIf { it.isNotEmpty() }?.let { runCatching { SkipReason.valueOf(it) }.getOrNull() }

    companion object {
        /** What a restart must put right, in the run's order (plan g, crash rules). */
        fun recovery(run: RunState): List<Recovery> = run.entries.values.mapNotNull { e ->
            when (e.step) {
                Step.INSERTED -> e.newId?.let { Recovery.DeleteRow(e.sourceId, it) }
                Step.PUBLISHED -> e.newId?.let { Recovery.UndoRemapAndDelete(e.sourceId, it) }
                else -> null
            }
        }
    }
}

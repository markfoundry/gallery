package com.markfoundry.gallery.convert

import java.io.File

/**
 * What a run needs from Android ([AndroidRunPort]), so the order of its steps is tested on the JVM (ConvertRunTest).
 */
interface RunPort {
    /** The JPG as the library has it now (not in Trash), or null when it is gone. */
    fun current(id: Long): FileId?

    fun convert(p: Planned, preset: QualityPreset, quality: Int, includePortraits: Boolean, out: File): PhotoConverter.Outcome

    /** Inserts [heic] as a hidden row, hands its id to [onInserted] before writing, publishes. Null when Android refused. */
    fun publish(p: Planned, heic: File, onInserted: (Long) -> Unit): HeicLibrary.Published?

    /** The published HEIC opens and has the frame's size. */
    fun verify(id: Long, width: Int, height: Int): Boolean

    /** Removes a row the app made; true when it is gone (also when it already was). */
    fun delete(id: Long): Boolean

    /** IS_TRASHED of the row, null when there is no such row. */
    fun trashed(id: Long): Boolean?

    fun freeBytes(): Long

    /** True when the app may move JPGs to Trash without asking (media management). */
    val canTrash: Boolean

    /** Moves [ids] to Trash directly; returns those now in Trash. */
    fun trash(ids: Collection<Long>): Set<Long>

    /** [MediaIdRemap.apply]: the names of stores that failed (one that threw, or could not move or save the photo's data). */
    fun remap(changes: List<IdChange>): List<String>
}

/** The per-photo loop of a run (plan g), written down in [journal] step by step. */
class ConvertRun(
    private val journal: ConvertJournal,
    private val port: RunPort,
    private val temp: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
) {
    enum class End { DONE, STOPPED, NO_SPACE, NO_RUN }

    /** [done] photos of [total] handled; [savedBytes]: JPG minus HEIC over the photos converted so far. */
    data class Progress(val done: Int, val total: Int, val savedBytes: Long)

    /**
     * Puts right what a crash left (plan g, crash rules): a row made but not published is deleted; a HEIC published
     * but not yet confirmed in every store has its remap reversed and is deleted (its JPG never moved), so the photo
     * is converted again. A JPG waiting for Trash that is in Trash now (the user allowed it, or the app died just after
     * moving it) is noted; one that is gone for good leaves its HEIC as the only copy, which is done too.
     */
    fun recover(run: RunState) {
        for (r in ConvertJournal.recovery(run)) {
            when (r) {
                is Recovery.DeleteRow -> if (port.delete(r.newId)) journal.dropped(r.sourceId)
                is Recovery.UndoRemapAndDelete -> {
                    val e = run.entries.getValue(r.sourceId)
                    e.target?.let { port.remap(listOf(IdChange(r.sourceId, r.newId, e.planned.file, it).reversed())) }
                    if (port.delete(r.newId)) journal.dropped(r.sourceId)
                }
            }
        }
        for (e in run.waitingForTrash()) {
            if (port.trashed(e.sourceId) != false) journal.trashed(e.sourceId)
        }
    }

    fun run(shouldStop: () -> Boolean, progress: (Progress) -> Unit = {}): End {
        val loaded = journal.load() ?: return End.NO_RUN
        recover(loaded)
        temp.listFiles()?.forEach { if (it.name.endsWith(".heic")) it.delete() }
        val state = journal.load() ?: return End.NO_RUN
        if (state.ended) return End.DONE
        val quality = state.quality ?: return End.NO_RUN
        val o = state.options
        var done = state.total - state.todo().size
        var saved = state.undoable().sumOf { saving(it.planned.file, it.target) }
        for (e in state.todo()) {
            if (shouldStop()) return End.STOPPED
            if (port.freeBytes() < e.planned.file.size + SpaceEstimate.FREE_MARGIN) {
                log("run: stopped, ${port.freeBytes()} bytes free")
                return End.NO_SPACE
            }
            saved += try {
                one(e.planned, o, quality)
            } catch (x: Exception) {
                // Not a crash (those end the process and the next run recovers): roll this photo back now.
                log("run: ${e.sourceId} failed: $x")
                rollBack(e.sourceId)
                0L
            }
            done++
            progress(Progress(done, state.total, saved))
        }
        journal.ended(now(), cancelled = false)
        journal.compact()
        return End.DONE
    }

    /** One photo, from the JPG to its HEIC in the library (and the JPG in Trash when allowed). Returns the bytes saved. */
    private fun one(planned: Planned, o: RunOptions, quality: Int): Long {
        val sid = planned.sourceId
        val cur = port.current(sid) ?: return keep(sid, SkipReason.GONE)
        // Edited since the run was planned: the stores know it as it is now.
        val p = if (cur == planned.file) planned else planned.copy(file = cur)
        val out = File(temp, "$sid.heic")
        val ready = when (val c = port.convert(p, o.preset, quality, o.includePortraits, out)) {
            is PhotoConverter.Outcome.Kept -> return keep(sid, c.reason)
            is PhotoConverter.Outcome.Ready -> c
        }
        var inserted: Long? = null
        val pub = try {
            port.publish(p, ready.file) { id ->
                inserted = id
                journal.inserted(sid, id)
            }
        } finally {
            ready.file.delete()
        }
        if (pub == null) {
            // Left as INSERTED when the row would not go: the next run deletes it.
            inserted?.let { if (!port.delete(it)) return 0L }
            return keep(sid, SkipReason.NOT_SAVED)
        }
        if (!port.verify(pub.id, ready.width, ready.height)) {
            if (!port.delete(pub.id)) return 0L
            return keep(sid, SkipReason.FAILED_CHECK)
        }
        journal.published(sid, pub.id, pub.file, pub.version)
        val failed = port.remap(listOf(IdChange(sid, pub.id, p.file, pub.file)))
        if (failed.isNotEmpty()) {
            // A store could not take the photo's data over (the tags, when their file cannot be read or saved). The JPG keeps
            // everything keyed to it and does not go to Trash: the rest of the remap is undone and the HEIC taken back.
            log("run: $sid not remapped in $failed; the JPG stays")
            rollBack(sid)
            return 0L
        }
        journal.remapped(sid)
        if (port.canTrash && sid in port.trash(listOf(sid))) journal.trashed(sid)
        return saving(p.file, pub.file)
    }

    private fun keep(sid: Long, reason: SkipReason): Long {
        journal.kept(sid, reason)
        return 0L
    }

    /** After a failure that was not a crash: the same rules as [recover], for one photo, then the JPG stays. */
    private fun rollBack(sid: Long) {
        val run = journal.load() ?: return
        val e = run.entries[sid] ?: return
        val newId = e.newId
        when (e.step) {
            Step.INSERTED -> if (newId != null && !port.delete(newId)) return
            Step.PUBLISHED -> if (newId != null) {
                e.target?.let { port.remap(listOf(IdChange(sid, newId, e.planned.file, it).reversed())) }
                if (!port.delete(newId)) return
            }
            // Remapped already: the HEIC is good and in place; only Trash is left, which the screen asks for.
            Step.REMAPPED, Step.TRASHED -> return
            else -> Unit
        }
        journal.kept(sid, SkipReason.NOT_SAVED)
    }

    private fun saving(jpg: FileId, heic: FileId?): Long = heic?.let { (jpg.size - it.size).coerceAtLeast(0) } ?: 0L
}

package com.markfoundry.gallery.backup.selected

import com.markfoundry.gallery.log.Log
import com.markfoundry.sealedbucket.domain.BackupRecord
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Where the set of selections to back up is kept ([SelectedSet]). Every change is on disk before it is in [set]. Blocking: off the main thread. */
interface SelectedStore {
    val set: StateFlow<SelectedSet>

    /** A new request with its files. False when it could not be written down: nothing of it is kept, and nothing must be started for it. */
    fun add(request: SelectedRequest, items: List<SelectedItem>): Boolean
    fun done(target: String, mediaIds: Collection<Long>)

    /** The ledger row that was written for [mediaId]: what was backed up and where ([SelectedSet.copied]). Told before [done] or [uploaded]. */
    fun copied(target: String, mediaId: Long, record: BackupRecord)

    /** In the bucket and the ledger, not in the bucket's index yet ([SelectedSet.uploaded]). */
    fun uploaded(target: String, mediaIds: Collection<Long>)

    /** Files marked as sent whose copy cannot be vouched for any more wait to be sent again ([SelectedSet.unsent]). */
    fun resend(target: String, mediaIds: Collection<Long>)

    /** The bucket's index of [target] is up to date: its uploaded files are done. */
    fun listed(target: String)

    /** The index of [target] was asked after a run and does not list every file that was sent ([SelectedSet.asked]). */
    fun asked(target: String)
    fun failed(target: String, mediaId: Long, why: SelectedFailure)
    fun retry(target: String)

    /** Stop was pressed: what waits of [target] is not started again by itself. */
    fun stop(target: String)

    /** What waits of [target] may run again ("Back up" on the card). */
    fun release(target: String)
    fun forget(target: String)
    fun keepOnly(target: String)
}

/**
 * The set in one small file that outlives the process: a line per change, appended, so a file that finishes costs one short write and a kill
 * can only cut the last line short (a line that does not parse is passed over). A request is one line with all its files, forced to the disk
 * before [add] returns: it is either wholly there after a kill or was never accepted. A lost "done" line is harmless, the ledger says it again
 * at the next run ([SelectedRun.sources]). After [compactEvery] lines the file is written again as the set alone, beside the old one, and moved
 * over it.
 */
class FileSelectedStore(private val file: File, private val compactEvery: Int = COMPACT_EVERY) : SelectedStore {
    private val lock = Any()
    private var lines = 0
    private var tornTail = false
    private val state = MutableStateFlow(load())
    override val set: StateFlow<SelectedSet> = state.asStateFlow()

    override fun add(request: SelectedRequest, items: List<SelectedItem>): Boolean = change(addLine(request, items), force = true) { it.added(request, items) }

    override fun done(target: String, mediaIds: Collection<Long>) {
        if (mediaIds.isEmpty()) return
        change(JSONObject().put(EVENT, DONE).put(TARGET, target).put(IDS, JSONArray(mediaIds))) { it.done(target, mediaIds) }
    }

    override fun copied(target: String, mediaId: Long, record: BackupRecord) {
        change(JSONObject().put(EVENT, COPY).put(TARGET, target).put(ID, mediaId).put(ROW, rowOf(record))) { it.copied(target, mediaId, record) }
    }

    private fun rowOf(r: BackupRecord): JSONArray = JSONArray().put(r.key).put(r.sizeBytes).put(r.modifiedMs).put(r.destPath).put(r.atMs)

    private fun recordOf(a: JSONArray) = BackupRecord(a.getString(0), a.getLong(1), a.getLong(2), a.getString(3), a.getLong(4))

    override fun uploaded(target: String, mediaIds: Collection<Long>) {
        if (mediaIds.isEmpty()) return
        change(JSONObject().put(EVENT, UP).put(TARGET, target).put(IDS, JSONArray(mediaIds))) { it.uploaded(target, mediaIds) }
    }

    override fun resend(target: String, mediaIds: Collection<Long>) {
        if (mediaIds.isEmpty()) return
        change(JSONObject().put(EVENT, UNSENT).put(TARGET, target).put(IDS, JSONArray(mediaIds))) { it.unsent(target, mediaIds) }
    }

    override fun listed(target: String) {
        if (state.value.rowsOf(target).none { it.uploaded }) return
        change(JSONObject().put(EVENT, LISTED).put(TARGET, target)) { it.listed(target) }
    }

    override fun asked(target: String) {
        if (target !in state.value.unasked) return
        change(JSONObject().put(EVENT, ASKED).put(TARGET, target)) { it.asked(target) }
    }

    override fun failed(target: String, mediaId: Long, why: SelectedFailure) {
        change(JSONObject().put(EVENT, FAIL).put(TARGET, target).put(ID, mediaId).put(WHY, why.name)) { it.failed(target, mediaId, why) }
    }

    override fun retry(target: String) {
        change(JSONObject().put(EVENT, RETRY).put(TARGET, target)) { it.retried(target) }
    }

    override fun stop(target: String) {
        if (!state.value.waits(target) || target in state.value.held) return
        // Stop is pressed on the main thread: one short appended line, never the rewrite of the whole file.
        change(JSONObject().put(EVENT, STOP).put(TARGET, target), light = true) { it.stopped(target) }
    }

    override fun release(target: String) {
        if (target !in state.value.held) return
        change(JSONObject().put(EVENT, RELEASE).put(TARGET, target)) { it.released(target) }
    }

    override fun forget(target: String) {
        change(JSONObject().put(EVENT, FORGET).put(TARGET, target), rewrite = true) { it.forgotten(target) }
    }

    override fun keepOnly(target: String) {
        if (state.value.requests.all { it.target == target }) return
        change(JSONObject().put(EVENT, KEEP).put(TARGET, target), rewrite = true) { it.keptOnly(target) }
    }

    /**
     * Writes [line], then applies [step]. A change that cannot be written is still applied, except one that must be kept ([force]): the ledger
     * repairs the others. [rewrite]: the change forgets files, so the file is written again at once as what is left: no name of a forgotten file
     * waits in it for the next rewrite. [light]: no rewrite now, however long the file is (the next change does it).
     */
    private fun change(line: JSONObject, force: Boolean = false, rewrite: Boolean = false, light: Boolean = false, step: (SelectedSet) -> SelectedSet): Boolean = synchronized(lock) {
        val written = try {
            append(line.toString(), force)
            true
        } catch (e: IOException) {
            Log.w(TAG, "change: the list of selected files could not be written, ${e.javaClass.simpleName}")
            false
        }
        if (force && !written) return false
        state.value = step(state.value)
        if (rewrite || (written && !light && lines >= compactEvery)) compact()
        written
    }

    private fun append(line: String, force: Boolean) {
        file.parentFile?.mkdirs()
        FileOutputStream(file, true).use { out ->
            // A line a kill cut short has no end: this one starts on its own.
            out.write(((if (tornTail) "\n" else "") + line + "\n").toByteArray())
            out.flush()
            if (force) out.fd.sync()
        }
        tornTail = false
        lines++
    }

    /** The file as the set alone. Written beside it and moved over it, so a kill leaves the old file or the new one. */
    private fun compact() {
        val now = state.value
        val fresh = File(file.path + NEW_SUFFIX)
        try {
            val text = StringBuilder()
            var count = 0
            for (r in now.requests) {
                val rows = now.rows.filter { it.requestId == r.id }
                text.append(addLine(r, rows.map { it.item })).append('\n')
                count++
                for (row in rows) if (row.failure != null) {
                    text.append(JSONObject().put(EVENT, FAIL).put(TARGET, r.target).put(ID, row.item.mediaId).put(WHY, row.failure.name)).append('\n')
                    count++
                }
                val up = rows.filter { it.uploaded }.map { it.item.mediaId }
                if (up.isNotEmpty()) {
                    text.append(JSONObject().put(EVENT, UP).put(TARGET, r.target).put(IDS, JSONArray(up))).append('\n')
                    count++
                }
            }
            // The lines above mark every destination with sent files as not asked yet: those that were asked say so again.
            for (t in now.requests.filter { r -> now.rows.any { it.requestId == r.id && it.uploaded } }.mapTo(LinkedHashSet()) { it.target } - now.unasked) {
                text.append(JSONObject().put(EVENT, ASKED).put(TARGET, t)).append('\n')
                count++
            }
            for (t in now.held) {
                text.append(JSONObject().put(EVENT, STOP).put(TARGET, t)).append('\n')
                count++
            }
            FileOutputStream(fresh).use { out ->
                out.write(text.toString().toByteArray())
                out.flush()
                out.fd.sync()
            }
            Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            lines = count
        } catch (e: IOException) {
            Log.w(TAG, "compact: the list of selected files was left as it is, ${e.javaClass.simpleName}")
            fresh.delete()
        }
    }

    private fun load(): SelectedSet {
        File(file.path + NEW_SUFFIX).delete()
        val text = try {
            if (file.isFile) file.readText() else return SelectedSet()
        } catch (e: IOException) {
            Log.w(TAG, "load: the list of selected files could not be read, ${e.javaClass.simpleName}")
            return SelectedSet()
        }
        tornTail = text.isNotEmpty() && !text.endsWith("\n")
        var set = SelectedSet()
        for (line in text.lineSequence()) {
            if (line.isBlank()) continue
            lines++
            set = try {
                apply(set, JSONObject(line))
            } catch (e: JSONException) {
                // Cut short by a kill, or not a line of this file: passed over.
                set
            } catch (e: IllegalArgumentException) {
                set
            }
        }
        return set
    }

    private fun apply(set: SelectedSet, o: JSONObject): SelectedSet {
        val target = o.getString(TARGET)
        return when (o.getString(EVENT)) {
            ADD -> {
                val items = o.getJSONArray(ITEMS)
                val rows = (0 until items.length()).map { i -> items.getJSONArray(i).let { SelectedItem(it.getLong(0), it.getString(1), it.getLong(2), it.getLong(3)) } }
                // The members are written with the request; a line of the file's first form has none, and its files are its members.
                val members = o.optJSONArray(MEMBERS)?.let { m -> (0 until m.length()).mapTo(LinkedHashSet()) { m.getLong(it) } } ?: rows.mapTo(LinkedHashSet()) { it.mediaId }
                val copies = o.optJSONArray(COPIES)?.let { c -> (0 until c.length()).associate { i -> c.getJSONArray(i).let { it.getLong(0) to recordOf(it.getJSONArray(1)) } } }.orEmpty()
                set.added(SelectedRequest(o.getString(ID), target, o.getInt(TOTAL), o.getInt(ALREADY), o.getBoolean(MOBILE), o.getLong(AT), members, copies), rows)
            }
            DONE -> o.getJSONArray(IDS).let { ids -> set.done(target, (0 until ids.length()).map(ids::getLong)) }
            COPY -> set.copied(target, o.getLong(ID), recordOf(o.getJSONArray(ROW)))
            UP -> o.getJSONArray(IDS).let { ids -> set.uploaded(target, (0 until ids.length()).map(ids::getLong)) }
            UNSENT -> o.getJSONArray(IDS).let { ids -> set.unsent(target, (0 until ids.length()).map(ids::getLong)) }
            LISTED -> set.listed(target)
            ASKED -> set.asked(target)
            FAIL -> set.failed(target, o.getLong(ID), SelectedFailure.valueOf(o.getString(WHY)))
            RETRY -> set.retried(target)
            STOP -> set.stopped(target)
            RELEASE -> set.released(target)
            FORGET -> set.forgotten(target)
            KEEP -> set.keptOnly(target)
            else -> set
        }
    }

    private fun addLine(r: SelectedRequest, items: List<SelectedItem>): JSONObject = JSONObject()
        .put(EVENT, ADD).put(ID, r.id).put(TARGET, r.target).put(TOTAL, r.total).put(ALREADY, r.already).put(MOBILE, r.mobileData).put(AT, r.atMs)
        .put(ITEMS, JSONArray().also { a -> for (i in items) a.put(JSONArray().put(i.mediaId).put(i.key).put(i.sizeBytes).put(i.modifiedMs)) })
        .put(MEMBERS, JSONArray(r.members.ifEmpty { items.map { it.mediaId } }))
        .also { o -> if (r.copies.isNotEmpty()) o.put(COPIES, JSONArray().also { a -> for ((id, row) in r.copies) a.put(JSONArray().put(id).put(rowOf(row))) }) }

    private companion object {
        const val TAG = "BackupSelected"
        const val COMPACT_EVERY = 200
        const val NEW_SUFFIX = ".new"
        const val EVENT = "e"
        const val TARGET = "target"
        const val ID = "id"
        const val IDS = "ids"
        const val WHY = "why"
        const val TOTAL = "total"
        const val ALREADY = "already"
        const val MOBILE = "mobile"
        const val AT = "at"
        const val ITEMS = "items"
        const val ADD = "add"
        const val DONE = "done"
        const val UP = "up"
        const val COPY = "copy"
        const val UNSENT = "unsent"
        const val ASKED = "asked"
        const val ROW = "row"
        const val MEMBERS = "members"
        const val COPIES = "copies"
        const val LISTED = "listed"
        const val FAIL = "fail"
        const val RETRY = "retry"
        const val STOP = "stop"
        const val RELEASE = "release"
        const val FORGET = "forget"
        const val KEEP = "keep"
    }
}

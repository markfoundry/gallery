package com.markfoundry.sealedbucket.backup.cloud

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * What a cloud destination keeps on the phone between runs besides the ledger (`no_backup/cloud-state.json`; nothing in it is a
 * secret): the multipart uploads this phone began and has not finished (so a run after a kill can abort them), when the bucket's
 * index was last checked against its objects, and the number the next index segment gets.
 */
class CloudState(private val file: File?, private val stamp: String? = null) {
    private val uploads = LinkedHashSet<String>()
    private var reconciled = 0L
    private var seq = 1
    private var seqKnown = false
    private var lost = LinkedHashSet<String>()
    private var damaged = 0
    private var unreachable = 0
    private var format = 0
    private var adoptFrom = ""
    private var loaded = false

    private fun load() {
        if (loaded) return
        loaded = true
        val f = file?.takeIf { it.isFile } ?: return
        try {
            val o = JSONObject(f.readText())
            // A file written for another repository or place (the destination was changed under a run that was still writing) is not this one's.
            if (stamp != null && o.optString("stamp") != stamp) return
            o.optJSONArray("uploads")?.let { a -> for (i in 0 until a.length()) uploads += a.getString(i) }
            reconciled = o.optLong("reconciledAt")
            seq = o.optInt("nextSeq", 1).coerceAtLeast(1)
            seqKnown = o.has("nextSeq")
            o.optJSONArray("lost")?.let { a -> for (i in 0 until a.length()) lost += a.getString(i) }
            damaged = o.optInt("damaged")
            unreachable = o.optInt("unreachable").coerceAtLeast(0)
            format = o.optInt("format").coerceIn(0, CloudFormat.MARKER_MAX)
            adoptFrom = o.optString("adoptFrom")
        } catch (_: JSONException) {
            // A damaged file is a new one: the upload list is only a convenience (the next run lists the bucket's own), and the index is checked again.
        }
    }

    /**
     * What was read is given up: the next question reads the file again. For a holder that outlives other work on the same file (the removal writer,
     * kept across a backup), called with that work shut out, so that it never saves what it read before over what was saved since.
     */
    @Synchronized
    fun reopen() {
        uploads.clear()
        reconciled = 0L
        seq = 1
        seqKnown = false
        lost = LinkedHashSet()
        damaged = 0
        unreachable = 0
        format = 0
        adoptFrom = ""
        loaded = false
    }

    private fun save() {
        val f = file ?: return
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        FileOutputStream(tmp).use {
            it.write(
                // The number is written only once it is known (the bucket's own segments were looked at): a file that says 1 for a number nobody worked out would be believed after a restart.
                JSONObject().put("uploads", JSONArray(uploads.toList())).put("reconciledAt", reconciled).also { if (seqKnown) it.put("nextSeq", seq) }
                    .put("lost", JSONArray(lost.toList())).put("damaged", damaged).put("unreachable", unreachable).put("format", format).put("adoptFrom", adoptFrom).also { if (stamp != null) it.put("stamp", stamp) }.toString().toByteArray(),
            )
            it.fd.sync()
        }
        if (!tmp.renameTo(f)) throw IOException("could not save the cloud state")
    }

    @Synchronized
    fun add(name: String, uploadId: String) {
        load()
        uploads += "$name $uploadId"
        save()
    }

    @Synchronized
    fun remove(name: String, uploadId: String) {
        load()
        if (uploads.removeIf { isUpload(it, name, uploadId) }) save()
    }

    /** The uploads this phone began and has not finished: object name and upload id. */
    @Synchronized
    fun all(): List<Pair<String, String>> {
        load()
        return uploads.map { it.split(' ').let { p -> p[0] to p[1] } }
    }

    /**
     * An attempt to abort this upload failed in a way that may pass (the bucket was busy or unreachable): counts it, kept with the entry, and
     * answers how many attempts have failed so far, so a caller can give up on an upload that nothing will abort.
     */
    @Synchronized
    fun abortFailed(name: String, uploadId: String): Int {
        load()
        val old = uploads.firstOrNull { isUpload(it, name, uploadId) } ?: return 0
        val tries = (old.split(' ').getOrNull(2)?.toIntOrNull() ?: 0) + 1
        uploads.remove(old)
        uploads += "$name $uploadId $tries"
        save()
        return tries
    }

    /** An entry is `name uploadId` and, after a failed abort, `name uploadId tries`. */
    private fun isUpload(entry: String, name: String, uploadId: String): Boolean = entry.split(' ').let { it.size >= 2 && it[0] == name && it[1] == uploadId }

    /** When the index was last checked against the bucket's objects (0: never). */
    @Synchronized
    fun reconciledAtMs(): Long {
        load()
        return reconciled
    }

    /**
     * Records a check of the index against the bucket's objects. A check that left objects to adopt is **not marked done** (the next run does it again) and keeps
     * [adoptedUpTo], the last object it looked at, so the next one goes on from there and does not read again the objects it left alone.
     */
    @Synchronized
    fun setReconciled(atMs: Long, nextSeq: Int, newLost: Collection<String>, newDamaged: Int, done: Boolean = true, adoptedUpTo: String = "") {
        load()
        if (done) reconciled = atMs
        adoptFrom = if (done) "" else adoptedUpTo
        seq = maxOf(seq, nextSeq)
        seqKnown = true
        val next = LinkedHashSet(newLost)
        val moved = next != lost
        lost = next
        damaged = newDamaged
        save()
        if (moved) lossChanged()
    }

    /** The object (its id) the last unfinished check of the bucket's objects stopped at; the next one looks at those after it. Empty: from the start. */
    @Synchronized
    fun adoptedUpTo(): String {
        load()
        return adoptFrom
    }

    /**
     * The bucket was found wiped or replaced (its key object had to be written again): the number of the next index segment is worked out from the segments the
     * bucket holds now (none, for a folder that was emptied: numbering starts at 1 and leaves no gap), the objects the old check had looked at are looked at again, and the
     * damage the old numbers showed is no longer counted (the next check counts what is there).
     */
    @Synchronized
    fun restartSequence() {
        load()
        seq = 1
        seqKnown = false
        damaged = 0
        adoptFrom = ""
        save()
    }

    /** The index is to be checked against the bucket again at the next chance (the bucket was found wiped or replaced): a check that was due in a week is due now. */
    @Synchronized
    fun clearReconciled() {
        load()
        if (reconciled == 0L) return
        reconciled = 0L
        save()
    }

    /** The highest version this device saw the repository's marker say (0: none yet). A repair never writes a lower one (spec/CLOUD_DELETE.md section 4). */
    @Synchronized
    fun format(): Int {
        load()
        return format
    }

    @Synchronized
    fun sawFormat(version: Int) {
        load()
        if (version in (format + 1)..CloudFormat.MARKER_MAX) {
            format = version
            save()
        }
    }

    /** What the last check found missing and not put right since (ids of files the index names and the bucket lacks), kept until a later check says otherwise. */
    @Synchronized
    fun lostIds(): Set<String> {
        load()
        return lost.toSet()
    }

    /** Index segments the last check could not read, or numbers no segment carries. */
    @Synchronized
    fun damagedSegments(): Int {
        load()
        return damaged
    }

    @Synchronized
    fun setLoss(ids: Collection<String>, damagedSegments: Int) {
        load()
        val same = lost.size == ids.size && lost.containsAll(ids)
        if (same && damaged == damagedSegments) return
        lost = LinkedHashSet(ids)
        damaged = damagedSegments
        save()
        if (!same) lossChanged()
    }

    /** The sequence number the next index segment gets. */
    @Synchronized
    fun nextSeq(): Int {
        load()
        return seq
    }

    /** The number is only worth using once the bucket's own segments were looked at (a phone that lost this file starts again at 1, the bucket may be at 80). */
    @Synchronized
    fun seqKnown(): Boolean {
        load()
        return seqKnown
    }

    @Synchronized
    fun setNextSeq(n: Int) {
        load()
        seq = maxOf(seq, n)
        seqKnown = true
        save()
    }

    /** How many runs in a row ended without reaching the bucket and without copying a file: what a retry's wait is worked out from. Reset by a run that copied one. */
    @Synchronized
    fun unreachableRuns(): Int {
        load()
        return unreachable
    }

    /** Keeps [runs] as [unreachableRuns] and answers it; the count is the answer even when it could not be saved. */
    @Synchronized
    fun setUnreachableRuns(runs: Int): Int {
        load()
        if (unreachable == runs) return runs
        unreachable = runs
        try {
            save()
        } catch (_: IOException) {
            // Held in memory for this process; a count that is lost only makes the next wait the shortest again.
        }
        return runs
    }

    companion object {
        private val _lossChanges = MutableStateFlow(0L)

        /**
         * Counts every change of the list of lost files ([lostIds]) written in this process, whichever instance wrote it: what shows which
         * files are backed up reads the list again when it moves. A count only.
         */
        val lossChanges: StateFlow<Long> get() = _lossChanges

        private fun lossChanged() {
            _lossChanges.update { it + 1 }
        }
    }
}

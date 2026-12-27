package com.markfoundry.gallery.backup.cloud

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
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
        } catch (_: JSONException) {
            // A damaged file is a new one: the upload list is only a convenience (the next run lists the bucket's own), and the index is checked again.
        }
    }

    private fun save() {
        val f = file ?: return
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        FileOutputStream(tmp).use {
            it.write(
                JSONObject().put("uploads", JSONArray(uploads.toList())).put("reconciledAt", reconciled).put("nextSeq", seq)
                    .put("lost", JSONArray(lost.toList())).put("damaged", damaged).also { if (stamp != null) it.put("stamp", stamp) }.toString().toByteArray(),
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
        if (uploads.remove("$name $uploadId")) save()
    }

    /** The uploads this phone began and has not finished: object name and upload id. */
    @Synchronized
    fun all(): List<Pair<String, String>> {
        load()
        return uploads.map { it.substringBefore(' ') to it.substringAfter(' ') }
    }

    /** When the index was last checked against the bucket's objects (0: never). */
    @Synchronized
    fun reconciledAtMs(): Long {
        load()
        return reconciled
    }

    @Synchronized
    fun setReconciled(atMs: Long, nextSeq: Int, newLost: Collection<String>, newDamaged: Int) {
        load()
        reconciled = atMs
        seq = maxOf(seq, nextSeq)
        seqKnown = true
        lost = LinkedHashSet(newLost)
        damaged = newDamaged
        save()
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
        if (lost.size == ids.size && lost.containsAll(ids) && damaged == damagedSegments) return
        lost = LinkedHashSet(ids)
        damaged = damagedSegments
        save()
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
}

package com.markfoundry.gallery.backup.cloud.share

import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.Gcm
import com.markfoundry.gallery.backup.cloud.SealedBucketInternal
import com.markfoundry.gallery.backup.cloud.Utf8
import com.markfoundry.gallery.backup.cloud.hkdfSha256
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The list of links is there and cannot be read: nothing is added to it (it is kept for the owner to decide). */
internal class ShareListUnreadable : IOException("the list of links cannot be read")

/**
 * The phone's list of the links it made (`no_backup/cloud-shares.json`, docs/WEB_SHARING.md section 7): one file **sealed** with a key made from the master
 * key, `HKDF(M, 32 zero bytes, "gcb1/shares")`, and stamped for its destination ([CloudKeys.stamp]) in the authenticated data, as the index journal is, so it
 * holds nothing readable and another repository's or place's list is not read as this one's. It is put in place whole: written beside, made durable, renamed
 * over, so a kill leaves the old list or the new one. Per link it keeps what [ShareRecord] holds, never a file name.
 *
 * A file that is there and does not open (another repository's, or damaged) is **never written over**: [unreadable] says so, [all] is empty, [liveCount] is
 * not known, [add] refuses ([ShareListUnreadable]), and only [startOver] (the owner's choice) removes it. [sync] makes a write durable (a test interrupts
 * it there). One instance a file: the list is read once and kept, under this instance's lock.
 */
class ShareList @SealedBucketInternal constructor(
    private val file: File,
    private val keys: CloudKeys,
    stamp: String,
    private val sync: (FileOutputStream) -> Unit = { it.fd.sync() },
) {
    private val ad = "gcb1/shares/$stamp".toByteArray()
    private var records: MutableList<ShareRecord>? = null

    private var damaged = false

    /** The file is there and does not open: what it held cannot be shown, and nothing is added to it until [startOver]. */
    @Synchronized
    fun unreadable(): Boolean = loaded().let { damaged }

    @Synchronized
    fun all(): List<ShareRecord> = loaded().toList()

    /** Links that still work at [nowMs]: what "Stop using this bucket" counts first. Null when the list cannot be read (not known, never 0). */
    @Synchronized
    fun liveCount(nowMs: Long): Int? = loaded().takeUnless { damaged }?.count { it.state(nowMs) == ShareState.LIVE }

    /** Adds [record]; [ShareListUnreadable] when the file there cannot be read, which is kept as it is. */
    @Synchronized
    @SealedBucketInternal
    fun add(record: ShareRecord) {
        val list = loaded()
        if (damaged) throw ShareListUnreadable()
        require(list.none { it.id == record.id }) { "that link is in the list" }
        save(list + record)
    }

    /** Removes the file, read or not (the owner chose to start a new list): the links it held are no longer listed, and keep working until they end. */
    @Synchronized
    fun startOver() {
        if (file.exists() && !file.delete()) throw IOException("could not remove the list of links")
        records = ArrayList()
        damaged = false
    }

    /** The owner cancelled [id] (tier 2): it stays in the list as cancelled. False when it is not there or is a tier 1 link (which cannot be cancelled). */
    @Synchronized
    fun markCancelled(id: ShareId): Boolean {
        val list = loaded()
        val at = list.indexOfFirst { it.id == id && it.tier == ShareTier.SERVICE }.takeIf { it >= 0 } ?: return false
        save(list.toMutableList().also { it[at] = it[at].asCancelled() })
        return true
    }

    @Synchronized
    fun remove(id: ShareId): Boolean {
        val list = loaded()
        if (list.none { it.id == id }) return false
        save(list.filterNot { it.id == id })
        return true
    }

    private fun loaded(): MutableList<ShareRecord> = records ?: read().also { records = it }

    private fun read(): MutableList<ShareRecord> {
        if (!file.isFile) return ArrayList()
        val sealed = file.readBytes()
        val key = listKey()
        val plain = try {
            Gcm.open(key, sealed, ad)
        } catch (_: GeneralSecurityException) {
            damaged = true
            return ArrayList()
        } finally {
            key.fill(0)
        }
        try {
            return parse(plain) ?: ArrayList<ShareRecord>().also { damaged = true }
        } finally {
            plain.fill(0)
        }
    }

    private fun save(list: List<ShareRecord>) {
        val plain = json(list)
        val key = listKey()
        val sealed = try {
            Gcm.seal(key, plain, ad)
        } finally {
            key.fill(0)
            plain.fill(0)
        }
        file.parentFile?.mkdirs()
        val next = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(next).use {
            it.write(sealed)
            sync(it)
        }
        if (!next.renameTo(file)) throw IOException("could not save the list of links")
        records = list.toMutableList()
        damaged = false
    }

    private fun listKey(): ByteArray {
        val master = keys.master()
        try {
            return hkdfSha256(master, ByteArray(32), "gcb1/shares".toByteArray(), 32)
        } finally {
            master.fill(0)
        }
    }

    companion object {
        /** The file's name in the no-backup folder. */
        const val FILE = "cloud-shares.json"

        private fun json(list: List<ShareRecord>): ByteArray = JSONObject().put("v", 1).put(
            "links",
            JSONArray(
                list.map { r ->
                    JSONObject().put("id", r.id.hex).put("s", r.s().let { c -> try { ShareText.b64(c) } finally { c.fill(0) } }).put("tier", r.tier.number).put("c", r.createdMs).put("e", r.endMs)
                        .put("photos", r.photos).put("videos", r.videos).put("link", r.link).put("cancelled", r.cancelled)
                        .also { o -> r.serviceHost?.let { o.put("host", it) } }
                },
            ),
        ).toString().toByteArray(Charsets.UTF_8)

        /** The records of an opened list, or null when it is not one this version writes (it was authenticated, so that is another version's or a bug). */
        private fun parse(plain: ByteArray): MutableList<ShareRecord>? = try {
            val o = JSONObject(Utf8.strict(plain) ?: return null)
            if (o.opt("v") != 1) return null
            val links = o.opt("links") as? JSONArray ?: return null
            (0 until links.length()).mapTo(ArrayList()) { i ->
                val r = links.opt(i) as? JSONObject ?: return null
                val s = ShareText.key(r.opt("s") as? String ?: return null) ?: return null
                try {
                    record(r, s) ?: return null
                } finally {
                    // The record keeps its own copy.
                    s.fill(0)
                }
            }
        } catch (_: JSONException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

        /** One link of an opened list, or null when a field is missing or of another type. */
        private fun record(r: JSONObject, s: ByteArray): ShareRecord? {
            return ShareRecord(
                id = ShareId.parse(r.opt("id") as? String ?: return null) ?: return null,
                s = s,
                tier = ShareTier.of(r.opt("tier") as? Int ?: return null) ?: return null,
                createdMs = r.whole("c") ?: return null,
                endMs = r.whole("e") ?: return null,
                photos = r.opt("photos") as? Int ?: return null,
                videos = r.opt("videos") as? Int ?: return null,
                link = r.opt("link") as? String ?: return null,
                serviceHost = r.opt("host") as? String,
                cancelled = r.opt("cancelled") as? Boolean ?: return null,
            )
        }

        private fun JSONObject.whole(key: String): Long? = when (val x = opt(key)) {
            is Int -> x.toLong()
            is Long -> x
            else -> null
        }
    }
}

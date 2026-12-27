package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.vault.Gcm
import com.markfoundry.gallery.vault.Rng
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException

/**
 * The index of what is in the bucket, written as small encrypted segments (docs/CLOUD_BACKUP.md section 5). An entry is put in a
 * local journal, sealed, **before** its object is completed, so a run that dies after uploading loses none: the next run's
 * [flush] writes what the journal holds. A segment is up to [SEGMENT] entries; [flush] is asked every [FLUSH_EVERY] files and
 * at the end of a run. The journal holds nothing readable (each entry is sealed with a key made from the master key).
 * [journal] null: no file (a reader, or a test that does not need one).
 */
class CloudIndex(
    private val s3: S3Client,
    private val keys: CloudKeys,
    private val journal: File?,
    private val random: () -> ByteArray = { Rng.bytes(16) },
) {
    private val pending = ArrayList<CloudEntry>()
    private var loaded = false
    private var known: MutableSet<String>? = null

    private fun load() {
        if (loaded) return
        loaded = true
        if (journal == null || !journal.isFile) return
        val key = keys.journal()
        try {
            DataInputStream(journal.inputStream().buffered()).use { input ->
                while (true) {
                    val n = try {
                        input.readInt()
                    } catch (_: EOFException) {
                        break
                    }
                    if (n !in 1..MAX_RECORD) break
                    val blob = ByteArray(n)
                    try {
                        input.readFully(blob)
                    } catch (_: EOFException) {
                        break // a record cut short by a kill: the entry was never counted as written
                    }
                    try {
                        CloudEntry.fromJson(String(Gcm.open(key, blob, AD), Charsets.UTF_8))?.let(pending::add)
                    } catch (_: GeneralSecurityException) {
                        break
                    }
                }
            }
        } finally {
            key.fill(0)
        }
    }

    @Synchronized
    fun pendingCount(): Int {
        load()
        return pending.size
    }

    /** Puts [entry] in the journal (and makes it durable) before its object is completed. */
    @Synchronized
    fun add(entry: CloudEntry) {
        load()
        append(entry)
        pending += entry
        known?.add(entry.id)
    }

    private fun append(entry: CloudEntry) {
        val file = journal ?: return
        file.parentFile?.mkdirs()
        val key = keys.journal()
        try {
            val blob = Gcm.seal(key, entry.toJson().toByteArray(Charsets.UTF_8), AD)
            FileOutputStream(file, true).use { out ->
                out.write(java.nio.ByteBuffer.allocate(4).putInt(blob.size).array())
                out.write(blob)
                out.fd.sync()
            }
        } finally {
            key.fill(0)
        }
    }

    private fun rewrite() {
        val file = journal ?: return
        if (pending.isEmpty()) {
            file.delete()
            return
        }
        file.delete()
        for (e in pending) append(e)
    }

    /**
     * Uploads what the journal holds as segments (256 entries at most each) and empties the journal as each is stored. A
     * failure leaves the rest in the journal for the next time, and throws.
     */
    @Synchronized
    fun flush() {
        load()
        while (pending.isNotEmpty()) {
            val batch = pending.take(SEGMENT)
            val plain = CloudEntry.lines(batch)
            val sealed = CloudSeal.seal(keys.master(), CloudFormat.KIND_INDEX, CloudFormat.NO_ID, plain)
            s3.put("x/" + CloudKeys.hex(random()), sealed)
            repeat(batch.size) { pending.removeAt(0) }
            rewrite()
        }
    }

    /** Every entry of every segment, merged by id (a reader's view). A segment that does not open is skipped. */
    fun readAll(): List<CloudEntry> {
        val all = ArrayList<CloudEntry>()
        val master = keys.master()
        try {
            for (o in s3.listAll("x/")) {
                val bytes = s3.get(o.key) ?: continue
                try {
                    all += CloudEntry.parseLines(CloudSeal.open(master, CloudFormat.KIND_INDEX, CloudFormat.NO_ID, bytes))
                } catch (_: CloudCryptoException) {
                    continue
                }
            }
        } finally {
            master.fill(0)
        }
        return CloudEntry.merge(all)
    }

    /** Adds [entry] unless the bucket's index (or this run's journal) has its id already. Reads the segments once. */
    @Synchronized
    fun ensureIndexed(entry: CloudEntry) {
        load()
        val ids = known ?: HashSet<String>().also { set ->
            readAll().mapTo(set) { it.id }
            pending.mapTo(set) { it.id }
            known = set
        }
        if (entry.id !in ids) add(entry)
    }

    companion object {
        const val SEGMENT = 256
        const val FLUSH_EVERY = 200
        private const val MAX_RECORD = 64 * 1024
        private val AD = "gcb1/journal".toByteArray()
    }
}

/** The multipart uploads this phone began and has not finished, so a run after a kill can abort them (`no_backup/cloud-uploads.json`). */
class UploadLog(private val file: File?) {
    private val lines = LinkedHashSet<String>()
    private var loaded = false

    private fun load() {
        if (loaded) return
        loaded = true
        file?.takeIf { it.isFile }?.readLines()?.filter { it.isNotBlank() }?.let(lines::addAll)
    }

    private fun save() {
        val f = file ?: return
        f.parentFile?.mkdirs()
        if (lines.isEmpty()) {
            f.delete()
            return
        }
        val tmp = File(f.parentFile, f.name + ".tmp")
        FileOutputStream(tmp).use { it.write(lines.joinToString("\n").toByteArray()); it.fd.sync() }
        if (!tmp.renameTo(f)) throw IOException("could not save the upload list")
    }

    @Synchronized
    fun add(name: String, uploadId: String) {
        load()
        lines += "$name $uploadId"
        save()
    }

    @Synchronized
    fun remove(name: String, uploadId: String) {
        load()
        if (lines.remove("$name $uploadId")) save()
    }

    @Synchronized
    fun all(): List<Pair<String, String>> {
        load()
        return lines.map { it.substringBefore(' ') to it.substringAfter(' ') }
    }
}

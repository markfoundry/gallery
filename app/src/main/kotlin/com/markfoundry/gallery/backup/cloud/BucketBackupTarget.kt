package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.backup.BackupTargetIds
import com.markfoundry.gallery.backup.KeyedTarget
import com.markfoundry.gallery.backup.TargetEntry
import com.markfoundry.gallery.backup.TargetFile
import com.markfoundry.gallery.backup.TargetFileTooBig
import com.markfoundry.gallery.domain.BackupSource
import com.markfoundry.gallery.net.SigV4
import com.markfoundry.gallery.vault.Rng
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** Makes the thumbnail of a photo or a video frame, as JPEG bytes (about 320 px on the long side); null when it cannot. */
fun interface ThumbnailMaker {
    fun make(source: BackupSource): ByteArray?
}

/** Where a bucket backup goes: the endpoint host, the bucket and the folder prefix (`""` or `name/`). */
class CloudDestination(val host: String, val bucket: String, val prefix: String)

/**
 * A backup destination in an S3-compatible bucket, behind [com.markfoundry.gallery.backup.BackupTarget]
 * (docs/CLOUD_BACKUP.md): each file is encrypted on the phone as it streams out, uploaded in parts (one buffered at a time),
 * given an id worked out from its key, size and modified time, and listed in the encrypted index. It never deletes anything
 * from the bucket. A bucket that cannot be used ends the run ([CloudUnavailable], [CloudFull]); a file that fails alone
 * fails alone.
 */
class BucketBackupTarget(
    private val s3: S3Client,
    private val keys: CloudKeys,
    private val repoCheck: String,
    private val index: CloudIndex,
    private val uploads: UploadLog,
    private val thumbnails: ThumbnailMaker,
    private val isPrivate: (BackupSource) -> Boolean,
    destination: CloudDestination,
    private val now: () -> Long = System::currentTimeMillis,
    /** A segment of the index is stored after this many files; also at the end of a run. */
    private val flushEvery: Int = CloudIndex.FLUSH_EVERY,
) : KeyedTarget {
    override val id: String = BackupTargetIds.cloud(destination.host, destination.bucket, destination.prefix)

    /** A bucket keeps no modified time of a file: the planner compares the ledger's size and time. */
    override val keepsModifiedTime: Boolean = false

    override fun freeBytes(): Long? = null

    override fun list(dir: List<String>): List<TargetEntry> = emptyList()

    override fun open(dir: List<String>, entry: TargetEntry): InputStream? = null

    override fun startFile(dir: List<String>, tempName: String): TargetFile = throw UnsupportedOperationException("a bucket files each photo by its source")

    override fun delete(dir: List<String>, name: String): Boolean = false

    /** Ids found by one listing of `o/` when the ledger is empty (a first run, or a lost ledger): answers "already there" without one request per file. */
    private var listing: Map<String, Long>? = null
    private var partBuffer = ByteArray(0)

    // ------------------------------------------------------------------------------------------------------ preflight

    override fun preflight() = guarded {
        s3.headBucket()
        val repo = s3.get("repo.json", limit = 4096)?.let(CloudRepo::parseRepo)
        if (repo == null || repo.check != repoCheck) throw CloudUnavailable(CloudWhy.WRONG_CODE)
        abortStale()
        index.flush()
    }

    /** Aborts the uploads a kill left (they are billed as storage): ours by the id this phone kept, and anyone else's only when a day old. */
    private fun abortStale() {
        for ((name, uploadId) in uploads.all()) {
            s3.abort(name, uploadId)
            uploads.remove(name, uploadId)
        }
        val cutoff = now() - FOREIGN_UPLOAD_AGE_MS
        for (u in s3.listUploads("o/")) if (u.initiatedMs in 1 until cutoff) s3.abort(u.key, u.uploadId)
    }

    override fun planned(pending: Int, ledgerRows: Int) {
        listing = null
        if (ledgerRows > 0 || pending == 0) return
        // No row at all: every id is looked for. One listing of the objects answers for all of them.
        listing = try {
            guarded { s3.listAll("o/").associate { it.key.removePrefix("o/") to it.size } }
        } catch (e: IOException) {
            if (e is CloudFailure) throw e
            null
        }
    }

    // --------------------------------------------------------------------------------------------------- lost ledger

    override fun alreadyHas(source: BackupSource): Boolean = guarded {
        val id = keys.id(source.key, source.sizeBytes, source.modifiedMs)
        val hex = CloudKeys.hex(id)
        val expected = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, source.sizeBytes)
        val known = listing
        val found = if (known != null) {
            known[hex] == expected
        } else {
            val head = s3.head("o/$hex")
            head != null && head.length == expected && (head.tag == null || head.tag == keys.tag(id, source.sizeBytes, source.modifiedMs))
        }
        if (found) index.ensureIndexed(entryOf(source, hex, thumbnail = s3.head("t/$hex") != null, sha256 = null))
        found
    }

    override fun pathFor(source: BackupSource): String = "o/" + CloudKeys.hex(keys.id(source.key, source.sizeBytes, source.modifiedMs))

    private fun entryOf(source: BackupSource, hex: String, thumbnail: Boolean, sha256: String?) = CloudEntry(
        id = hex, name = source.name, folder = source.relativePath, mime = source.mime, size = source.sizeBytes, modifiedMs = source.modifiedMs,
        takenMs = source.dateMs, width = source.width, height = source.height, privateFolder = isPrivate(source), sha256 = sha256, thumbnail = thumbnail, atMs = now(),
    )

    // ------------------------------------------------------------------------------------------------------- upload

    override fun startFile(source: BackupSource): TargetFile = guarded {
        val id = keys.id(source.key, source.sizeBytes, source.modifiedMs)
        val total = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, source.sizeBytes)
        val part = partSize(total)
        if (part > MAX_PART) throw TargetFileTooBig("the file needs parts of $part bytes")
        // The thumbnail is made first, so the metadata can say whether there is one; failing to make it never fails the photo.
        val thumb = try {
            thumbnails.make(source)
        } catch (e: RuntimeException) {
            null
        }
        Upload(source, id, total, part, thumb)
    }

    private inner class Upload(val source: BackupSource, val id: ByteArray, val total: Long, val part: Int, thumb: ByteArray?) : TargetFile {
        private val hex = CloudKeys.hex(id)
        private val objectName = "o/$hex"
        private val single = total <= part
        private val capacity = if (single) total.toInt() else part
        private val sha = MessageDigest.getInstance("SHA-256")
        private val thumbSealed: ByteArray? = thumb?.let { sealThumb(it) }
        private val entry = entryOf(source, hex, thumbnail = thumb != null, sha256 = null)
        private val meta = mapOf(S3Client.TAG_HEADER to keys.tag(id, source.sizeBytes, source.modifiedMs))
        private var uploadId: String? = null
        private val etags = ArrayList<Pair<Int, String>>()
        private var filled = 0
        private var closed = false
        private val buf: ByteArray

        private val sealing: SealingOutputStream

        init {
            if (partBuffer.size < capacity) partBuffer = ByteArray(maxOf(capacity, MIN_PART))
            buf = partBuffer
            val salt = Rng.bytes(CloudFormat.SALT)
            val header = CloudFormat.header(CloudFormat.KIND_ORIGINAL, salt)
            val master = keys.master()
            val key = keys.objectKey(CloudFormat.KIND_ORIGINAL, id, salt)
            val block = try {
                CloudFormat.sealMeta(master, id, header, entry.blockJson())
            } finally {
                master.fill(0)
            }
            sealing = SealingOutputStream(Sink(), key, header, id, block, CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL))
        }

        private fun sealThumb(bytes: ByteArray): ByteArray {
            val master = keys.master()
            try {
                return CloudSeal.seal(master, CloudFormat.KIND_THUMB, id, bytes)
            } finally {
                master.fill(0)
            }
        }

        /** The ciphertext lands here: one part is held, and a full one goes out when more follows it. */
        private inner class Sink : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(b: ByteArray, off: Int, len: Int) {
                var at = off
                var left = len
                while (left > 0) {
                    if (filled == capacity) {
                        if (single) throw IOException("the file is longer than it was said to be")
                        sendPart()
                    }
                    val n = minOf(left, capacity - filled)
                    System.arraycopy(b, at, buf, filled, n)
                    filled += n
                    at += n
                    left -= n
                }
            }
        }

        private fun sendPart() {
            val upload = uploadId ?: s3.createUpload(objectName, meta).also {
                uploadId = it
                uploads.add(objectName, it)
            }
            val number = etags.size + 1
            etags += number to guarded { s3.uploadPart(objectName, upload, number, buf, filled, SigV4.sha256Hex(buf, 0, filled)) }
            filled = 0
        }

        override val output: OutputStream = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(b: ByteArray, off: Int, len: Int) {
                sha.update(b, off, len)
                guarded { sealing.write(b, off, len) }
            }
        }

        /** The content size (what was written), after the last part is out; a single object waits for [commit]. */
        override fun finish(): Long {
            guarded {
                sealing.finishStream()
                if (!single && filled > 0) sendPart()
            }
            return sealing.plainBytes
        }

        override fun readBack(): InputStream? = null

        override val checkedByTarget: Boolean get() = true

        override fun commit(name: String, modifiedMs: Long) {
            guarded {
                thumbSealed?.let { s3.put("t/$hex", it) }
                // The entry is in the journal before the object exists: a kill after this leaves a dangling entry, never a lost one.
                index.add(entry.copy(sha256 = CloudKeys.hex(sha.digest()), atMs = now()))
                val upload = uploadId
                if (upload == null) {
                    s3.put(objectName, buf, filled, meta, SigV4.sha256Hex(buf, 0, filled))
                } else {
                    s3.complete(objectName, upload, etags)
                    uploads.remove(objectName, upload)
                }
                closed = true
                val head = s3.head(objectName)
                if (head == null || head.length != total) throw IOException("the stored object is not the length it should be")
                if (index.pendingCount() >= flushEvery) flushQuietly()
            }
        }

        override fun discard() {
            val upload = uploadId
            if (upload != null && !closed) {
                try {
                    s3.abort(objectName, upload)
                    uploads.remove(objectName, upload)
                } catch (_: IOException) {
                    // It stays in the upload list: the next run's preflight aborts it.
                }
            }
            closed = true
        }
    }

    /** A segment that cannot be stored now stays in the journal; only a bucket that cannot be used at all is passed on. */
    private fun flushQuietly() {
        try {
            index.flush()
        } catch (e: IOException) {
            val c = CloudErrors.classify(e)
            if (c is CloudFailure || c is java.io.InterruptedIOException) throw c
        }
    }

    override fun finishRun() {
        try {
            index.flush()
        } catch (_: IOException) {
            // Kept in the journal; the next run's preflight stores it.
        } catch (_: RuntimeException) {
        }
    }

    /** Turns what the bucket or the network said into the engine's failure classes, and ends a run once three requests in a row have kept failing. */
    private inline fun <T> guarded(block: () -> T): T {
        try {
            return block()
        } catch (e: IOException) {
            val c = CloudErrors.classify(e)
            if (c !== e) throw c
            if (CloudErrors.isTransient(e) && s3.failedInARow >= BREAKER) throw CloudUnavailable(CloudWhy.NO_CONNECTION, e)
            throw e
        }
    }

    companion object {
        const val MIN_PART = 8 * 1024 * 1024
        const val MAX_PARTS = 9000
        const val MAX_PART = 64 * 1024 * 1024
        private const val BREAKER = 3
        private const val FOREIGN_UPLOAD_AGE_MS = 24L * 60 * 60 * 1000

        /** `max(8 MiB, ceil(length / 9000))`: stays under every provider's 10,000-part limit. */
        fun partSize(objectLength: Long): Int {
            val need = (objectLength + MAX_PARTS - 1) / MAX_PARTS
            return if (need > MAX_PART) MAX_PART + 1 else maxOf(MIN_PART.toLong(), need).toInt()
        }
    }
}

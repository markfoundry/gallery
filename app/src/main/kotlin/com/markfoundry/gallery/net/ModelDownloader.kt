package com.markfoundry.gallery.net

import com.markfoundry.sealedbucket.net.NetError
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import org.json.JSONObject

/** One file to fetch: where it comes from and exactly what it must be (size and SHA-256, from the catalogue). */
data class RemoteFile(val name: String, val bytes: Long, val sha256: String, val url: String) {
    /** The first characters of the fingerprint, as the consent sheet shows them. */
    val sha256Prefix: String get() = sha256.take(PREFIX)

    private companion object {
        const val PREFIX = 12
    }
}

sealed interface DownloadResult {
    data object Done : DownloadResult
    data class Failed(val failure: DownloadFailure) : DownloadResult
}

/** Why a download stopped. [retryable]: the same download can work later (the work is kept and tried again). */
sealed interface DownloadFailure {
    val retryable: Boolean get() = false

    /** The gateway or the server refused, or the connection broke ([NetError]). */
    data class Net(val error: NetError) : DownloadFailure {
        override val retryable: Boolean get() = error.retryable
    }

    /** The file is not the size the catalogue says. Nothing was kept. */
    data class SizeMismatch(val name: String, val expected: Long, val actual: Long) : DownloadFailure

    /** The file has the right size but not the right SHA-256. It was deleted. */
    data class HashMismatch(val name: String) : DownloadFailure

    data class NoSpace(val needed: Long, val free: Long) : DownloadFailure

    data class Storage(val message: String) : DownloadFailure

    /** The user cancelled: everything partial was deleted. */
    data object Cancelled : DownloadFailure

    /** The work was stopped (a constraint failed, the system stopped it): the part is kept and resumes later. */
    data object Paused : DownloadFailure {
        override val retryable: Boolean get() = true
    }
}

/**
 * Downloads catalogue files through the [ModelGateway] into a folder, safely:
 *  - to `<name>.dl` with `<name>.dl.json` beside it (where it came from and its validators), never to the final name;
 *  - resumed with `Range` and `If-Range` only when the part, its record and the validators all agree (a strong ETag or
 *    Last-Modified); a server that ignores the range, a changed file or a stale part starts again from byte 0;
 *  - checked for size (from the header, while reading, and at the end) and SHA-256, then fsynced and renamed into place;
 *    any mismatch deletes the file, so an unverified file is never at its final name;
 *  - cancelled ([Stop.CANCEL]: everything partial deleted) or paused ([Stop.PAUSE]: part kept) between chunks.
 * It opens no connection itself. Plain java.io, so it is unit tested against a local server.
 */
class ModelDownloader(
    private val gateway: ModelGateway,
    private val freeSpace: (File) -> Long = { it.usableSpace },
    private val chunk: Int = CHUNK,
) {
    enum class Stop { NONE, PAUSE, CANCEL }

    /** Every file of a model that is not in place yet, with one progress across all of them. */
    fun downloadAll(
        modelId: String,
        files: List<RemoteFile>,
        dir: File,
        stop: () -> Stop = { Stop.NONE },
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
    ): DownloadResult {
        val total = files.sumOf { it.bytes }
        val missing = files.filterNot { File(dir, it.name).let { f -> f.isFile && f.length() == it.bytes } }
        val needed = missing.sumOf { it.bytes } + margin(missing.sumOf { it.bytes })
        if (missing.isNotEmpty() && dir.exists()) {
            val have = missing.sumOf { File(dir, it.name + PART).takeIf { p -> p.isFile }?.length() ?: 0L }
            val free = freeSpace(dir)
            if (free < needed - have) return DownloadResult.Failed(DownloadFailure.NoSpace(needed - have, free))
        }
        var base = 0L
        onProgress(base, total)
        for (file in files) {
            val result = downloadFile(modelId, file, dir, stop) { n -> onProgress(base + n, total) }
            if (result is DownloadResult.Failed) return result
            base += file.bytes
            onProgress(base, total)
        }
        return DownloadResult.Done
    }

    /** One file. [onBytes] gets the bytes of this file in place so far (a resumed part counts). */
    fun downloadFile(
        modelId: String,
        file: RemoteFile,
        dir: File,
        stop: () -> Stop = { Stop.NONE },
        onBytes: (Long) -> Unit = {},
    ): DownloadResult {
        if (!safeName(file.name, dir)) return fail(DownloadFailure.Storage("${file.name} is not a valid file name"))
        if (!dir.isDirectory && !dir.mkdirs()) return fail(DownloadFailure.Storage("The model folder could not be made"))
        val dest = File(dir, file.name)
        val part = File(dir, file.name + PART)
        val record = File(dir, file.name + PART_RECORD)
        if (dest.isFile) {
            // In place at the right size is not enough: its SHA-256 must be the pinned one too. Anything else is replaced.
            val ok = dest.length() == file.bytes && try {
                sha256(dest).equals(file.sha256, ignoreCase = true)
            } catch (_: IOException) {
                false
            }
            if (ok) {
                onBytes(file.bytes)
                return DownloadResult.Done
            }
            if (!dest.delete()) return fail(DownloadFailure.Storage("${file.name} is in the way and could not be removed"))
        }
        var restarted = false
        while (true) {
            val offset = resumeOffset(file, part, record)
            val needed = file.bytes - offset + margin(file.bytes - offset)
            val free = freeSpace(dir)
            if (free < needed) return fail(DownloadFailure.NoSpace(needed, free))
            if (stop() == Stop.CANCEL) return cancelled(part, record)
            val step = if (offset == file.bytes) Step.Complete(offset) else transfer(modelId, file, part, record, offset, stop, onBytes)
            when (step) {
                is Step.Failed -> return step.result
                Step.Restart -> {
                    discard(part, record)
                    if (restarted) return fail(DownloadFailure.Net(NetError.HttpStatus(RANGE_NOT_SATISFIABLE)))
                    restarted = true
                }
                is Step.Complete -> {
                    val verdict = verify(file, part, record, dest)
                    // A part from an earlier run that no longer matches (the file changed on the server) is replaced once.
                    if (verdict is DownloadResult.Failed && step.resumedFrom > 0 && !restarted) {
                        restarted = true
                        continue
                    }
                    return verdict
                }
            }
        }
    }

    private sealed interface Step {
        data class Complete(val resumedFrom: Long) : Step
        data object Restart : Step
        data class Failed(val result: DownloadResult.Failed) : Step
    }

    private fun transfer(
        modelId: String,
        file: RemoteFile,
        part: File,
        record: File,
        offset: Long,
        stop: () -> Stop,
        onBytes: (Long) -> Unit,
    ): Step {
        val known = PartRecord.read(record)
        val extra = if (offset > 0 && known?.validator != null) mapOf("Range" to "bytes=$offset-", "If-Range" to known.validator!!) else emptyMap()
        val response = try {
            gateway.get(modelId, file.url, extra)
        } catch (e: NetError) {
            return Step.Failed(failAfter(DownloadFailure.Net(e), part, record))
        }
        response.use { r ->
            val start: Long
            when (r.code) {
                200 -> {
                    // Whole file: the first request, or a server that ignored the range or whose file changed.
                    val declared = r.header("Content-Length")?.trim()?.toLongOrNull()
                    if (declared != null && declared != file.bytes) {
                        discard(part, record)
                        return Step.Failed(fail(DownloadFailure.SizeMismatch(file.name, file.bytes, declared)))
                    }
                    PartRecord(file.url, r.header("ETag"), r.header("Last-Modified")).write(record)
                    start = 0
                }
                206 -> {
                    val range = ContentRange.parse(r.header("Content-Range"))
                        ?: return Step.Failed(failAfter(DownloadFailure.Net(NetError.BadAnswer("Content-Range")), part, record))
                    if (range.first != offset || (range.total != null && range.total != file.bytes)) {
                        // Not the bytes that were asked for: do not append them to the part.
                        return Step.Restart
                    }
                    if (known != null && (r.header("ETag") != null || r.header("Last-Modified") != null)) {
                        PartRecord(file.url, r.header("ETag") ?: known.etag, r.header("Last-Modified") ?: known.lastModified).write(record)
                    }
                    start = offset
                }
                RANGE_NOT_SATISFIABLE -> return if (offset > 0) Step.Restart else Step.Failed(fail(DownloadFailure.Net(NetError.HttpStatus(r.code))))
                else -> return Step.Failed(failAfter(DownloadFailure.Net(NetError.HttpStatus(r.code)), part, record))
            }
            val body = r.body ?: return Step.Failed(failAfter(DownloadFailure.Net(NetError.HttpStatus(r.code)), part, record))
            return copy(file, body, part, record, start, stop, onBytes)
        }
    }

    private fun copy(
        file: RemoteFile,
        body: java.io.InputStream,
        part: File,
        record: File,
        start: Long,
        stop: () -> Stop,
        onBytes: (Long) -> Unit,
    ): Step {
        var n = start
        onBytes(n)
        try {
            FileOutputStream(part, start > 0).use { out ->
                val buf = ByteArray(chunk)
                while (true) {
                    when (stop()) {
                        Stop.CANCEL -> return Step.Failed(cancelled(part, record))
                        Stop.PAUSE -> return Step.Failed(DownloadResult.Failed(DownloadFailure.Paused))
                        Stop.NONE -> Unit
                    }
                    val read = try {
                        body.read(buf)
                    } catch (e: IOException) {
                        return Step.Failed(fail(DownloadFailure.Net(NetError.Unreachable(e))))
                    }
                    if (read < 0) break
                    if (n + read > file.bytes) {
                        discard(part, record)
                        return Step.Failed(fail(DownloadFailure.SizeMismatch(file.name, file.bytes, n + read)))
                    }
                    out.write(buf, 0, read)
                    n += read
                    onBytes(n)
                }
                out.flush()
                out.fd.sync()
            }
        } catch (e: IOException) {
            return Step.Failed(fail(DownloadFailure.Storage("The file could not be written: ${e.message ?: "storage error"}")))
        }
        if (n < file.bytes) {
            // Ended early, or a body shorter than the catalogue says: a dropped connection can be resumed, so the part stays.
            return Step.Failed(fail(DownloadFailure.Net(NetError.Unreachable(EOFException("The connection ended after $n of ${file.bytes} bytes")))))
        }
        return Step.Complete(start)
    }

    /** Checks the whole part against its size and SHA-256 and moves it into place; deletes it on any mismatch. */
    private fun verify(file: RemoteFile, part: File, record: File, dest: File): DownloadResult {
        if (part.length() != file.bytes) {
            val actual = part.length()
            discard(part, record)
            return fail(DownloadFailure.SizeMismatch(file.name, file.bytes, actual))
        }
        val actual = try {
            sha256(part)
        } catch (e: IOException) {
            return fail(DownloadFailure.Storage("The file could not be read back: ${e.message ?: "storage error"}"))
        }
        if (!actual.equals(file.sha256, ignoreCase = true)) {
            discard(part, record)
            return fail(DownloadFailure.HashMismatch(file.name))
        }
        try {
            Files.move(part.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            return fail(DownloadFailure.Storage("The file could not be put in place: ${e.message ?: "storage error"}"))
        }
        record.delete()
        return DownloadResult.Done
    }

    /** The length of a part that can be resumed, or 0 after deleting one that cannot. */
    private fun resumeOffset(file: RemoteFile, part: File, record: File): Long {
        if (!part.isFile) {
            record.delete()
            return 0
        }
        val known = PartRecord.read(record)
        val length = part.length()
        if (known == null || known.url != file.url || known.validator == null || length !in 1..file.bytes) {
            discard(part, record)
            return 0
        }
        return length
    }

    private fun margin(remaining: Long): Long = maxOf(remaining / MARGIN_DIVISOR, MIN_MARGIN)

    private fun fail(f: DownloadFailure) = DownloadResult.Failed(f)

    /** A failure that leaves the part for a later resume when it can be (a retryable one with a validator), otherwise cleans up. */
    private fun failAfter(f: DownloadFailure, part: File, record: File): DownloadResult.Failed {
        if (!f.retryable) discard(part, record)
        return fail(f)
    }

    private fun cancelled(part: File, record: File): DownloadResult.Failed {
        discard(part, record)
        return fail(DownloadFailure.Cancelled)
    }

    private fun discard(part: File, record: File) {
        part.delete()
        record.delete()
    }

    private fun safeName(name: String, dir: File): Boolean =
        name.isNotEmpty() && '/' !in name && '\\' !in name && name != "." && name != ".." &&
            File(dir, name).canonicalFile.parentFile == dir.canonicalFile

    /** What is known about the server a part came from, enough to ask for the rest of the same file. */
    private class PartRecord(val url: String, val etag: String?, val lastModified: String?) {
        /**
         * A strong ETag, else Last-Modified; a weak ETag cannot be used with `If-Range`. Only a value that can be sent as a
         * header (printable ASCII, not absurdly long) counts: anything else means this part is not resumed.
         */
        val validator: String? get() = etag?.takeIf { !it.startsWith("W/") && sendable(it) } ?: lastModified?.takeIf(::sendable)

        private fun sendable(v: String) = v.isNotEmpty() && v.length <= MAX_VALIDATOR && v.all { it in ' '..'~' }

        fun write(file: File) {
            val json = JSONObject().put("v", 1).put("url", url)
            etag?.let { json.put("etag", it) }
            lastModified?.let { json.put("lastModified", it) }
            try {
                file.writeText(json.toString())
            } catch (_: IOException) {
                // Without a record the part is simply not resumed next time.
            }
        }

        companion object {
            fun read(file: File): PartRecord? = try {
                if (!file.isFile) {
                    null
                } else {
                    val json = JSONObject(file.readText())
                    PartRecord(json.getString("url"), json.optString("etag").ifEmpty { null }, json.optString("lastModified").ifEmpty { null })
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    /** `Content-Range: bytes 100-999/1000`: the first byte and the full size, if the server said it. */
    private class ContentRange(val first: Long, val total: Long?) {
        companion object {
            private val FORM = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""")

            /** Null for anything that is not a well-formed range: not the form, a number too big for a Long, or an end before its start. */
            fun parse(value: String?): ContentRange? {
                val m = value?.let { FORM.matchEntire(it.trim()) } ?: return null
                val first = m.groupValues[1].toLongOrNull() ?: return null
                val last = m.groupValues[2].toLongOrNull() ?: return null
                val totalText = m.groupValues[3]
                val total = if (totalText == "*") null else totalText.toLongOrNull() ?: return null
                if (last < first || (total != null && last >= total)) return null
                return ContentRange(first, total)
            }
        }
    }

    companion object {
        /**
         * What an unfinished download is called: `<name>.dl` and `<name>.dl.json`. Not `.part`, which is what "Choose folder"
         * and "Choose files" use for the copy they are making, so neither can count or delete the other's file.
         */
        const val PART = ".dl"
        const val PART_RECORD = ".dl.json"
        private const val CHUNK = 64 * 1024
        private const val RANGE_NOT_SATISFIABLE = 416
        private const val MAX_VALIDATOR = 256
        private const val MIN_MARGIN = 8L * 1024 * 1024
        private const val MARGIN_DIVISOR = 20

        /** SHA-256 of a whole file, streamed, as lower-case hex. */
        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(CHUNK)
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    digest.update(buf, 0, r)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

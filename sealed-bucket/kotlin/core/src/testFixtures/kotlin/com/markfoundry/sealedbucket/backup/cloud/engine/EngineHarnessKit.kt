package com.markfoundry.sealedbucket.backup.cloud.engine

import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.cloud.BucketDoors
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.Destination
import com.markfoundry.sealedbucket.backup.cloud.FakeDeviceWrap
import com.markfoundry.sealedbucket.backup.cloud.Host
import com.markfoundry.sealedbucket.backup.cloud.SecretWrap
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketRequest
import com.markfoundry.sealedbucket.net.BucketTransport
import com.markfoundry.sealedbucket.net.HttpResponse
import com.markfoundry.sealedbucket.ffi.BackupControlPort
import com.markfoundry.sealedbucket.ffi.BackupProgress
import com.markfoundry.sealedbucket.ffi.BackupResult
import com.markfoundry.sealedbucket.ffi.BackupSource
import com.markfoundry.sealedbucket.ffi.Cancel
import com.markfoundry.sealedbucket.ffi.EngineRepository
import com.markfoundry.sealedbucket.ffi.FileStat
import com.markfoundry.sealedbucket.ffi.PauseKind
import com.markfoundry.sealedbucket.ffi.RunNotesPort
import com.markfoundry.sealedbucket.ffi.SourceReaderPort
import com.markfoundry.sealedbucket.ffi.ThumbnailMakerPort
import com.markfoundry.sealedbucket.ffi.runIdle
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import com.markfoundry.sealedbucket.ffi.Destination as EngineDestination

/**
 * The Rust engine on a device, for a host app's debug harness (docs/RUST_WIRING.md section 7): the first use of the library, a setup and
 * a backup of one file through the package's real ports to [MemoryBucket] (no network), the cost of a callback, and a port that throws.
 * Each probe answers report lines (counts, kinds and times only). Test fixtures: only a debug build holds it.
 */
object EngineHarnessKit {
    const val HOST = "s3.harness.invalid"
    const val BUCKET = "engine-bucket"
    private const val PREFIX = "phone/"
    private const val REGION = "us-east-1"
    private const val TIMED_CALLS = 200

    /** The time of the process's first call into the library (load, checksums, the callback tables), then of a second call. */
    fun firstUse(): List<String> {
        val before = loaded()
        val t0 = System.nanoTime()
        Cancel()
        val first = (System.nanoTime() - t0) / 1e6
        val t1 = System.nanoTime()
        Cancel()
        val second = (System.nanoTime() - t1) / 1e6
        return listOf("first use: %.1f ms (a second call %.3f ms), the library mapped before it: %s".format(first, second, before))
    }

    /** Whether this process has the library mapped already (`/proc/self/maps`, on Linux and Android): "unknown" where there is none. */
    private fun loaded(): String = File("/proc/self/maps").takeIf { it.isFile }?.let { maps -> maps.useLines { lines -> lines.any { "libgcb_ffi" in it }.toString() } } ?: "unknown"

    /** A setup and one run of one file into [dir] (emptied first), then what the bucket holds and the cost of a callback. */
    fun roundtrip(dir: File, log: CoreLog): List<String> {
        val out = ArrayList<String>()
        val bucket = MemoryBucket()
        val calls = AtomicInteger()
        val engine = engine(dir, bucket, log, calls)
        val setup = setUp(engine)
        out += "setup: $setup"
        val photo = ByteArray(100_000) { (it * 31 + 7).toByte() }
        val ledger = MemoryLedger()
        val result = backUp(engine, ledger, photo)
        out += "backup: end ${said(result?.end)}, copied ${result?.copied}, ledger ${ledger.records(TARGET).size}"
        out += "bucket: ${bucket.objects.size} objects (${bucket.objects.keys.map { it.removePrefix(PREFIX).substringBefore('/') }.groupingBy { it }.eachCount()}), ${bucket.served.get()} requests"
        calls.set(0)
        val t0 = System.nanoTime()
        repeat(TIMED_CALLS) { engine.cannotStart() }
        val ns = System.nanoTime() - t0
        out += "callbacks: cannotStart x$TIMED_CALLS %.1f us each, %d callbacks counted (destination, unseal; the secrets read not counted)".format(ns / 1e3 / TIMED_CALLS, calls.get())
        return out
    }

    /** A ledger whose read throws with a path in its text: the run ends with UniFFI's error, without the text; the flag is free; the next run goes. */
    fun throwingPort(dir: File, log: CoreLog): List<String> {
        val out = ArrayList<String>()
        val engine = engine(dir, MemoryBucket(), log, AtomicInteger())
        out += "setup: ${setUp(engine)}"
        val photo = ByteArray(1_000) { it.toByte() }
        val unreadable = object : BackupLedger by MemoryLedger() {
            override fun records(target: String) = throw IllegalStateException("locked: /data/user/0/app/files/keep/cloud-secrets.bin")
        }
        val thrown = runCatching { backUp(engine, unreadable, photo) }.exceptionOrNull()
        val text = thrown?.message.orEmpty()
        out += "throw: ${thrown?.javaClass?.simpleName}, message ${text.length} chars, carries the path ${"/data/user" in text}, the class ${"IllegalStateException" in text}"
        out += "run flag free after it: ${runIdle(0)}"
        val ledger = MemoryLedger()
        val next = backUp(engine, ledger, photo)
        out += "next run: end ${said(next?.end)}, copied ${next?.copied}"
        return out
    }

    private val TARGET = "cloud:$HOST/$BUCKET/$PREFIX"

    /** An answer's name: an object's class name, a data class as it prints. */
    private fun said(x: Any?): String = x?.toString()?.takeUnless { '@' in it } ?: x?.javaClass?.simpleName ?: "none"

    private fun engine(dir: File, bucket: MemoryBucket, log: CoreLog, calls: AtomicInteger): EngineRepository {
        dir.deleteRecursively()
        val wrap = FakeDeviceWrap()
        val counted = object : SecretWrap {
            override fun seal(plain: ByteArray, ad: ByteArray) = wrap.seal(plain, ad)

            override fun open(sealed: ByteArray, ad: ByteArray) = wrap.open(sealed, ad).also { calls.incrementAndGet() }
        }
        val host = Host(File(dir, "keep"), File(dir, "cache"), counted, BucketDoors { _, _ -> null }, BucketConsent { _, _ -> true }, log)
        return EngineHost.repository(host, { bucket }) { Destination(HOST, BUCKET, PREFIX, REGION).also { calls.incrementAndGet() } }
    }

    private fun setUp(engine: EngineRepository): String {
        val form = BucketConsent { host, bucket -> host == HOST && bucket == BUCKET }
        val attempt = EngineHost.setup(engine, form).attempt(EngineDestination(HOST, BUCKET, PREFIX, REGION), "harness-key-id", "harness-application-key")
            ?: return "no door"
        val probe = attempt.probe()
        val keys = attempt.newKeys()
        val created = attempt.create(keys)
        attempt.keep(keys)
        keys.discard()
        return "probe ${said(probe)}, create ${said(created)}, can start ${engine.cannotStart() == null}"
    }

    private fun backUp(engine: EngineRepository, ledger: BackupLedger, bytes: ByteArray): BackupResult? {
        val source = BackupSource("DCIM/Harness/a.jpg", "a.jpg", "DCIM/Harness/", bytes.size.toLong(), 1_700_000_000_000, 1_700_000_000_000, "image/jpeg", 40, 30, "content://media/harness/1", 1, false)
        return engine.backUp(
            thumbnails = EngineHost.thumbnails(object : ThumbnailMakerPort {
                override fun thumbnail(source: BackupSource): ByteArray = byteArrayOf(1, 2, 3, 4)
            }),
            ledger = EngineHost.ledger(ledger, CoreLog.None),
            reader = EngineHost.reader(object : SourceReaderPort {
                override fun read(source: BackupSource, offset: Long, len: Long): ByteArray =
                    bytes.copyOfRange(offset.toInt().coerceAtMost(bytes.size), (offset + len).toInt().coerceAtMost(bytes.size))

                override fun stat(source: BackupSource) = FileStat(bytes.size.toLong(), source.modifiedMs, 1)
            }),
            sources = listOf(source),
            privateFolders = emptyList(),
            link = EngineHost.link { Link.UNMETERED },
            control = EngineHost.control(object : BackupControlPort {
                override fun stop() = false

                override fun hold() = false

                override fun between() = true

                override fun pausedFor(): PauseKind? = null

                override fun progress(progress: BackupProgress) = Unit

                override fun uploadsAllowed() = 4

                override fun urgentPause(): PauseKind? = null

                override fun bigUploadsAllowed() = 4

                override fun listRead(bytes: Long) = Unit
            }),
            notes = EngineHost.notes(object : RunNotesPort {
                override fun planned(files: Int, bytes: Long, uploads: Int) = Unit

                override fun heartbeat(done: Int, total: Int, bytesDone: Long, inFlight: Int) = Unit

                override fun paused(kind: PauseKind?, held: Boolean) = Unit

                override fun uploadsLimit(allowed: Int, usual: Int) = Unit

                override fun fileEnded(mediaId: Long, sizeBytes: Long, seconds: Long, outcome: String) = Unit
            }),
            uploads = 1,
            skipDuplicates = true,
            cancel = Cancel(),
        )
    }

    /**
     * A bucket in memory that answers what the engine asks of S3 for a setup and a small run: the bucket's `HEAD`, `ListObjectsV2` (one
     * page), the open uploads (none), and an object's `PUT` (its MD5 as the ETag), `GET` (whole or one range), `HEAD` and `DELETE`. It
     * opens no connection and checks no signature (the engine's own tests do).
     */
    class MemoryBucket : BucketTransport {
        class Stored(val bytes: ByteArray, val meta: Map<String, String>)

        val objects = ConcurrentHashMap<String, Stored>()
        val served = AtomicInteger()

        override fun send(request: BucketRequest): HttpResponse {
            served.incrementAndGet()
            val path = request.url.substringAfter("://").substringAfter('/').substringBefore('?')
            val query = request.url.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate { decode(it.substringBefore('=')) to decode(it.substringAfter('=', "")) }
            val bucket = path.substringBefore('/')
            val key = decode(path.substringAfter('/', ""))
            if (bucket != BUCKET) return error(404, "NoSuchBucket")
            val headers = request.headers.mapKeys { it.key.lowercase() }
            if (key.isEmpty()) {
                return when {
                    request.method == "HEAD" -> answer(200)
                    request.method == "GET" && query["list-type"] == "2" -> list(query["prefix"].orEmpty())
                    request.method == "GET" && "uploads" in query -> xml("<ListMultipartUploadsResult><Bucket>$BUCKET</Bucket><IsTruncated>false</IsTruncated></ListMultipartUploadsResult>")
                    else -> error(400, "InvalidRequest")
                }
            }
            return when (request.method) {
                "PUT" -> {
                    if ("uploadId" in query) return error(400, "InvalidRequest")
                    val body = ByteArrayOutputStream().also { out -> request.body?.writeTo(out) }.toByteArray()
                    objects[key] = Stored(body, headers.filterKeys { it.startsWith("x-amz-meta-") })
                    answer(200, mapOf("ETag" to etag(body)))
                }
                "DELETE" -> {
                    objects.remove(key)
                    answer(204)
                }
                "HEAD", "GET" -> {
                    val o = objects[key] ?: return if (request.method == "HEAD") answer(404) else error(404, "NoSuchKey")
                    val fields = mapOf("ETag" to etag(o.bytes), "Accept-Ranges" to "bytes") + o.meta
                    val range = headers["range"]?.let { Regex("""bytes=(\d+)-(\d*)""").matchEntire(it) }
                    when {
                        request.method == "HEAD" -> answer(200, fields + ("Content-Length" to o.bytes.size.toString()))
                        range == null -> answer(200, fields, o.bytes)
                        else -> {
                            val from = range.groupValues[1].toInt()
                            if (from >= o.bytes.size) return answer(416, mapOf("Content-Range" to "bytes */${o.bytes.size}"))
                            val to = minOf(o.bytes.size - 1, range.groupValues[2].toIntOrNull() ?: (o.bytes.size - 1))
                            answer(206, fields + ("Content-Range" to "bytes $from-$to/${o.bytes.size}"), o.bytes.copyOfRange(from, to + 1))
                        }
                    }
                }
                else -> error(400, "InvalidRequest")
            }
        }

        override fun cancelAll() = Unit

        private fun list(prefix: String): HttpResponse {
            val keys = objects.keys.filter { it.startsWith(prefix) }.sorted()
            val rows = keys.joinToString("") { "<Contents><Key>${escape(it)}</Key><Size>${objects.getValue(it).bytes.size}</Size></Contents>" }
            return xml("<ListBucketResult><Name>$BUCKET</Name><Prefix>${escape(prefix)}</Prefix><KeyCount>${keys.size}</KeyCount><MaxKeys>1000</MaxKeys><IsTruncated>false</IsTruncated>$rows</ListBucketResult>")
        }

        private fun xml(body: String) = answer(200, mapOf("Content-Type" to "application/xml"), ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>$body").toByteArray())

        private fun answer(code: Int, fields: Map<String, String> = emptyMap(), body: ByteArray? = null): HttpResponse =
            HttpResponse(code, if (body == null) fields else fields + ("Content-Length" to body.size.toString()), body?.let(::ByteArrayInputStream))

        private fun error(code: Int, name: String) = HttpResponse(code, emptyMap(), null, "<Error><Code>$name</Code></Error>".toByteArray())

        private fun etag(b: ByteArray) = "\"" + MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it.toInt() and 0xFF) } + "\""

        private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

        /** Percent-decoding of a path or a query part (UTF-8). */
        private fun decode(s: String): String {
            val out = ByteArrayOutputStream()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '%' && i + 2 < s.length) {
                    out.write(s.substring(i + 1, i + 3).toInt(16))
                    i += 3
                } else {
                    out.write(c.toString().toByteArray())
                    i++
                }
            }
            return out.toString("UTF-8")
        }
    }
}

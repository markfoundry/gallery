package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.net.BucketBody
import com.markfoundry.sealedbucket.net.BucketCall
import com.markfoundry.sealedbucket.net.BucketDoor
import com.markfoundry.sealedbucket.net.HttpResponse
import com.markfoundry.sealedbucket.net.NetError
import com.markfoundry.sealedbucket.net.RequestStopped
import com.markfoundry.sealedbucket.net.SigV4
import java.io.IOException
import java.io.InterruptedIOException
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * What a bucket said when it did not say 2xx: the status and the S3 error code (and message) read from its error text. The
 * exception's own message names the status and code only: nothing the bucket sent back is logged, and no key is in it.
 */
@SealedBucketInternal
class S3Error(val status: Int, val code: String?, val detail: String = "", val serverDateMs: Long? = null) : IOException("the bucket answered $status${code?.let { " $it" } ?: ""}") {
    /** Trying the same request again later can help. */
    val retryable: Boolean get() = status == 408 || status == 429 || status in 500..599 && status != 501 && status != 505
}

/** One object in a listing. [modifiedMs]: the provider's last-modified time, null when the listing gave none that can be read. */
@SealedBucketInternal
class S3Object(val key: String, val size: Long, val modifiedMs: Long? = null)

/**
 * The bucket's own time (spec/CLOUD_DELETE.md section 2.1): the `Date` of the latest answer from it, plus the time since on [elapsedMs], a clock that
 * must keep counting while the device sleeps (on Android `SystemClock.elapsedRealtime`). Null until an answer gave a `Date` that can be read: what needs
 * this clock (a tombstone, a put back, a marker's raise time, the purge) waits, and never takes the phone's in its place.
 */
@SealedBucketInternal
class BucketClock(private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private class Seen(val dateMs: Long, val atElapsed: Long)

    @Volatile private var seen: Seen? = null

    fun saw(dateMs: Long) {
        seen = Seen(dateMs, elapsedMs())
    }

    fun nowMs(): Long? = seen?.let { it.dateMs + (elapsedMs() - it.atElapsed).coerceAtLeast(0) }

    companion object {
        private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        private val FIXDATE = Regex("""[A-Za-z]{3}, (\d{1,2}) ([A-Za-z]{3}) (\d{4}) (\d{2}):(\d{2}):(\d{2}) GMT""")
        private val RFC850 = Regex("""[A-Za-z]{6,9}, (\d{2})-([A-Za-z]{3})-(\d{2}) (\d{2}):(\d{2}):(\d{2}) GMT""")
        private val ASCTIME = Regex("""[A-Za-z]{3} ([A-Za-z]{3}) ([ \d]\d) (\d{2}):(\d{2}):(\d{2}) (\d{4})""")

        private fun at(year: Int, month: String, day: Int, h: Int, m: Int, s: Int): Long? {
            val mon = MONTHS.indexOf(month) + 1
            if (mon == 0) return null
            return try {
                java.time.LocalDateTime.of(year, mon, day, h, m, s).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
            } catch (_: java.time.DateTimeException) {
                null
            }
        }

        /** An HTTP-date (RFC 9110 section 5.6.7: the IMF-fixdate form, and the obsolete RFC 850 and asctime forms) in milliseconds, or null. */
        fun httpDate(text: String): Long? {
            val t = text.trim()
            FIXDATE.matchEntire(t)?.destructured?.let { (d, mon, y, h, m, s) -> return at(y.toInt(), mon, d.toInt(), h.toInt(), m.toInt(), s.toInt()) }
            RFC850.matchEntire(t)?.destructured?.let { (d, mon, yy, h, m, s) ->
                // Two digits: the year of the last hundred that is not more than fifty ahead of now (RFC 9110).
                val now = java.time.Year.now(java.time.ZoneOffset.UTC).value
                var year = now - now % 100 + yy.toInt()
                if (year > now + 50) year -= 100
                return at(year, mon, d.toInt(), h.toInt(), m.toInt(), s.toInt())
            }
            ASCTIME.matchEntire(t)?.destructured?.let { (mon, d, h, m, s, y) -> return at(y.toInt(), mon, d.trim().toInt(), h.toInt(), m.toInt(), s.toInt()) }
            return null
        }
    }
}

/** What a HEAD said: the length, the keyed tag when the provider kept our metadata, and the provider's `ETag` as it came (null: none). */
@SealedBucketInternal
class S3Head(
    val length: Long,
    val tag: String?,
    val etag: String? = null,
    /** `x-amz-storage-class` as it came: a provider leaves it out for its standard class (and one that has no classes sends none). */
    val storageClass: String? = null,
    /** `x-amz-archive-status` or `x-amz-restore` as it came: the object is, or was, in an archive tier that a read cannot reach at once. */
    val archive: String? = null,
    /** `Last-Modified` as the provider gave it (whole seconds), null when it gave none that can be read. */
    val modifiedMs: Long? = null,
) {
    /** In the standard class, or of a provider that names none: a read of it is answered now. Any class named otherwise, or an archive state, is not. */
    val standard: Boolean get() = (storageClass == null || storageClass.trim().equals("STANDARD", ignoreCase = true)) && archive == null
}

@SealedBucketInternal
class S3Upload(val key: String, val uploadId: String, val initiatedMs: Long)

/**
 * The operations a cloud backup needs, over a [BucketDoor] (on the phone the gateway, which holds every rule about who may be reached and what may
 * be sent). Every key given here is relative to the destination's folder [prefix]. A request that fails for a reason that
 * can pass (a dropped connection, 429, 503 and other 5xx) is tried again up to [maxTries] times with back-off (the
 * `Retry-After` header when the bucket gives one, else 1, 2, 4 ... up to 64 seconds); the waiting is done in slices that
 * look at [stop], and a stop ends it with [InterruptedIOException]. One client serves every upload of a run at once (docs/CLOUD_BACKUP.md 13.11):
 * a throttle answer to any of them holds back all of them ([gate]).
 */
@SealedBucketInternal
class S3Client(
    private val gateway: BucketDoor,
    val prefix: String,
    private val stop: () -> Boolean = { false },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val maxTries: Int = 5,
    private val now: () -> Long = System::currentTimeMillis,
    private val log: CoreLog = CoreLog.None,
    /** Told the `Date` of every answer, an error's too. */
    val clock: BucketClock = BucketClock(),
) {
    /** When each name was last written by a plain PUT (a few are kept: a thumbnail's PUT sits between two PUTs of one object). Guarded by itself. */
    private val putAt = LinkedHashMap<String, Long>()

    /** When a 429 or a 503 to any request was answered, until when every request waits. */
    private val gate = ThrottleGate(now)

    /** Set by [halt]: every request ends as a stop does. */
    @Volatile private var halted = false

    /**
     * Ends every request of this client as a Stop does (at its next body slice or wait), until called again with false: the run decided to end
     * (the pacer, the Vault hold, a run-ending answer to another upload) while uploads were in flight. Unlike [cancel] the client works again after.
     */
    fun halt(on: Boolean) {
        halted = on
    }

    private fun stopped() = halted || stop()

    private fun key(name: String) = prefix + name

    /**
     * Closes the connection that is open and refuses every later request, whatever [stop] says: **the client is done with** (the setup was left).
     * A request that was waiting for the bucket ends at once ([InterruptedIOException]) instead of when the bucket answers or the read times out.
     */
    fun cancel() = gateway.cancel()

    /**
     * Sends [call] and returns a 2xx answer (the caller closes it); anything else is thrown as [S3Error] or [NetError]. [verify] looks at a
     * 2xx answer before it is accepted: an [S3Error] from it is treated like an error answer, **inside the same retry loop**, so one bad answer
     * is asked for again (a part, one request) and does not fail the file. A body is **read there too** ([read]): a connection that breaks or goes
     * quiet while it is read is a [NetError.Unreachable] inside the same loop, so it is asked for again and counted, like one that did not answer.
     */
    private fun exec(call: BucketCall, accept404: Boolean = false, urgent: Boolean = false, verify: ((HttpResponse) -> Unit)? = null): HttpResponse {
        var attempt = 0
        var clockFixed = false
        val tries = if (urgent) 1 else maxTries
        while (true) {
            if (!urgent && stopped()) throw InterruptedIOException("stopped")
            // A throttle answer to any request of this client holds every request back (an abort is asked once and without waiting).
            if (!urgent) pause(gate.leftMs())
            attempt++
            var wait = 0L
            // What the log says if this try is not the last (docs/CLOUD_BACKUP.md 13.15): the answer's status, or the class of what broke. Never the address, the key or the answer's text.
            var failure = ""
            // A provider can refuse two quick writes of one name: a second PUT of an object waits until a second has passed since the first.
            val plainPut = call.method == "PUT" && call.query.isEmpty()
            if (plainPut && !urgent) synchronized(putAt) { putAt[call.key ?: ""] }?.let { pause(it + MIN_REPUT_MS - now()) }
            try {
                val r = gateway.send(call)
                r.header("Date")?.let(BucketClock::httpDate)?.let(clock::saw)
                if (plainPut) {
                    val at = now()
                    synchronized(putAt) {
                        putAt.values.removeAll { at - it > MIN_REPUT_MS }
                        putAt[call.key ?: ""] = at
                    }
                }
                val accepted = r.code in 200..299 || (accept404 && r.code == 404)
                val unfit = if (accepted && verify != null && r.code in 200..299) {
                    try {
                        verify(r)
                        null
                    } catch (e: S3Error) {
                        e
                    } catch (e: NetError) {
                        // The body could not be read (the connection broke or went quiet): the same request is asked again, like any dropped one.
                        r.close()
                        throw e
                    }
                } else {
                    null
                }
                if (accepted && unfit == null) {
                    failures.set(0)
                    return r
                }
                val error = unfit ?: errorOf(r)
                r.close()
                // The phone's clock is off: the bucket's own time (its `Date` header, which every answer has, a HEAD's too) is used for the
                // signature from now on, and the request is made once more. The code says so when the provider does; when it only says
                // "forbidden" the Date is compared with the clock the request was signed with.
                val server = error.serverDateMs
                if (!clockFixed && server != null && error.status == 403 && (error.code in SKEW_CODES || Math.abs(server - gateway.nowMs()) > SKEW_LIMIT_MS)) {
                    clockFixed = true
                    gateway.adjustClock(server)
                    attempt--
                    continue
                }
                // A bucket that answers (even with a refusal) is reachable; only a request that kept failing counts against it.
                // (An answer whose checksum is wrong was an answer: it says nothing about the connection.)
                val counts = error.retryable && error.code != CHECKSUM_MISMATCH
                if (!counts) failures.set(0)
                val throttled = error.retryable && (error.status == 429 || error.status == 503)
                val asked = if (error.retryable) maxOf(MIN_REPUT_MS, retryAfterMs(r) ?: backoffMs(attempt)) else 0L
                if (!error.retryable || attempt >= tries) {
                    if (counts) failures.incrementAndGet()
                    // This request gives up, but the bucket's last "slow down" still holds back the others, which would each run into it.
                    if (throttled) gate.hold(asked)
                    log.w("S3Client", "exec: ${call.method} failed for good, status=${error.status}, tries=$attempt")
                    throw error
                }
                failure = "status=${error.status}"
                // The bucket asks for less: every request waits, this one too (and as long as another answer asked, if that is longer).
                wait = if (throttled) maxOf(asked, gate.hold(asked)) else asked
            } catch (e: NetError) {
                if (!e.retryable || attempt >= tries) {
                    if (e.retryable) failures.incrementAndGet()
                    log.w("S3Client", "exec: ${call.method} failed for good, ${classOf(e)}, tries=$attempt")
                    throw e
                }
                failure = classOf(e)
                wait = maxOf(MIN_REPUT_MS, backoffMs(attempt))
            }
            log.w("S3Client", "exec: ${call.method} will be tried again, $failure, retry $attempt of $tries, waiting ${wait / 1000} s")
            pause(wait)
        }
    }

    /**
     * Requests in a row that failed for a reason that can clear up (a dropped connection, a 5xx) after every try; any answer that is not one resets it.
     * "In a row" is across the uploads of a run: an answer to any of them resets it.
     */
    val failedInARow: Int get() = failures.get()

    private val failures = java.util.concurrent.atomic.AtomicInteger()

    private fun errorOf(r: HttpResponse): S3Error {
        val text = String(r.errorBody, Charsets.UTF_8)
        return S3Error(r.code, tag(text, "Code") ?: tag(text, "code"), tag(text, "Message").orEmpty(), r.header("Date")?.let(::dateMs))
    }

    private fun dateMs(text: String): Long? = BucketClock.httpDate(text)

    /**
     * `error=Unreachable cause=SocketTimeoutException`: what broke and the class of what caused it, never its text (that can name the host). The first is
     * a fixed word, not the class's name: a release build renames the app's classes.
     */
    private fun classOf(e: NetError): String = "error=${kindOf(e)}" + (e.cause?.let { " cause=${it.javaClass.simpleName}" } ?: "")

    private fun kindOf(e: NetError): String = when (e) {
        is NetError.ConsentRequired -> "ConsentRequired"
        is NetError.BadUrl -> "BadUrl"
        is NetError.InsecureUrl -> "InsecureUrl"
        is NetError.HostNotAllowed -> "HostNotAllowed"
        is NetError.TooManyRedirects -> "TooManyRedirects"
        is NetError.HttpStatus -> "HttpStatus"
        is NetError.BadRequestHeader -> "BadRequestHeader"
        is NetError.BadAnswer -> "BadAnswer"
        is NetError.Unreachable -> "Unreachable"
        is NetError.CertificateDates -> "CertificateDates"
    }

    private fun retryAfterMs(r: HttpResponse): Long? = r.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it in 0..MAX_WAIT_S }?.let { it * 1000 }

    private fun backoffMs(attempt: Int): Long = (1L shl (attempt - 1).coerceAtMost(6)).coerceAtMost(MAX_WAIT_S) * 1000

    private fun pause(ms: Long) {
        var left = ms
        if (left <= 0) return
        while (left > 0) {
            if (stopped()) throw InterruptedIOException("stopped")
            val slice = minOf(left, SLICE_MS)
            sleep(slice)
            left -= slice
        }
    }

    /** A body written in 64 KiB slices, each after a look at [stop]: a Stop (or the system's time limit) cuts a part off at once. */
    private fun body(bytes: ByteArray, len: Int = bytes.size) = BucketBody(len.toLong()) { out ->
        var at = 0
        while (at < len) {
            if (stopped()) throw RequestStopped()
            val n = minOf(SLICE_BYTES, len - at)
            out.write(bytes, at, n)
            at += n
        }
    }

    // ----------------------------------------------------------------------------------------------------- bucket level

    /**
     * [next]: the token of the page after this one, null when there is none to ask for. [unfinished]: the bucket said more names follow
     * and gave no token for them, so the listing ended before its end; a reader that must know it saw everything checks it.
     */
    class Page @JvmOverloads constructor(val objects: List<S3Object>, val next: String?, val unfinished: Boolean = false)

    /** One page of `ListObjectsV2` under [name] (a path relative to the prefix, such as `o/`). */
    fun list(name: String, maxKeys: Int = 1000, token: String? = null): Page {
        val query = ArrayList<Pair<String, String>>()
        query += "list-type" to "2"
        query += "max-keys" to maxKeys.toString()
        query += "prefix" to key(name)
        if (token != null) query += "continuation-token" to token
        var xml = ""
        exec(BucketCall("GET", null, query), verify = { r -> xml = r.body?.let { text(it) } ?: "" }).use {
            val objects = Regex("<Contents>(.*?)</Contents>", RegexOption.DOT_MATCHES_ALL).findAll(xml).mapNotNull { m ->
                val k = tag(m.groupValues[1], "Key") ?: return@mapNotNull null
                S3Object(unescape(k).removePrefix(prefix), tag(m.groupValues[1], "Size")?.toLongOrNull() ?: 0L, instantMs(tag(m.groupValues[1], "LastModified")))
            }.toList()
            val truncated = tag(xml, "IsTruncated") == "true"
            // An empty token is no token: sent back, it would ask for the first page again.
            val next = if (truncated) tag(xml, "NextContinuationToken")?.let(::unescape)?.takeIf { it.isNotEmpty() } else null
            return Page(objects, next, unfinished = truncated && next == null)
        }
    }

    /** Every object under [name], or a throw: a caller decides from this list what is there and what is not, so it is whole or it is not given. */
    fun listAll(name: String): List<S3Object> {
        val out = ArrayList<S3Object>()
        var token: String? = null
        val tokens = HashSet<String>()
        var pages = 0
        do {
            val page = list(name, 1000, token)
            // More names follow and there is nothing to ask for them with: a short list is never handed out as the whole one.
            if (page.unfinished) throw IOException("the listing ended before its end")
            out += page.objects
            token = page.next
            // A token given before, or pages without end: the listing goes round and has no end to read to.
            if (token != null && (!tokens.add(token) || ++pages >= MAX_LIST_PAGES)) throw IOException("the listing does not end")
        } while (token != null)
        return out
    }

    /** The multipart uploads begun and not finished under [name]. */
    fun listUploads(name: String): List<S3Upload> {
        val out = ArrayList<S3Upload>()
        var keyMarker: String? = null
        var idMarker: String? = null
        do {
            val query = arrayListOf("uploads" to "", "prefix" to key(name))
            keyMarker?.let { query += "key-marker" to it }
            idMarker?.let { query += "upload-id-marker" to it }
            var xml = ""
            exec(BucketCall("GET", null, query), verify = { r -> xml = r.body?.let { text(it) } ?: "" }).use {
                for (m in Regex("<Upload>(.*?)</Upload>", RegexOption.DOT_MATCHES_ALL).findAll(xml)) {
                    val k = tag(m.groupValues[1], "Key") ?: continue
                    val id = tag(m.groupValues[1], "UploadId") ?: continue
                    val at = try {
                        tag(m.groupValues[1], "Initiated")?.let { Instant.parse(it).toEpochMilli() } ?: 0L
                    } catch (_: DateTimeParseException) {
                        0L
                    }
                    out += S3Upload(unescape(k).removePrefix(prefix), id, at)
                }
                val truncated = tag(xml, "IsTruncated") == "true"
                keyMarker = if (truncated) tag(xml, "NextKeyMarker")?.let(::unescape) else null
                idMarker = if (truncated) tag(xml, "NextUploadIdMarker") else null
                if (keyMarker == null) idMarker = null
            }
        } while (keyMarker != null)
        return out
    }

    // ---------------------------------------------------------------------------------------------------------- objects

    /** The length (and our tag) of [name], or null when it is not there. A 404 here means the object, never the bucket. */
    fun head(name: String): S3Head? {
        exec(BucketCall("HEAD", key(name)), accept404 = true).use { r ->
            if (r.code == 404) return null
            return S3Head(
                r.header("Content-Length")?.toLongOrNull() ?: -1L, r.header(TAG_HEADER), r.header("ETag"),
                r.header("x-amz-storage-class"), r.header("x-amz-archive-status") ?: r.header("x-amz-restore"),
                r.header("Last-Modified")?.let(BucketClock::httpDate),
            )
        }
    }

    /** The bytes of [name] (a range of them with [range]), at most [limit] of them; null when it is not there. */
    fun get(name: String, range: LongRange? = null, limit: Int = MAX_OBJECT): ByteArray? {
        val headers = if (range == null) emptyMap() else mapOf("Range" to "bytes=${range.first}-${range.last}")
        var bytes = ByteArray(0)
        exec(BucketCall("GET", key(name), headers = headers), accept404 = true, verify = { r -> bytes = r.body?.let { readCapped(it, limit) } ?: ByteArray(0) }).use { r ->
            if (r.code == 404) {
                // A GET names the bucket in its error text: a missing bucket is not a missing object.
                if (tag(String(r.errorBody, Charsets.UTF_8), "Code") == "NoSuchBucket") throw S3Error(404, "NoSuchBucket")
                return null
            }
            return bytes
        }
    }

    /**
     * `k`, the key object (about a hundred bytes): one over [REPO_FILE_LIMIT] is not a key object of ours, and is refused in its own words
     * ([CloudWhy.BAD_REPOSITORY]) at once, not read as a bucket that could not be reached and tried again.
     */
    fun getKeyObject(): ByteArray? = try {
        get("k", limit = REPO_FILE_LIMIT)
    } catch (e: S3Error) {
        if (e.code == TOO_LARGE) throw CloudUnavailable(CloudWhy.BAD_REPOSITORY, e) else throw e
    }

    /** `repo.json`, the marker (a small JSON): one over [REPO_FILE_LIMIT] is a damaged marker (an empty answer, which parses to nothing), never a failure of the bucket. */
    fun getMarker(): ByteArray? = try {
        get("repo.json", limit = REPO_FILE_LIMIT)
    } catch (e: S3Error) {
        if (e.code == TOO_LARGE) ByteArray(0) else throw e
    }

    /** Writes [bytes] as [name] with `x-amz-meta-*` [meta]. */
    fun put(name: String, bytes: ByteArray, len: Int = bytes.size, meta: Map<String, String> = emptyMap(), sha256: String = SigV4.sha256Hex(bytes, 0, len)) {
        try {
            exec(BucketCall("PUT", key(name), headers = meta + ("Content-Type" to OCTETS), body = body(bytes, len), payloadSha256 = sha256), verify = { r -> checkEtag(r, bytes, len) { head(name)?.length } }).close()
        } catch (e: S3Error) {
            throw whenEveryTryFailedItsEtag(e, len) { head(name)?.length }
        }
    }

    /**
     * A write whose every try came back with an ETag that is not the MD5 of what was sent ([CHECKSUM_MISMATCH] after the last try) is looked at once more: when the object the
     * provider holds is **the right size**, the ETags were never the same twice (the same one twice is a form of its own, [checkEtag]), so this provider's ETag cannot tell a
     * damaged copy from a good one, and every file would fail the same five times, each refused write left as a billed version. That ends the run
     * ([CloudWhy.UNVERIFIABLE_ETAG]) instead. A wrong size is a damaged write of this file alone, as before. Anything else [e] says is passed on.
     */
    private fun whenEveryTryFailedItsEtag(e: S3Error, len: Int, storedLength: () -> Long?): IOException {
        if (e.code != CHECKSUM_MISMATCH) return e
        val stored = try {
            storedLength()
        } catch (x: IOException) {
            if (x is InterruptedIOException || x is CloudFailure) throw x
            null
        }
        return if (stored == len.toLong()) CloudUnavailable(CloudWhy.UNVERIFIABLE_ETAG, e) else e
    }

    /**
     * Nothing here is known to make the provider check `x-amz-content-sha256` (B2 is not confirmed to), so what came back is looked at too: an ETag that is a
     * plain MD5 (32 hex characters) must be the MD5 of what was sent. It is **not compared** when it cannot be an MD5: a bucket whose objects are encrypted
     * with a key of its own (SSE-KMS, SSE-C, dual-layer) gives an ETag that is not the MD5 of the bytes, and so does any provider that
     * uses another form (Backblaze does not document its ETag).
     *
     * **The first ETag of 32 hex characters that is not the MD5 is an error**: the write is asked for again (a flipped bit of the right length looks the
     * same as a provider of another form until it is written twice). Only when **the same bytes are written again and come back with the same ETag again**,
     * and [storedLength] (the object's length from a `HEAD`, a part's size from a listing of the parts: asked **on that second answer**, never on the first) says what the
     * provider holds is as long as what was sent, is it the provider's ETag that is of another form: ETags are then **not compared again for the rest of the run**, and
     * that one length is the only check of a write that is made of the kind. What stays are the checks on what is read back (every object is authenticated when it is read);
     * nothing here claims the signed hash is checked by the provider. A flipped bit that gives the same wrong ETag twice, of the right length, is not told from such a
     * provider. **ETags that are never the same twice** for the same bytes are no form of any provider: after the last try the length is asked once ([whenEveryTryFailedItsEtag]),
     * and a right one ends the run in words of its own.
     */
    private fun checkEtag(r: HttpResponse, bytes: ByteArray, len: Int, storedLength: () -> Long?) {
        if (!etagsComparable) return
        val encrypted = r.header("x-amz-server-side-encryption")?.let { !it.equals("AES256", ignoreCase = true) } == true ||
            r.hasHeaderStartingWith("x-amz-server-side-encryption-customer") || r.header("x-amz-server-side-encryption-aws-kms-key-id") != null
        if (encrypted) return
        val etag = r.header("ETag")?.trim('"', ' ') ?: return
        if (etag.length != 32 || !etag.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return
        val md5 = java.security.MessageDigest.getInstance("MD5").also { it.update(bytes, 0, len) }.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        if (etag.equals(md5, ignoreCase = true)) return
        // What this answer says, to be compared with the next one for the same bytes (by their MD5: uploads at once write other bytes in between).
        val seen = etag.lowercase()
        val again = synchronized(disputed) {
            (disputed.put(md5, seen) == seen).also { if (disputed.size > DISPUTES_KEPT) disputed.remove(disputed.keys.first()) }
        }
        if (again && storedLength() == len.toLong()) {
            etagsComparable = false
            synchronized(disputed) { disputed.clear() }
            // Once, and with nothing of the bucket in it: the run goes on.
            log.w("S3Client", "checkEtag: the same bytes came back twice with the same ETag, which is not their MD5, and the length is right, so ETags are not compared in this run")
            return
        }
        throw S3Error(500, CHECKSUM_MISMATCH)
    }

    /**
     * The last writes whose ETag was not the MD5 of their bytes: the MD5 of what was sent, and the ETag that came back. A second write of the same bytes with the same
     * ETag is what shows the provider's ETag is of another form. Guarded by itself.
     */
    private val disputed = LinkedHashMap<String, String>()

    /** False once the provider's ETag was shown not to be an MD5 of what it stored ([checkEtag]): for the rest of this client's life ETags are not compared. */
    @Volatile var etagsComparable = true
        private set

    /** The size of part [number] of the multipart upload [uploadId] of [name] as the provider holds it, or null when it does not list it. */
    private fun partLength(name: String, uploadId: String, number: Int): Long? {
        var xml = ""
        exec(BucketCall("GET", key(name), listOf("uploadId" to uploadId, "part-number-marker" to (number - 1).toString(), "max-parts" to "1")), verify = { r -> xml = r.body?.let { text(it) } ?: "" }).close()
        val part = Regex("<Part>(.*?)</Part>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1) ?: return null
        return if (tag(part, "PartNumber")?.toIntOrNull() == number) tag(part, "Size")?.toLongOrNull() else null
    }

    /**
     * The first [count] bytes of [name] (`Range: bytes=0-N`), or null when it is not there, is shorter than that, or the answer is not **a `206` whose
     * `Content-Range` says bytes 0 to N**. A server that ignores `Range` answers `200` with the whole object: nothing is read from that (a ranged read
     * that is not honoured is no read, as for [getRanged]), so nothing big is held and the object is left alone.
     */
    fun firstBytes(name: String, count: Int, total: Long? = null): ByteArray? {
        var first = ByteArray(0)
        val call = BucketCall("GET", key(name), headers = mapOf("Range" to "bytes=0-${count - 1}"))
        exec(call, accept404 = true, verify = { r -> if (r.code == 206) first = r.body?.let { readCapped(it, count) } ?: ByteArray(0) }).use { r ->
            if (r.code == 404) {
                if (tag(String(r.errorBody, Charsets.UTF_8), "Code") == "NoSuchBucket") throw S3Error(404, "NoSuchBucket")
                return null
            }
            if (r.code != 206 || !contentRangeStarts(r.header("Content-Range"), count, total)) return null
            return first.takeIf { it.size == count }
        }
    }

    /** One ranged read, `[from, toInclusive]`: the status, the `Content-Range`, the bytes (nothing is read from an answer that is not a 206) and the `ETag`. */
    fun getRanged(name: String, from: Long, toInclusive: Long): RangedAnswer {
        val want = (toInclusive - from + 1).toInt()
        var bytes = ByteArray(0)
        // Nothing is read from an answer that is not a 206 (a server that ignores Range sends the whole object).
        exec(BucketCall("GET", key(name), headers = mapOf("Range" to "bytes=$from-$toInclusive")), verify = { r -> if (r.code == 206) bytes = r.body?.let { readCapped(it, want) } ?: ByteArray(0) }).use { r ->
            return RangedAnswer(r.code, r.header("Content-Range"), if (r.code == 206) bytes else ByteArray(0), r.header("ETag"))
        }
    }

    // ---------------------------------------------------------------------------------------- versions, and the one erase

    /**
     * Every version (data versions and delete markers) of the objects whose name begins with [name], by name, each list in the order the provider gave it;
     * **null when the provider keeps no versions** (it answers that the listing is not implemented). `ListObjectVersions`, page by page.
     */
    fun versions(name: String): Map<String, List<ObjectVersion>>? {
        val out = LinkedHashMap<String, MutableList<ObjectVersion>>()
        var keyMarker: String? = null
        var idMarker: String? = null
        var pages = 0
        do {
            val query = arrayListOf("versions" to "", "prefix" to key(name))
            keyMarker?.let { query += "key-marker" to it }
            idMarker?.let { query += "version-id-marker" to it }
            var xml = ""
            try {
                exec(BucketCall("GET", null, query), verify = { r -> xml = r.body?.let { text(it) } ?: "" }).close()
            } catch (e: S3Error) {
                if (e.status == 501 || e.code == "NotImplemented") return null
                throw e
            }
            for (m in Regex("<(Version|DeleteMarker)>(.*?)</\\1>", RegexOption.DOT_MATCHES_ALL).findAll(xml)) {
                val body = m.groupValues[2]
                val k = tag(body, "Key") ?: continue
                // A version whose time cannot be read is taken as written now: nothing of its id is erased.
                val at = instantMs(tag(body, "LastModified")) ?: Long.MAX_VALUE
                out.getOrPut(unescape(k).removePrefix(prefix)) { ArrayList() } += ObjectVersion(tag(body, "VersionId")?.let(::unescape), at, m.groupValues[1] == "DeleteMarker", tag(body, "IsLatest") == "true")
            }
            val truncated = tag(xml, "IsTruncated") == "true"
            keyMarker = if (truncated) tag(xml, "NextKeyMarker")?.let(::unescape) else null
            idMarker = if (truncated) tag(xml, "NextVersionIdMarker")?.let(::unescape) else null
            // A listing that says more follows and names no place to go on from was not read to its end: nothing can be decided from it.
            if (truncated && keyMarker == null) throw IOException("the version listing ended before its end")
            if (++pages > MAX_VERSION_PAGES) throw IOException("the version listing does not end")
        } while (keyMarker != null)
        return out
    }

    /**
     * **The only request that takes an object out of a bucket**, and the only caller of it is the purge ([BucketPurge]). The name is made here from a kind and
     * an id ([Purge.name]): `o/<64 hex>` or `t/<64 hex>` under the prefix, so the key object, `repo.json`, the index and the share files cannot be named.
     * [versionId]: that version alone, `"null"` included (the version written while the bucket kept none, which only `versionId=null` takes out once
     * it keeps them); null: the name (final on a bucket without versions, a hide on one that keeps them). A `404` is done. False: the key
     * may not (`403`): nothing changed.
     */
    fun erase(kind: ErasableKind, id: String, versionId: String?): Boolean {
        val query = if (versionId == null) emptyList() else listOf("versionId" to versionId)
        return try {
            exec(BucketCall("DELETE", key(Purge.name(kind, id)), query), accept404 = true).close()
            true
        } catch (e: S3Error) {
            if (e.status == 403) false else throw e
        }
    }

    /** Copies the data version [versionId] of an original back to its name (a put back of an item a purge had only hidden): `CopyObject` inside the bucket. */
    fun copyBack(id: String, versionId: String) {
        val name = key(Purge.name(ErasableKind.ORIGINAL, id))
        val source = SigV4.encodePath("/" + gateway.bucket + "/" + name) + "?versionId=" + SigV4.encodeQueryPart(versionId)
        exec(BucketCall("PUT", name, headers = mapOf("x-amz-copy-source" to source))).close()
    }

    /** An ISO instant of a listing (`2026-01-02T03:04:05.000Z`) in milliseconds, or null. */
    private fun instantMs(text: String?): Long? = try {
        text?.trim()?.let { Instant.parse(it).toEpochMilli() }
    } catch (_: DateTimeParseException) {
        null
    }

    // ---------------------------------------------------------------------------------------------------------- multipart

    fun createUpload(name: String, meta: Map<String, String>): String {
        var xml = ""
        exec(BucketCall("POST", key(name), listOf("uploads" to ""), meta + ("Content-Type" to OCTETS)), verify = { r -> xml = r.body?.let { text(it) } ?: "" }).use { r ->
            return tag(xml, "UploadId") ?: throw S3Error(r.code, "NoUploadId")
        }
    }

    /** Uploads one part; returns its ETag. The server checks [sha256] (the real hash) against what arrived. */
    fun uploadPart(name: String, uploadId: String, number: Int, bytes: ByteArray, len: Int, sha256: String): String {
        try {
            exec(BucketCall("PUT", key(name), listOf("partNumber" to number.toString(), "uploadId" to uploadId), mapOf("Content-Type" to OCTETS), body(bytes, len), sha256), verify = { r -> checkEtag(r, bytes, len) { partLength(name, uploadId, number) } }).use { r ->
                return r.header("ETag") ?: throw S3Error(r.code, "NoETag")
            }
        } catch (e: S3Error) {
            throw whenEveryTryFailedItsEtag(e, len) { partLength(name, uploadId, number) }
        }
    }

    /** Completes the upload. S3 may answer 200 and then put an `<Error>` in the body: that is an error too. */
    fun complete(name: String, uploadId: String, parts: List<Pair<Int, String>>) {
        val xml = buildString {
            append("<CompleteMultipartUpload>")
            for ((n, etag) in parts) append("<Part><PartNumber>").append(n).append("</PartNumber><ETag>").append(etag.replace("\"", "&quot;")).append("</ETag></Part>")
            append("</CompleteMultipartUpload>")
        }.toByteArray()
        // A 200 whose body is an <Error> is an error answer: looked at where the body is read, so it is asked for again like any other.
        val call = BucketCall("POST", key(name), listOf("uploadId" to uploadId), mapOf("Content-Type" to "application/xml"), body(xml), SigV4.sha256Hex(xml))
        exec(call, verify = { r ->
            val answer = r.body?.let { text(it) } ?: ""
            if ("<Error>" in answer) throw S3Error(500, tag(answer, "Code") ?: "CompleteFailed", tag(answer, "Message").orEmpty())
        }).close()
    }

    /** Aborts an upload. One that is gone already (404) is fine. */
    fun abort(name: String, uploadId: String) {
        // Asked after a Stop as well, once and without waiting: what cannot be aborted now is aborted by the next run.
        exec(BucketCall("DELETE", key(name), listOf("uploadId" to uploadId)), accept404 = true, urgent = true).close()
    }

    // ------------------------------------------------------------------------------------------------------------ text

    private fun readCapped(input: java.io.InputStream, cap: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > cap) throw S3Error(200, TOO_LARGE)
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun text(input: java.io.InputStream): String = String(readCapped(input, MAX_XML), Charsets.UTF_8)

    companion object {
        const val OCTETS = "application/octet-stream"
        const val TAG_HEADER = "x-amz-meta-gcb-m"
        private const val CHECKSUM_MISMATCH = "ChecksumMismatch"
        private const val TOO_LARGE = "TooLarge"

        /** The most of `k` or `repo.json` that is read: both are a few hundred bytes. */
        const val REPO_FILE_LIMIT = 4096
        /** The codes a bucket gives for a request signed with a time too far from its own. */
        private val SKEW_CODES = setOf("RequestTimeTooSkewed", "RequestExpired")

        /** A clock further than this from the bucket's `Date` is blamed for a plain 403 (S3 itself tolerates 15 minutes). */
        private const val SKEW_LIMIT_MS = 5 * 60_000L
        private const val MAX_WAIT_S = 64L
        private const val SLICE_MS = 200L
        private const val MIN_REPUT_MS = 1000L
        private const val SLICE_BYTES = 64 * 1024
        private const val MAX_XML = 8 * 1024 * 1024
        private const val MAX_VERSION_PAGES = 100_000

        /** The pages one whole listing is read for: ten million names at 1,000 a page, past anything a bucket of ours holds. */
        internal const val MAX_LIST_PAGES = 10_000
        private const val MAX_OBJECT = 64 * 1024 * 1024

        /** Disputed writes remembered at once: more than the uploads that run at once. */
        private const val DISPUTES_KEPT = 16

        fun tag(xml: String, name: String): String? = Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)

        fun unescape(s: String): String = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
    }
}

package com.markfoundry.sealedbucket.net

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * An S3-compatible bucket on 127.0.0.1 for the tests (the app never speaks plain http). Written on a plain `ServerSocket`: the
 * Android unit-test classpath has no `com.sun.net.httpserver`. One request per connection.
 *
 * It **verifies the Signature Version 4 of every request on its own**, from what came over the wire (the raw path and query as
 * sent, the signed headers as received, the real SHA-256 of the body against `x-amz-content-sha256`), so a signer that agrees
 * with itself but not with S3 fails here. **A presigned request** (one that carries `X-Amz-Signature` in its query) is verified the same way from its query
 * (decoded and encoded again by this server's own encoder), and is refused once its `X-Amz-Expires` has passed on [presignClockMs]. Supports path-style PUT, HEAD, GET (with `Range`), DELETE, ListObjectsV2, multipart
 * (create, part, complete, abort, list uploads), keeps `x-amz-meta-*`, and can inject faults: any status with an error code, a
 * dropped connection, a slow answer, a redirect. Every request it saw is in [requests]. It answers requests at once, each on a thread of its own, and
 * counts the most it was answering at one time ([mostAtOnce]).
 */
class FakeS3Server(
    val bucket: String = "photos-test",
    val region: String = "us-west-004",
    private val keyId: String = "KEYID" + "EXAMPLE0001",
    private val secret: String = "secret" + "EXAMPLEKEY0001",
) : AutoCloseable {
    class Seen(
        val method: String,
        val path: String,
        val query: String,
        val headers: Map<String, String>,
        val body: ByteArray,
        val signatureOk: Boolean,
        val problem: String?,
    ) {
        /** The object key (after the bucket) or "" for a bucket-level call. */
        val key: String get() = path.removePrefix("/").substringAfter('/', "")
        fun param(name: String): String? = query.split('&').firstOrNull { it.substringBefore('=') == name }?.substringAfter('=', "")
        fun has(name: String): Boolean = query.split('&').any { it.substringBefore('=') == name }
        override fun toString() = "$method $path${if (query.isEmpty()) "" else "?$query"}"
    }

    /** [etag]: the tag a multipart upload was completed with when it is not the MD5 of [bytes] ([multipartEtagsOfParts]); null: the MD5. */
    class Stored(val bytes: ByteArray, val meta: Map<String, String>, val etag: String? = null)

    class Upload(val key: String, val initiatedMs: Long, val meta: Map<String, String>) {
        val parts = java.util.TreeMap<Int, ByteArray>()

        /** The ETag each part was answered with (a provider's own, whatever its form): the completion must quote them as they came. */
        val etags = java.util.TreeMap<Int, String>()
    }

    sealed interface Fault {
        /** Answer [code] with an S3 error body carrying [errorCode], or [headers] for a redirect. */
        class Status(val code: Int, val errorCode: String? = null, val message: String = "", val headers: Map<String, String> = emptyMap(), val declaredLength: Int? = null) : Fault

        /** Close the connection without an answer. */
        data object Drop : Fault

        /** Wait [ms], then answer normally. */
        class Slow(val ms: Long) : Fault
    }

    private class Rule(val match: (Seen) -> Boolean, var times: Int, val fault: Fault)

    /** How the bucket keeps versions: not at all and it says so (R2), not at all with a version id `null` (S3 without versioning), or every one (B2, S3 with versioning). */
    enum class Versioning { NOT_IMPLEMENTED, OFF, ON }

    /** One version of a name: its bytes (null: a delete marker), and when the bucket took it. */
    class Ver(val id: String, val stored: Stored?, val modifiedMs: Long)

    @Volatile var versioning = Versioning.OFF

    /** With [Versioning.ON]: every version of each name, the oldest first. A name a test put straight into [objects] gets one version when it is first looked at. */
    val history = ConcurrentHashMap<String, MutableList<Ver>>()

    /** When each name was last written, as a listing and a HEAD say it; a name with none answers [modifiedDefaultMs]. */
    val modified = ConcurrentHashMap<String, Long>()

    @Volatile var modifiedDefaultMs = 1_000L

    /** The bucket's clock: what a write is stamped with, and the `Date` of every answer when [answersDate] is on. */
    @Volatile var clockMs: () -> Long = System::currentTimeMillis

    /** Off: no answer carries a `Date` (a provider or proxy that sends none). */
    @Volatile var answersDate = true

    /** A key that may not erase a version (B2 without `deleteFiles`): a `DELETE` with a `versionId` answers 403. */
    @Volatile var canEraseVersions = true

    /** A key that may not delete by name either. */
    @Volatile var canDeleteByName = true

    /** Every version id of a page of `ListObjectVersions`, when set (a listing in pages). */
    @Volatile var versionsPageSize: Int? = null

    private val nextVersion = java.util.concurrent.atomic.AtomicInteger(1)

    /**
     * Names a request wrote while no versions were kept. When versions are kept later (a bucket whose versioning was turned on after its first
     * backups), what was written before is listed as the version `null`, as S3 lists it, and only a `DELETE` with `versionId=null` takes it out:
     * a `DELETE` of the name only puts a delete marker over it.
     */
    private val writtenUnversioned = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** The versions of [key] as they are now, brought in line with what a test did to [objects] directly. */
    @Synchronized
    fun versionsOf(key: String): MutableList<Ver> {
        val list = history.getOrPut(key) { java.util.Collections.synchronizedList(ArrayList()) }
        val now = objects[key]
        val latest = list.lastOrNull()
        if (now == null && latest?.stored != null) list.clear()
        if (now != null && latest?.stored !== now) list += Ver(if (writtenUnversioned.remove(key)) "null" else "v" + nextVersion.getAndIncrement(), now, modified[key] ?: modifiedDefaultMs)
        return list
    }

    /** A write of [key] by a request: what was there is a version first (when versions are kept), then this is the newest one, stamped with the bucket's clock. */
    @Synchronized
    private fun store(key: String, stored: Stored) {
        if (versioning == Versioning.ON) versionsOf(key)
        // What is written now is a version of its own; what is written with no versions kept is the name's one `null` version.
        if (versioning == Versioning.ON) writtenUnversioned.remove(key) else writtenUnversioned.add(key)
        modified[key] = clockMs()
        objects[key] = stored
        if (versioning == Versioning.ON) versionsOf(key)
    }

    val requests = CopyOnWriteArrayList<Seen>()
    val objects = ConcurrentHashMap<String, Stored>()
    val uploads = ConcurrentHashMap<String, Upload>()

    /** When set, a request signed with a time further than this from the real one is refused the way S3 does (`RequestTimeTooSkewed`, 403, with the right time in `Date`). */
    @Volatile var maxSkewMs: Long? = null

    /** The error code a skewed request gets (a provider that only says "forbidden" gives `SignatureDoesNotMatch` or `AccessDenied`; the `Date` header is right in every case). */
    @Volatile var skewCode = "RequestTimeTooSkewed"

    /**
     * When set, a plain PUT or a part answers an ETag that is **not the MD5** of what arrived although it stored the right bytes: a provider whose ETag is
     * of another form (B2 does not document its ETag). The bytes and the length are right.
     */
    @Volatile var wrongEtags = false

    /** The next this many plain PUTs and parts answer an ETag that is not the MD5, then the right one (the same provider, early on). */
    @Volatile var wrongEtagCount = 0

    /** When set, every write answers an ETag of 32 hex characters that is **another one each time** (for the same bytes too) and is the MD5 of nothing: a provider whose ETag cannot tell anything. The bytes are stored right. */
    @Volatile var randomEtags = false
    private var randoms = 0

    /** When set, a `Range` header is ignored and the whole object comes back with `200` (a server that does not honour it). */
    @Volatile var ignoresRange = false

    /** When set, a HEAD or a GET of an object answers no `ETag` (a provider that gives none on reads). */
    @Volatile var readsWithoutEtag = false

    /** When set, a completed multipart upload has S3's own tag: the MD5 of its parts' MD5s, a dash and their count (not the MD5 of the whole). */
    @Volatile var multipartEtagsOfParts = false

    /** A listing that never ends: every page answers as the first one, with the same continuation token. */
    @Volatile var listGoesRound = false

    /**
     * The `Host` a signature is checked with, for a test whose transport sends to this machine a request signed for another name (the Rust
     * engine signs for the destination's, never an address with a port); null: the `Host` received.
     */
    @Volatile var signedHost: String? = null

    /** A server that ignores `max-keys`: every page holds this many entries (more or fewer than asked). */
    @Volatile var listPageSize: Int? = null

    /** A server that ignores `prefix`: every listing names every key of the bucket. */
    @Volatile var listIgnoresPrefix = false

    /** A server that says more names follow and gives no token to ask for them with. */
    @Volatile var listDropsToken = false

    /** A page that says more follow gives an empty token (sent back, it asks for the first page again). */
    @Volatile var listEmptyToken = false

    /** Characters added to every continuation token (a token of kilobytes, sent back in the next request's address). */
    @Volatile var listTokenPadding = 0

    /** A listing of empty pages that never ends, each with a new token. */
    @Volatile var listEmptyForever = false

    /** The size a listing gives for a key, in place of the stored one (a bucket whose listing and objects disagree). */
    @Volatile var listedSize: (String) -> Long? = { null }

    /** When set, a ranged answer starts this many bytes late and says so in its `Content-Range` (a server that answers another range than it was asked for). */
    @Volatile var rangeShift = 0

    /** When set, the total in a `Content-Range` is this many bytes more than the object's length (a ranged answer about another object than the one asked for). */
    @Volatile var contentRangeTotalShift = 0

    /** The total a ranged answer of a key says in its `Content-Range`, in place of the object's length, when not null (a number no `Long` holds, say). */
    @Volatile var contentRangeTotal: (String) -> String? = { null }

    /** When set, a listing of the parts of an upload ignores `part-number-marker` and starts at the first part (a provider that does not honour it). */
    @Volatile var listPartsFromStart = false

    /** When set, a plain PUT or a part **stores something else** (one more byte than was sent) and answers the ETag of that: the length is wrong, the ETag too. */
    @Volatile var storesWrong = false

    /** The next this many plain PUTs and parts store something else (one bad write among good ones), then store what was sent. */
    @Volatile var storesWrongCount = 0

    /**
     * When set, a plain PUT or a part stores the bytes **with one bit flipped, the same length**, and answers the ETag (the MD5) of what it stored: damage on the way
     * that the length cannot show. The ETag is the one an honest provider computes over what it holds, so it is not the MD5 of what was sent.
     */
    @Volatile var flipsBit = false

    /** The next this many plain PUTs and parts flip one bit (see [flipsBit]), then store what was sent. */
    @Volatile var flipsBitCount = 0

    private var flips = 0

    /**
     * A bucket that encrypts with a key of its own (SSE-KMS, SSE-C): every write answers these headers, and an ETag that looks like an MD5
     * and is not one. Which headers is the test's choice (a provider may send only one of them).
     */
    @Volatile var encryptionHeaders: Map<String, String> = emptyMap()

    /**
     * The next this many requests with a body of [DEAF_FROM] bytes or more are read up to the end of their head and no further: the connection
     * stays open and takes nothing more (a path to the bucket that died mid-part). Each is counted in [deafened] and held until [close].
     */
    val deafTo = java.util.concurrent.atomic.AtomicInteger()
    val deafened = java.util.concurrent.atomic.AtomicInteger()

    /** Called for every request as it arrives, before it is answered (a test that needs something to happen "in the middle" of a call). */
    @Volatile var onRequest: ((Seen) -> Unit)? = null

    /** The time a presigned request's expiry is measured against (its own, so a test can move it past a link's end without touching anything else). */
    @Volatile var presignClockMs: () -> Long = System::currentTimeMillis

    /** Time the server reports for an upload's `Initiated`. */
    @Volatile var nowMs: Long = 1_700_000_000_000L
    private val rules = CopyOnWriteArrayList<Rule>()
    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "fake-s3").apply { isDaemon = true } }
    private val nextUpload = java.util.concurrent.atomic.AtomicInteger(1)
    private val answering = java.util.concurrent.atomic.AtomicInteger()

    /**
     * The most requests this server was answering at one time: a request counts from the moment it was read whole until just before its answer is written (a
     * client cannot send its next request before then), so what a test's [onRequest] holds back counts too.
     */
    val mostAtOnce = java.util.concurrent.atomic.AtomicInteger()
    val port: Int get() = socket.localPort
    val credentials: BucketCredentials get() = BucketCredentials(keyId, secret)

    init {
        pool.execute {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                // A small window, so a body that is not read fills it (and the sender's own buffer) long before it is all sent.
                if (deafTo.get() > 0) client.receiveBufferSize = 16 * 1024
                pool.execute { handle(client) }
            }
        }
    }

    /** The next [times] requests that match get [fault] instead of an answer. */
    fun inject(times: Int = 1, fault: Fault, match: (Seen) -> Boolean) {
        rules += Rule(match, times, fault)
    }

    /** Every fault still waiting is forgotten: the bucket answers as it is again. */
    fun clearFaults() = rules.clear()

    /** Called with an object's name right after a request stored it, on the server's thread: what another device does at that moment. */
    @Volatile var onStored: ((String) -> Unit)? = null

    fun requests(method: String, keyStart: String? = null): List<Seen> = requests.filter { it.method == method && (keyStart == null || it.key.startsWith(keyStart)) }

    // ---------------------------------------------------------------------------------------------------------------- wire

    private fun handle(client: Socket) {
        client.use { c ->
            var counted = false
            fun answered() {
                if (counted) answering.decrementAndGet()
                counted = false
            }
            try {
                val seen = read(c.getInputStream()) ?: return
                counted = true
                mostAtOnce.accumulateAndGet(answering.incrementAndGet()) { a, b -> maxOf(a, b) }
                requests += seen
                onRequest?.invoke(seen)
                val rule = synchronized(rules) { rules.firstOrNull { it.times > 0 && it.match(seen) }?.also { it.times-- } }
                when (val f = rule?.fault) {
                    Fault.Drop -> return
                    is Fault.Slow -> {
                        Thread.sleep(f.ms)
                        val reply = answer(seen)
                        answered()
                        write(c, reply, seen.method == "HEAD")
                    }
                    is Fault.Status -> {
                        answered()
                        write(c, fail(f), seen.method == "HEAD")
                    }
                    null -> {
                        val reply = answer(seen)
                        answered()
                        write(c, reply, seen.method == "HEAD")
                    }
                }
            } catch (_: Exception) {
                // The client went away: nothing to do.
            } finally {
                answered()
            }
        }
    }

    private class Reply(val code: Int, val headers: List<Pair<String, String>> = emptyList(), val body: ByteArray = ByteArray(0), val declaredLength: Int? = null)

    private fun fail(f: Fault.Status): Reply {
        val xml = if (f.errorCode == null) ByteArray(0) else "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Error><Code>${f.errorCode}</Code><Message>${f.message}</Message></Error>".toByteArray()
        return Reply(f.code, f.headers.toList(), xml, f.declaredLength)
    }

    private fun error(code: Int, name: String, message: String = name) = fail(Fault.Status(code, name, message))

    private fun read(input: InputStream): Seen? {
        val head = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            head.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) break
            if (head.size() > 64 * 1024) return null
        }
        val lines = head.toString(Charsets.ISO_8859_1.name()).split("\r\n").filter { it.isNotEmpty() }
        val (method, target) = lines.first().split(' ').let { it[0] to it[1] }
        val headers = lines.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val length = headers["content-length"]?.toLong() ?: 0L
        if (length >= DEAF_FROM && deafTo.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) {
            deafened.incrementAndGet()
            // Until close() interrupts this thread: nothing is read, nothing is answered.
            Thread.sleep(Long.MAX_VALUE)
        }
        val body = ByteArray(length.toInt())
        var got = 0
        while (got < body.size) {
            val n = input.read(body, got, body.size - got)
            if (n < 0) return null
            got += n
        }
        val path = target.substringBefore('?')
        val query = if ('?' in target) target.substringAfter('?') else ""
        val problem = verify(method, path, query, headers, body)
        return Seen(method, path, query, headers, body, problem == null, problem)
    }

    private fun write(c: Socket, reply: Reply, head: Boolean = false) {
        // A real server sends no error text with the answer to a HEAD.
        val r = if (head && reply.code >= 400) Reply(reply.code, reply.headers, ByteArray(0), 0) else reply
        val reason = when (r.code) {
            200 -> "OK"
            204 -> "No Content"
            206 -> "Partial Content"
            307 -> "Temporary Redirect"
            403 -> "Forbidden"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            503 -> "Service Unavailable"
            else -> "Status"
        }
        val out = c.getOutputStream()
        val head = StringBuilder("HTTP/1.1 ${r.code} $reason\r\n")
        for ((k, v) in r.headers) head.append(k).append(": ").append(v).append("\r\n")
        if (answersDate && r.headers.none { it.first.equals("Date", ignoreCase = true) }) head.append("Date: ").append(httpDate(clockMs())).append("\r\n")
        head.append("Content-Length: ").append(r.declaredLength ?: r.body.size).append("\r\nConnection: close\r\n\r\n")
        out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        out.write(r.body)
        out.flush()
    }

    // ------------------------------------------------------------------------------------------- signature (independent)

    /** Null when the request is correctly signed with this server's key; otherwise what is wrong. */
    private fun verify(method: String, path: String, query: String, headers: Map<String, String>, body: ByteArray): String? {
        if (query.split('&').any { it.substringBefore('=') == "X-Amz-Signature" }) {
            return if ("authorization" in headers) "only one way of signing is allowed" else verifyPresigned(method, path, query, headers)
        }
        val auth = headers["authorization"] ?: return "no Authorization"
        val m = Regex("""AWS4-HMAC-SHA256 Credential=([^/]+)/(\d{8})/([^/]+)/s3/aws4_request, SignedHeaders=([^,]+), Signature=([0-9a-f]{64})""").matchEntire(auth)
            ?: return "Authorization is not in the SigV4 form"
        val (id, day, reg, signedList, signature) = m.destructured
        if (id != keyId) return "InvalidAccessKeyId"
        if (reg != region) return "wrong region $reg"
        val amzDate = headers["x-amz-date"] ?: return "no x-amz-date"
        if (!amzDate.startsWith(day)) return "date and scope differ"
        val payload = headers["x-amz-content-sha256"] ?: return "no x-amz-content-sha256"
        if (payload == "UNSIGNED-PAYLOAD") return "payload hash not signed"
        if (payload != hex(MessageDigest.getInstance("SHA-256").digest(body))) return "payload hash is not the body's"
        val names = signedList.split(';')
        if (names != names.sorted()) return "signed headers not sorted"
        for (required in listOf("host", "x-amz-content-sha256", "x-amz-date")) if (required !in names) return "$required not signed"
        names.firstOrNull { it !in headers }?.let { return "signed header $it missing" }
        val seen = signedHost?.let { headers + ("host" to it) } ?: headers
        val canonicalHeaders = names.joinToString("") { n -> "$n:${seen.getValue(n).trim().replace(Regex(" +"), " ")}\n" }
        val canonicalQuery = if (query.isEmpty()) "" else query.split('&').map { it.substringBefore('=') to it.substringAfter('=', "") }.sortedWith(compareBy({ it.first }, { it.second })).joinToString("&") { "${it.first}=${it.second}" }
        val canonical = "$method\n$path\n$canonicalQuery\n$canonicalHeaders\n$signedList\n$payload"
        val scope = "$day/$reg/s3/aws4_request"
        val sts = "AWS4-HMAC-SHA256\n$amzDate\n$scope\n${hex(MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray()))}"
        var key = mac(("AWS4$secret").toByteArray(), day)
        key = mac(key, reg)
        key = mac(key, "s3")
        key = mac(key, "aws4_request")
        return if (hex(mac(key, sts)) == signature) null else "SignatureDoesNotMatch"
    }

    /**
     * A presigned request, checked from what came over the wire: the path and the fields of the query (each decoded, then encoded again with this server's own
     * encoder, so a signer whose encoding differs from S3's fails), the signed headers as received, `UNSIGNED-PAYLOAD`, and the life: 1 to 604,800 seconds, and not past
     * `X-Amz-Date` + `X-Amz-Expires` on [presignClockMs].
     */
    private fun verifyPresigned(method: String, path: String, query: String, headers: Map<String, String>): String? {
        val fields = query.split('&').map { decode(it.substringBefore('=')) to decode(it.substringAfter('=', "")) }
        val field = fields.toMap()
        if (fields.size != field.size) return "a field is given twice"
        if (field["X-Amz-Algorithm"] != "AWS4-HMAC-SHA256") return "not AWS4-HMAC-SHA256"
        val scope = Regex("""([^/]+)/(\d{8})/([^/]+)/s3/aws4_request""").matchEntire(field["X-Amz-Credential"] ?: "") ?: return "the scope is not in the SigV4 form"
        val (id, day, reg) = scope.destructured
        if (id != keyId) return "InvalidAccessKeyId"
        if (reg != region) return "wrong region $reg"
        val amzDate = field["X-Amz-Date"] ?: return "no X-Amz-Date"
        if (!amzDate.startsWith(day)) return "date and scope differ"
        val life = field["X-Amz-Expires"]?.takeIf { it.matches(Regex("[0-9]{1,7}")) }?.toLong()
        if (life == null || life !in 1..604_800) return BAD_EXPIRES
        val signature = field["X-Amz-Signature"]?.takeIf { it.matches(Regex("[0-9a-f]{64}")) } ?: return "the signature is not 64 hex characters"
        val names = field["X-Amz-SignedHeaders"]?.split(';') ?: return "no X-Amz-SignedHeaders"
        if (names != names.sorted() || "host" !in names) return "signed headers not sorted or without host"
        names.firstOrNull { it !in headers }?.let { return "signed header $it missing" }
        val canonicalHeaders = names.joinToString("") { n -> "$n:${headers.getValue(n).trim().replace(Regex(" +"), " ")}\n" }
        val canonicalQuery = fields.filter { it.first != "X-Amz-Signature" }.map { awsEncode(it.first) to awsEncode(it.second) }.sortedWith(compareBy({ it.first }, { it.second })).joinToString("&") { "${it.first}=${it.second}" }
        // The path as S3 signs it: each part decoded to the key's own letters and encoded again (a signer that spells a letter its own way fails).
        val canonicalPath = path.split('/').joinToString("/") { awsEncode(decode(it)) }
        val canonical = "$method\n$canonicalPath\n$canonicalQuery\n$canonicalHeaders\n${names.joinToString(";")}\nUNSIGNED-PAYLOAD"
        val sts = "AWS4-HMAC-SHA256\n$amzDate\n$day/$reg/s3/aws4_request\n${hex(MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray()))}"
        var key = mac(("AWS4$secret").toByteArray(), day)
        key = mac(key, reg)
        key = mac(key, "s3")
        key = mac(key, "aws4_request")
        if (hex(mac(key, sts)) != signature) return "SignatureDoesNotMatch"
        val signedAt = runCatching { java.time.LocalDateTime.parse(amzDate, java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }.getOrNull() ?: return "bad X-Amz-Date"
        return if (presignClockMs() > signedAt + life * 1000) EXPIRED else null
    }

    /** RFC 3986 encoding as AWS asks for it, by a route of its own (the JDK's form encoder, mended): every byte but `A-Za-z0-9-._~` is `%XX`. */
    private fun awsEncode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20").replace("*", "%2A").replace("%7E", "~")

    private fun mac(key: ByteArray, data: String): ByteArray = Mac.getInstance("HmacSHA256").also { it.init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data.toByteArray())

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun etag(b: ByteArray) =
        if (encryptionHeaders.isNotEmpty()) "\"" + hex(MessageDigest.getInstance("SHA-256").digest(b)).take(32) + "\"" else "\"" + hex(MessageDigest.getInstance("MD5").digest(b)) + "\""

    private fun writeHeaders(etag: String): List<Pair<String, String>> =
        listOf("ETag" to etag) + encryptionHeaders.toList()

    /** What a write stores: what arrived, except for the bad writes a test asked for (one byte more). */
    @Synchronized
    private fun storedBody(b: ByteArray): ByteArray {
        if (storesWrong) return b + 0
        if (storesWrongCount > 0) {
            storesWrongCount--
            return b + 0
        }
        if (flipsBit || flipsBitCount > 0) {
            if (!flipsBit) flipsBitCount--
            // Another bit each time, so a second write of the same bytes is damaged in another way (and answers another ETag).
            val at = (b.size / 2 + flips++) % maxOf(b.size, 1)
            return b.copyOf().also { if (it.isNotEmpty()) it[at] = (it[at].toInt() xor 1).toByte() }
        }
        return b
    }

    /** What a write answers as its ETag: the right one, except for the bad answers a test asked for. */
    @Synchronized
    private fun answeredEtag(b: ByteArray): String {
        if (randomEtags) return "\"" + hex(MessageDigest.getInstance("SHA-256").digest(b + (randoms++).toString().toByteArray())).take(32) + "\""
        if (wrongEtags) return etag(b + 1)
        if (wrongEtagCount > 0) {
            wrongEtagCount--
            return etag(b + 1)
        }
        return etag(b)
    }

    // ------------------------------------------------------------------------------------------------------- the bucket

    private fun answer(r: Seen): Reply {
        maxSkewMs?.let { limit ->
            val at = r.headers["x-amz-date"]?.let { runCatching { java.time.LocalDateTime.parse(it, java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }.getOrNull() }
            if (at != null && Math.abs(System.currentTimeMillis() - at) > limit) return error(403, skewCode, "The difference between the request time and the current time is too large.")
        }
        r.problem?.let {
            return when (it) {
                "InvalidAccessKeyId" -> error(403, "InvalidAccessKeyId")
                EXPIRED -> error(403, "AccessDenied", "Request has expired")
                BAD_EXPIRES -> error(400, "AuthorizationQueryParametersError", "X-Amz-Expires must be 1 to 604800 seconds")
                else -> error(403, "SignatureDoesNotMatch", it)
            }
        }
        val segments = r.path.removePrefix("/").split('/', limit = 2)
        if (segments[0] != bucket) return error(404, "NoSuchBucket", "The specified bucket does not exist")
        val key = if (segments.size > 1) decode(segments[1]) else ""
        if (key.isEmpty()) return bucketCall(r)
        return objectCall(r, key)
    }

    private fun decode(s: String): String = java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")

    private fun bucketCall(r: Seen): Reply = when {
        r.method == "HEAD" -> Reply(200)
        r.method == "GET" && r.param("list-type") == "2" -> list(r)
        r.method == "GET" && r.has("versions") -> listVersions(r)
        r.method == "GET" && r.has("uploads") -> listUploads(r)
        else -> error(400, "InvalidRequest", "not supported by the fake")
    }

    private fun list(r: Seen): Reply {
        val prefix = decode(r.param("prefix") ?: "")
        val max = r.param("max-keys")?.toInt() ?: 1000
        val sent = r.param("continuation-token")?.let { decode(it) }
        if (listEmptyForever) {
            val next = "page-" + ((sent?.removePrefix("page-")?.toIntOrNull() ?: 0) + 1)
            val empty = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><ListBucketResult><Name>$bucket</Name><KeyCount>0</KeyCount><IsTruncated>true</IsTruncated><NextContinuationToken>$next</NextContinuationToken></ListBucketResult>"
            return Reply(200, listOf("Content-Type" to "application/xml"), empty.toByteArray())
        }
        val after = if (listGoesRound) "" else sent?.substringBefore('~') ?: ""
        val keys = objects.keys.filter { (listIgnoresPrefix || it.startsWith(prefix)) && it > after }.sorted()
        val page = keys.take(listPageSize ?: max)
        val truncated = keys.size > page.size
        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><ListBucketResult><Name>$bucket</Name><Prefix>${escape(prefix)}</Prefix><KeyCount>${page.size}</KeyCount><MaxKeys>$max</MaxKeys><IsTruncated>$truncated</IsTruncated>")
            if (truncated && listEmptyToken) append("<NextContinuationToken></NextContinuationToken>")
            else if (truncated && !listDropsToken) append("<NextContinuationToken>${escape(page.last() + (if (listTokenPadding > 0) "~" + "t".repeat(listTokenPadding) else ""))}</NextContinuationToken>")
            for (k in page) append("<Contents><Key>${escape(k)}</Key><LastModified>${java.time.Instant.ofEpochMilli(modified[k] ?: modifiedDefaultMs)}</LastModified><Size>${listedSize(k) ?: objects.getValue(k).bytes.size}</Size></Contents>")
            append("</ListBucketResult>")
        }
        return Reply(200, listOf("Content-Type" to "application/xml"), xml.toByteArray())
    }

    private fun httpDate(ms: Long): String =
        IMF_FIXDATE.format(java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneOffset.UTC))

    /** `ListObjectVersions`: the newest version of a name first, as S3 lists them. */
    private fun listVersions(r: Seen): Reply {
        if (versioning == Versioning.NOT_IMPLEMENTED) return error(501, "NotImplemented", "ListObjectVersions is not implemented")
        val prefix = decode(r.param("prefix") ?: "")
        val all = ArrayList<Triple<String, Ver, Boolean>>()
        val names = if (versioning == Versioning.ON) (objects.keys + history.keys).toSortedSet() else objects.keys.toSortedSet()
        for (k in names) {
            if (!k.startsWith(prefix)) continue
            if (versioning == Versioning.ON) {
                val list = versionsOf(k).toList()
                for ((i, v) in list.withIndex().reversed()) all += Triple(k, v, i == list.lastIndex)
            } else {
                all += Triple(k, Ver("null", objects.getValue(k), modified[k] ?: modifiedDefaultMs), true)
            }
        }
        val from = r.param("key-marker")?.let { decode(it).toIntOrNull() } ?: 0
        val page = all.drop(from).take(versionsPageSize ?: Int.MAX_VALUE)
        val truncated = from + page.size < all.size
        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><ListVersionsResult><Name>$bucket</Name><Prefix>${escape(prefix)}</Prefix><IsTruncated>$truncated</IsTruncated>")
            if (truncated) append("<NextKeyMarker>${from + page.size}</NextKeyMarker><NextVersionIdMarker>m</NextVersionIdMarker>")
            for ((k, v, latest) in page) {
                val kind = if (v.stored == null) "DeleteMarker" else "Version"
                append("<$kind><Key>${escape(k)}</Key><VersionId>${v.id}</VersionId><IsLatest>$latest</IsLatest><LastModified>${java.time.Instant.ofEpochMilli(v.modifiedMs)}</LastModified></$kind>")
            }
            append("</ListVersionsResult>")
        }
        return Reply(200, listOf("Content-Type" to "application/xml"), xml.toByteArray())
    }

    /** A `DELETE` of an object: one version, or the name (final without versions, a delete marker with them). */
    @Synchronized
    private fun delete(r: Seen, key: String): Reply {
        val versionId = r.param("versionId")?.let { decode(it) }
        if (versionId != null && versioning == Versioning.ON) {
            if (!canEraseVersions) return error(403, "AccessDenied", "this key may not delete a version")
            val list = versionsOf(key)
            list.removeAll { it.id == versionId }
            val latest = list.lastOrNull()?.stored
            if (latest == null) objects.remove(key) else objects[key] = latest
            if (list.isEmpty()) history.remove(key)
            return Reply(204)
        }
        if (!canDeleteByName) return error(403, "AccessDenied", "this key may not delete")
        if (versioning == Versioning.ON) {
            val list = versionsOf(key)
            list += Ver("v" + nextVersion.getAndIncrement(), null, clockMs())
        } else {
            writtenUnversioned.remove(key)
        }
        objects.remove(key)
        return Reply(204)
    }

    /** `CopyObject` inside the bucket, from a version of a name to a name. */
    @Synchronized
    private fun copy(r: Seen, key: String, source: String): Reply {
        val path = decode(source.substringBefore('?')).removePrefix("/")
        if (path.substringBefore('/') != bucket) return error(400, "InvalidRequest", "the source is another bucket")
        val from = path.substringAfter('/')
        val versionId = source.substringAfter("versionId=", "").let { decode(it) }
        val stored = (if (versionId.isEmpty()) objects[from] else versionsOf(from).firstOrNull { it.id == versionId }?.stored) ?: return error(404, "NoSuchVersion")
        val copied = Stored(stored.bytes, stored.meta, stored.etag)
        store(key, copied)
        onStored?.invoke(key)
        return Reply(200, listOf("Content-Type" to "application/xml"), "<?xml version=\"1.0\"?><CopyObjectResult><ETag>${etag(stored.bytes)}</ETag></CopyObjectResult>".toByteArray())
    }

    private fun listUploads(r: Seen): Reply {
        val prefix = decode(r.param("prefix") ?: "")
        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><ListMultipartUploadsResult><Bucket>$bucket</Bucket><IsTruncated>false</IsTruncated>")
            for ((id, u) in uploads.entries.sortedBy { it.key }) {
                if (!u.key.startsWith(prefix)) continue
                append("<Upload><Key>${escape(u.key)}</Key><UploadId>$id</UploadId><Initiated>${java.time.Instant.ofEpochMilli(u.initiatedMs)}</Initiated></Upload>")
            }
            append("</ListMultipartUploadsResult>")
        }
        return Reply(200, listOf("Content-Type" to "application/xml"), xml.toByteArray())
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun metaOf(r: Seen): Map<String, String> = r.headers.filterKeys { it.startsWith("x-amz-meta-") }

    private fun objectCall(r: Seen, key: String): Reply {
        val uploadId = r.param("uploadId")
        return when {
            r.method == "POST" && r.has("uploads") -> {
                val id = "upload-${nextUpload.getAndIncrement()}"
                uploads[id] = Upload(key, nowMs, metaOf(r))
                Reply(200, listOf("Content-Type" to "application/xml"), "<?xml version=\"1.0\"?><InitiateMultipartUploadResult><Bucket>$bucket</Bucket><Key>${escape(key)}</Key><UploadId>$id</UploadId></InitiateMultipartUploadResult>".toByteArray())
            }
            r.method == "PUT" && uploadId != null -> {
                val u = uploads[uploadId] ?: return error(404, "NoSuchUpload")
                val n = r.param("partNumber")?.toIntOrNull() ?: return error(400, "InvalidArgument")
                if (n !in 1..10_000) return error(400, "InvalidArgument", "part number")
                val stored = storedBody(r.body)
                u.parts[n] = stored
                val answered = answeredEtag(stored)
                u.etags[n] = answered
                Reply(200, writeHeaders(answered))
            }
            r.method == "GET" && uploadId != null -> {
                val u = uploads[uploadId] ?: return error(404, "NoSuchUpload")
                val marker = if (listPartsFromStart) 0 else r.param("part-number-marker")?.toIntOrNull() ?: 0
                val max = r.param("max-parts")?.toIntOrNull() ?: 1000
                val xml = buildString {
                    append("<?xml version=\"1.0\"?><ListPartsResult><Bucket>$bucket</Bucket><Key>${escape(key)}</Key><UploadId>$uploadId</UploadId><IsTruncated>false</IsTruncated>")
                    for ((n, bytes) in u.parts.entries.sortedBy { it.key }.filter { it.key > marker }.take(max)) append("<Part><PartNumber>$n</PartNumber><ETag>${etag(bytes)}</ETag><Size>${bytes.size}</Size></Part>")
                    append("</ListPartsResult>")
                }
                Reply(200, listOf("Content-Type" to "application/xml"), xml.toByteArray())
            }
            r.method == "POST" && uploadId != null -> complete(r, key, uploadId)
            r.method == "DELETE" && uploadId != null -> if (uploads.remove(uploadId) != null) Reply(204) else error(404, "NoSuchUpload")
            r.method == "DELETE" -> delete(r, key)
            r.method == "PUT" && r.headers["x-amz-copy-source"] != null -> copy(r, key, r.headers.getValue("x-amz-copy-source"))
            r.method == "PUT" -> {
                val stored = storedBody(r.body)
                val kept = Stored(stored, metaOf(r))
                store(key, kept)
                onStored?.invoke(key)
                Reply(200, writeHeaders(answeredEtag(stored)))
            }
            r.method == "HEAD" || r.method == "GET" -> {
                val o = objects[key] ?: return if (r.method == "HEAD") Reply(404) else error(404, "NoSuchKey")
                val range = if (ignoresRange) null else r.headers["range"]?.let { Regex("""bytes=(\d+)-(\d*)""").matchEntire(it) }
                val meta = o.meta.map { it.key to it.value }
                // A real provider answers a ranged GET with the object's own ETag too.
                val tag = if (readsWithoutEtag) emptyList() else listOf("ETag" to (o.etag ?: etag(o.bytes)))
                if (range == null) {
                    val headers = tag + listOf("Accept-Ranges" to "bytes", "Last-Modified" to httpDate(modified[key] ?: modifiedDefaultMs)) + meta
                    return if (r.method == "HEAD") Reply(200, headers, ByteArray(0), o.bytes.size) else Reply(200, headers, o.bytes)
                }
                val from = range.groupValues[1].toInt() + rangeShift
                val to = minOf(o.bytes.size - 1, (range.groupValues[2].toIntOrNull() ?: (o.bytes.size - 1)) + rangeShift)
                if (from >= o.bytes.size) return Reply(416, listOf("Content-Range" to "bytes */${o.bytes.size}"))
                Reply(206, listOf("Content-Range" to "bytes $from-$to/${contentRangeTotal(key) ?: (o.bytes.size + contentRangeTotalShift)}") + tag + meta, o.bytes.copyOfRange(from, to + 1))
            }
            else -> error(400, "InvalidRequest", "not supported by the fake")
        }
    }

    private fun complete(r: Seen, key: String, uploadId: String): Reply {
        val u = uploads[uploadId] ?: return error(404, "NoSuchUpload")
        val listed = Regex("<Part><PartNumber>(\\d+)</PartNumber><ETag>([^<]*)</ETag></Part>").findAll(String(r.body)).map { it.groupValues[1].toInt() to it.groupValues[2].replace("&quot;", "\"") }.toList()
        if (listed.isEmpty() || listed.map { it.first } != listed.map { it.first }.sorted()) return error(400, "InvalidPartOrder")
        val out = ByteArrayOutputStream()
        for ((i, p) in listed.withIndex()) {
            val bytes = u.parts[p.first] ?: return error(400, "InvalidPart")
            if (p.second != u.etags[p.first]) return error(400, "InvalidPart", "etag")
            if (i < listed.lastIndex && bytes.size < MIN_PART) return error(400, "EntityTooSmall")
            out.write(bytes)
        }
        if (listed.size < 2) return error(400, "InvalidRequest", "a multipart upload has at least two parts (Backblaze)")
        val md5 = MessageDigest.getInstance("MD5")
        val ofParts = if (!multipartEtagsOfParts) null else "\"" + hex(md5.digest(listed.flatMap { md5.digest(u.parts.getValue(it.first)).toList() }.toByteArray())) + "-" + listed.size + "\""
        val kept = Stored(out.toByteArray(), u.meta, ofParts)
        store(key, kept)
        onStored?.invoke(key)
        uploads.remove(uploadId)
        return Reply(200, listOf("Content-Type" to "application/xml"), "<?xml version=\"1.0\"?><CompleteMultipartUploadResult><Key>${escape(key)}</Key><ETag>${ofParts ?: etag(out.toByteArray())}</ETag></CompleteMultipartUploadResult>".toByteArray())
    }

    override fun close() {
        socket.close()
        pool.shutdownNow()
    }

    companion object {
        /** The smallest body [deafTo] counts: a part, never the small requests around it. */
        const val DEAF_FROM = 1L shl 20

        /** A part but the last is at least 5 MB (Backblaze and S3). */
        const val MIN_PART = 5_000_000

        private const val EXPIRED = "the presigned request has expired"
        private const val BAD_EXPIRES = "X-Amz-Expires is not 1 to 604800"
    }
}

/** The day in two digits, as RFC 9110 has it (Java's own RFC 1123 form writes "6 Mar"). */
private val IMF_FIXDATE = java.time.format.DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.ROOT)

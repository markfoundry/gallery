package com.markfoundry.gallery.net

import com.markfoundry.gallery.AppInfo
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Whether the user allowed the share service at [host]. Asked before every request, so withdrawing consent stops the very next one. */
fun interface ShareConsent {
    fun allows(host: String): Boolean
}

/** What the share service answered: the status and at most [ShareGateway.MAX_ANSWER] bytes of its body. Never logged. */
class ShareAnswer(val code: Int, val body: ByteArray)

/**
 * The share service gateway (docs/WEB_SHARING.md section 6, the owner calls): every request to the owner's share service goes through here, and the
 * rules are enforced before a socket is opened. The rules of [BucketGateway]:
 *
 *  1. No consent for this host, no request ([NetError.ConsentRequired]), asked before every request.
 *  2. The address is the saved host and one owner call only: `GET /api/owner/ping`, `PUT` or `DELETE /api/owner/shares/<32 hex>`, `DELETE /api/owner/shares`;
 *     it must pass [SharePolicy] (https, port 443, that exact host, no user name). Nothing else can be asked.
 *  3. Fixed headers: the owner token in `X-Gallery-Owner` (never in an address; read from [token] for each request, so a removed token stops the next one),
 *     `Accept`, `Content-Type` with a body, and a fixed `User-Agent`. No cookie, referer or identifier. `Authorization` is not used (CloudFront may strip it).
 *  4. Any 3xx is an error ([NetError.HttpStatus]), never followed, so the token cannot reach another host.
 *  5. An answer is read up to [MAX_ANSWER] bytes; a longer one is [NetError.BadAnswer]. A body sent is at most [MAX_BODY] bytes (the service's limit).
 *
 * The transport's timeouts hold (20 s to connect, 60 s for a read), and a whole request has [deadlineMs] (30 s): a service that answers a byte a minute
 * cannot hold a screen for days. [cancel] closes what is open and refuses what comes after: a transport is used for one operation only.
 */
class ShareGateway(
    private val policy: SharePolicy,
    private val transport: BucketTransport,
    private val consent: ShareConsent,
    private val token: () -> String?,
    private val deadlineMs: Long = DEADLINE_MS,
) {
    // Set when the deadline closed the connection: the request is then "unreachable", not stopped by the user.
    @Volatile private var expired = false

    val host: String get() = policy.host

    /** Closes the connection that is open and refuses new ones (Stop, Back): a request that waits for a slow service ends at once. */
    fun cancel() = transport.cancelAll()

    /** The answer to [method] [path], with [body] (JSON) for a `PUT`. A 3xx is thrown; any other status is returned for the caller to read. */
    @Throws(NetError::class)
    fun send(method: String, path: String, body: ByteArray? = null): ShareAnswer {
        require(allowed(method, path, body)) { "not an owner call" }
        if (!consent.allows(policy.host)) throw NetError.ConsentRequired(CONSENT_ID)
        val owner = token()?.takeIf { TOKEN.matches(it) } ?: throw NetError.BadRequestHeader(OWNER_HEADER)
        val url = policy.url(path)
        policy.check(url)
        val headers = LinkedHashMap<String, String>()
        headers[OWNER_HEADER] = owner
        headers["Accept"] = JSON
        if (body != null) headers["Content-Type"] = JSON
        headers["User-Agent"] = USER_AGENT
        val deadline = DEADLINES.schedule({
            expired = true
            transport.cancelAll()
        }, deadlineMs, TimeUnit.MILLISECONDS)
        try {
            val response = transport.send(BucketRequest(method, url, headers, body?.let { b -> BucketBody(b.size.toLong()) { it.write(b) } }))
            response.use { r ->
                r.finalUrl = url
                if (r.code in 300..399) throw NetError.HttpStatus(r.code)
                val input = r.body
                val answer = ShareAnswer(r.code, if (input == null) r.errorBody.copyOf(minOf(r.errorBody.size, MAX_ANSWER)) else capped(input))
                // An answer after the deadline is not taken: the JDK may have sent a GET again on a new connection when the deadline closed the first.
                if (!deadline.cancel(false) || expired) throw NetError.Unreachable(SocketTimeoutException("no answer in time"))
                return answer
            }
        } catch (e: IOException) {
            if (expired && e !is NetError.HttpStatus && e !is NetError.BadAnswer) throw NetError.Unreachable(SocketTimeoutException("no answer in time"))
            throw e
        } finally {
            deadline.cancel(false)
        }
    }

    private fun capped(input: java.io.InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        try {
            while (true) {
                val n = input.read(buf)
                // A service that drips its answer is cut off at the deadline, between two reads.
                if (expired) throw NetError.Unreachable(SocketTimeoutException("no answer in time"))
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_ANSWER) throw NetError.BadAnswer("too long")
            }
        } catch (e: NetError) {
            throw e
        } catch (e: RequestStopped) {
            throw e
        } catch (e: IOException) {
            throw NetError.Unreachable(e)
        }
        return out.toByteArray()
    }

    companion object {
        const val USER_AGENT = "${AppInfo.NAME}-share-links"

        /** The longest a whole request may take, from the send to the last byte of the answer. */
        const val DEADLINE_MS = 30_000L

        private val DEADLINES: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "share-deadline").apply { isDaemon = true } }
        const val OWNER_HEADER = "X-Gallery-Owner"
        const val MAX_ANSWER = 4096
        const val MAX_BODY = 256 * 1024
        private const val JSON = "application/json"
        private const val CONSENT_ID = "share"

        /** The owner token as the service takes it: 256 random bits, base64url without padding (43 characters). */
        val TOKEN = Regex("[A-Za-z0-9_-]{43}")

        private val SHARE = Regex("/api/owner/shares/[0-9a-f]{32}")

        /** Exactly the four owner calls of the contract, each with its own method, and a body only for a `PUT`. */
        fun allowed(method: String, path: String, body: ByteArray?): Boolean = when {
            body != null && (method != "PUT" || body.size > MAX_BODY) -> false
            method == "GET" -> path == "/api/owner/ping"
            method == "PUT" -> body != null && SHARE.matches(path)
            method == "DELETE" -> path == "/api/owner/shares" || SHARE.matches(path)
            else -> false
        }
    }
}

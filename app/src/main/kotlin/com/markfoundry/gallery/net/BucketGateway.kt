package com.markfoundry.gallery.net

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Whether the user allowed this host and bucket. Asked before every request, so withdrawing consent stops the very next one. */
fun interface BucketConsent {
    fun allows(host: String, bucket: String): Boolean
}

/** One call to a bucket: bucket level when [key] is null. [payloadSha256] is the hex SHA-256 of the body ([SigV4.EMPTY_SHA256] for none). */
class BucketCall(
    val method: String,
    val key: String?,
    val query: List<Pair<String, String>> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val body: BucketBody? = null,
    val payloadSha256: String = SigV4.EMPTY_SHA256,
)

/**
 * The bucket gateway: every request of a cloud backup goes through here, and here the rules are enforced before a socket is
 * opened. It is not [ModelGateway] (which follows redirects and belongs to the model downloads).
 *
 *  1. No consent for this host and bucket, no request ([NetError.ConsentRequired]).
 *  2. The address is built from the destination's own host and bucket, path style (`host/bucket/key`), and must pass
 *     [BucketPolicy]: https, port 443, that exact host, no user name.
 *  3. The caller may add only `Content-Type`, `Range` and `x-amz-meta-*`. The gateway adds `Authorization`, `x-amz-date`,
 *     `x-amz-content-sha256` and a fixed `User-Agent`. No cookie, referer or identifier can be sent.
 *  4. The request is signed with Signature Version 4 over the real payload hash.
 *  5. Any 3xx answer is an error ([NetError.HttpStatus] with the 3xx code); it is never followed, so the signature cannot reach another host.
 */
class BucketGateway(
    private val policy: BucketPolicy,
    private val transport: BucketTransport,
    private val consent: BucketConsent,
    private val credentials: () -> BucketCredentials,
    private val region: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** How far the phone's clock is from the bucket's, learned from a `RequestTimeTooSkewed` answer: added to the time a request is signed with. */
    @Volatile private var skewMs = 0L

    /** The bucket said what time it is ([serverMs]): requests are signed with that from now on. */
    fun adjustClock(serverMs: Long) {
        skewMs = serverMs - clock()
    }

    /** The time a request is signed with now: the phone's clock plus what a bucket's own time taught it. */
    fun nowMs(): Long = clock() + skewMs

    /** Closes every connection that is open and refuses new ones (Back on the setup page): a request that waits for a slow bucket ends at once. */
    fun cancel() = transport.cancelAll()

    val host: String get() = policy.host
    val bucket: String get() = policy.bucket

    /** The answer to [call]. The caller closes it. A 3xx is thrown, any other status is returned for the caller to read. */
    @Throws(NetError::class)
    fun send(call: BucketCall): HttpResponse {
        if (!consent.allows(policy.host, policy.bucket)) throw NetError.ConsentRequired(CONSENT_ID)
        for (name in call.headers.keys) if (!allowed(name)) throw NetError.BadRequestHeader(name)
        val path = "/" + policy.bucket + (call.key?.let { "/$it" } ?: "")
        val query = SigV4.canonicalQuery(call.query)
        val url = "${policy.scheme}://${policy.hostHeader}${SigV4.encodePath(path)}" + if (query.isEmpty()) "" else "?$query"
        policy.check(url)
        val signed = SigV4.sign(
            credentials(), region, call.method, path, call.query,
            call.headers + ("Host" to policy.hostHeader), call.payloadSha256, STAMP.format(Instant.ofEpochMilli(nowMs())),
        )
        val sent = LinkedHashMap<String, String>()
        sent.putAll(call.headers)
        sent.putAll(signed.headers)
        sent["User-Agent"] = USER_AGENT
        val response = transport.send(BucketRequest(call.method, url, sent, call.body))
        response.finalUrl = url
        if (response.code in 300..399) {
            response.close()
            throw NetError.HttpStatus(response.code)
        }
        return response
    }

    companion object {
        const val USER_AGENT = "Photos-cloud-backup"
        private const val CONSENT_ID = "bucket"
        private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

        /** The headers a caller may add (matched without case). */
        fun allowed(name: String): Boolean {
            val n = name.lowercase()
            return n == "content-type" || n == "range" || n.startsWith("x-amz-meta-")
        }
    }
}

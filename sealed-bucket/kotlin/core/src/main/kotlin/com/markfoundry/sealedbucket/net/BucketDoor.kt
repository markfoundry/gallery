package com.markfoundry.sealedbucket.net

/**
 * The cloud core's only way to a bucket: it builds a [BucketCall], the host sends it (on the phone [BucketGateway], which asks for consent and
 * signs it first). Never follows a redirect.
 */
interface BucketDoor {
    val host: String
    val bucket: String

    /** The answer to [call]. The caller closes it. A 3xx is thrown ([NetError.HttpStatus]), any other status is returned for the caller to read. */
    @Throws(NetError::class)
    fun send(call: BucketCall): HttpResponse

    /** The time a request is signed with now. */
    fun nowMs(): Long

    /** The bucket said what time it is ([serverMs]): requests are signed with that from now on. */
    fun adjustClock(serverMs: Long)

    /** Closes what is open and refuses new requests: a request that waits for a slow bucket ends at once. */
    fun cancel()
}

/** Whether the user allowed this host and bucket. A door must ask it before every request (`BucketGateway` does), so withdrawing consent stops the very next one. */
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

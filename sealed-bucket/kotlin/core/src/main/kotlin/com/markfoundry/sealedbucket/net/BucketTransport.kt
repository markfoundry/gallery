package com.markfoundry.sealedbucket.net

import java.io.InterruptedIOException
import java.io.OutputStream

/** A request body that is written to the connection as it goes, so a large part is never copied: [length] bytes, no more. */
class BucketBody(val length: Long, val writeTo: (OutputStream) -> Unit)

/** One request to a bucket: the method, the full address, the headers to send as they are, and the body if any. */
class BucketRequest(val method: String, val url: String, val headers: Map<String, String>, val body: BucketBody? = null)

/**
 * Sends one request (PUT, POST, GET, HEAD, DELETE) and returns its answer without following redirects. The only
 * implementation that opens a connection is [JdkTransport]; the gateway sees this, so tests can count requests.
 * For an answer that is not 2xx the response carries at most 4 KiB of the error body ([HttpResponse.errorBody]).
 */
interface BucketTransport {
    @Throws(NetError::class)
    fun send(request: BucketRequest): HttpResponse

    /**
     * Closes every connection this transport has open and refuses new ones ([RequestStopped]): the way Back ends a request that is waiting
     * for a slow bucket. A transport with nothing to close does nothing.
     */
    fun cancelAll() {}
}

/**
 * The caller's own Stop ended a request (a Stop press, the system's time limit, Back on the setup page): it is not a broken connection, so it
 * is never turned into [NetError.Unreachable], never counted against the bucket and never tried again. (A read that times out is also an
 * `InterruptedIOException`: that one is a broken connection and stays one.)
 */
class RequestStopped : InterruptedIOException("stopped")

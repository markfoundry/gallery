package com.markfoundry.sealedbucket.net

import java.io.Closeable
import java.io.IOException
import java.io.InputStream

/** One answer: the status, the headers the downloader reads, and the body (only for a 2xx answer). Close it when done. */
class HttpResponse(
    val code: Int,
    private val headers: Map<String, String>,
    val body: InputStream?,
    /** What a bucket said when it did not say 2xx: at most 4 KiB of its error text, to read the error code. Never logged. */
    val errorBody: ByteArray = ByteArray(0),
    private val onClose: () -> Unit = {},
) : Closeable {
    /** The address this answer came from (after redirects); set by the gateway. */
    var finalUrl: String = ""

    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    /** Every header as the transport read it (the first value of each, in its order): the Rust engine's transport port hands all of them on. */
    internal fun fields(): Map<String, String> = headers

    /** Whether the answer has any header whose name starts with [prefix] (matched without case). */
    fun hasHeaderStartingWith(prefix: String): Boolean = headers.keys.any { it.startsWith(prefix, ignoreCase = true) }

    override fun close() {
        try {
            body?.close()
        } catch (_: IOException) {
            // Closing a half-read body can fail; there is nothing left to do with it.
        }
        onClose()
    }
}

/**
 * Sends one GET and returns its answer, without following redirects. The only implementation that opens a connection is
 * [JdkTransport]; the gateway and the downloader see only this, so tests can count requests (zero means no socket).
 */
interface HttpTransport {
    @Throws(NetError::class)
    fun get(url: String, headers: Map<String, String>): HttpResponse
}

package com.markfoundry.sealedbucket.net

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * The one place a connection is opened: `HttpsURLConnection` from the JDK, no OkHttp, no new dependency. One GET per
 * call, no redirect following (the gateway checks each hop), no cache (`useCaches = false`; the JDK then adds a fixed
 * `Cache-Control: no-cache` and `Pragma: no-cache`, Android's own stack adds nothing), and no cookie jar is installed. It sets exactly the
 * headers it is given, so the default user agent (which names the Android version and the phone) is never sent.
 * Cleartext is refused unless [allowCleartext], which only tests and the debug harness pass. [send] is the same for a bucket:
 * any method, a streamed body, no redirects, and only the headers it is handed.
 */
class JdkTransport @TestOnlyNetworkHook internal constructor(private val allowCleartext: Boolean) : HttpTransport, BucketTransport {
    constructor() : this(allowCleartext = false)

    /** The bucket connections that are open, so [cancelAll] can close them (internal: its test adds ones whose disconnect throws). */
    internal val open: MutableSet<HttpURLConnection> = ConcurrentHashMap.newKeySet()
    @Volatile private var cancelled = false

    override fun cancelAll() {
        cancelled = true
        for (c in open.toList()) {
            try {
                c.disconnect()
            } catch (_: RuntimeException) {
                // The JDK's own disconnect can throw (a NullPointerException inside it, seen under load): the rest are still closed, and
                // nothing reaches whoever pressed Stop.
            }
        }
    }

    /**
     * What a bucket request that failed with [e] is to the caller: a stop when [cancelAll] closed the socket under it (the library reports a broken socket, but
     * nothing broke), the clock when the secure connection failed on a certificate's dates (asking again cannot help), and otherwise a connection that broke.
     */
    internal fun failureOf(e: IOException): IOException {
        if (cancelled) return RequestStopped()
        if (certificateDatesWrong(e)) return NetError.CertificateDates(e)
        return NetError.Unreachable(e)
    }

    private fun close(connection: HttpURLConnection) {
        open.remove(connection)
        connection.disconnect()
    }

    override fun get(url: String, headers: Map<String, String>): HttpResponse {
        val address = try {
            URL(url)
        } catch (_: IOException) {
            throw NetError.BadUrl()
        }
        val scheme = address.protocol.lowercase()
        if (scheme != "https" && !(allowCleartext && scheme == "http")) throw NetError.InsecureUrl(scheme)
        val connection = try {
            address.openConnection() as HttpURLConnection
        } catch (e: IOException) {
            throw NetError.Unreachable(e)
        }
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.requestMethod = "GET"
            // Nothing is cached or replayed from a cache: every request is the one the gateway checked.
            connection.useCaches = false
            for ((name, value) in headers) {
                try {
                    connection.setRequestProperty(name, value)
                } catch (_: IllegalArgumentException) {
                    throw NetError.BadRequestHeader(name)
                }
            }
            val code = connection.responseCode
            val answer = LinkedHashMap<String, String>()
            for ((name, values) in connection.headerFields) if (name != null && values.isNotEmpty()) answer.putIfAbsent(name, values.first())
            val body = if (code in 200..299) connection.inputStream else null
            if (body == null) runCatching { connection.errorStream?.close() }
            return HttpResponse(code, answer, body, onClose = { connection.disconnect() })
        } catch (e: NetError) {
            connection.disconnect()
            throw e
        } catch (e: IOException) {
            connection.disconnect()
            throw NetError.Unreachable(e)
        } catch (e: RuntimeException) {
            connection.disconnect()
            throw NetError.Unreachable(e)
        }
    }

    /**
     * One request to a bucket, with any method. A body is streamed to the socket with a fixed length (`setFixedLengthStreamingMode`),
     * so a large part is never held twice and a redirect cannot make the library send it again; headers are exactly the ones given plus
     * `Accept-Encoding: identity`. An answer that is not 2xx carries up to 4 KiB of its error text. The connect timeout is 20 s and the
     * read timeout 60 s: a bucket that goes quiet ends the request instead of holding it for ever.
     */
    override fun send(request: BucketRequest): HttpResponse {
        val address = try {
            URL(request.url)
        } catch (_: IOException) {
            throw NetError.BadUrl()
        }
        val scheme = address.protocol.lowercase()
        if (scheme != "https" && !(allowCleartext && scheme == "http")) throw NetError.InsecureUrl(scheme)
        val connection = try {
            address.openConnection() as HttpURLConnection
        } catch (e: IOException) {
            throw NetError.Unreachable(e)
        }
        open.add(connection)
        try {
            if (cancelled) throw RequestStopped()
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = BUCKET_READ_TIMEOUT_MS
            connection.requestMethod = request.method
            connection.useCaches = false
            for ((name, value) in request.headers) {
                try {
                    connection.setRequestProperty(name, value)
                } catch (_: IllegalArgumentException) {
                    throw NetError.BadRequestHeader(name)
                }
            }
            connection.setRequestProperty("Accept-Encoding", "identity")
            request.body?.let { body ->
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.length)
                connection.outputStream.use { out -> body.writeTo(out) }
            }
            val code = connection.responseCode
            val answer = LinkedHashMap<String, String>()
            for ((name, values) in connection.headerFields) if (name != null && values.isNotEmpty()) answer.putIfAbsent(name, values.first())
            if (code in 200..299) {
                return HttpResponse(code, answer, if (request.method == "HEAD") null else BodyStream(connection.inputStream) { cancelled }, onClose = { close(connection) })
            }
            val error = runCatching { connection.errorStream?.use { readCapped(it) } }.getOrNull() ?: ByteArray(0)
            return HttpResponse(code, answer, null, error, onClose = { close(connection) })
        } catch (e: NetError) {
            close(connection)
            throw e
        } catch (e: RequestStopped) {
            // The caller's Stop (from the body it was writing) or cancelAll: it is the caller's own end, not a connection that broke.
            close(connection)
            throw e
        } catch (e: IOException) {
            close(connection)
            throw failureOf(e)
        } catch (e: RuntimeException) {
            close(connection)
            throw NetError.Unreachable(e)
        }
    }

    /** Up to [ERROR_BODY_CAP] bytes of [input] (InputStream.readNBytes is not on Android 11 and 12). */
    private fun readCapped(input: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (out.size() < ERROR_BODY_CAP) {
            val n = input.read(buf, 0, minOf(buf.size, ERROR_BODY_CAP - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    internal companion object {
        /** A failed secure connection whose cause is a certificate that is not yet valid or has expired (what a clock that is days out makes of every bucket). */
        fun certificateDatesWrong(e: IOException): Boolean {
            if (e !is javax.net.ssl.SSLException) return false
            var cause: Throwable? = e
            var depth = 0
            while (cause != null && depth++ < 8) {
                if (cause is java.security.cert.CertificateExpiredException || cause is java.security.cert.CertificateNotYetValidException) return true
                cause = cause.cause
            }
            return false
        }

        const val CONNECT_TIMEOUT_MS = 20_000
        const val READ_TIMEOUT_MS = 20_000
        const val BUCKET_READ_TIMEOUT_MS = 60_000
        const val ERROR_BODY_CAP = 4096
    }
}

/**
 * The body of a bucket's answer, whose every failure is a broken connection ([NetError.Unreachable], which is tried again). A read that
 * times out is a `SocketTimeoutException`, which is an `InterruptedIOException`: left as it is, the engine would take it for a Stop and end
 * the run as stopped (and silently), when the connection simply went quiet. A read that fails because the transport was cancelled is the
 * caller's own end ([RequestStopped]).
 */
internal class BodyStream(input: InputStream, private val cancelled: () -> Boolean = { false }) : FilterInputStream(input) {
    override fun read(): Int = broken { super.read() }

    override fun read(b: ByteArray, off: Int, len: Int): Int = broken { super.read(b, off, len) }

    override fun skip(n: Long): Long = broken { super.skip(n) }

    private inline fun <T> broken(block: () -> T): T = try {
        block()
    } catch (e: NetError) {
        throw e
    } catch (e: RequestStopped) {
        throw e
    } catch (e: IOException) {
        // The transport was cancelled under this read: the caller's own end, not a connection that broke.
        if (cancelled()) throw RequestStopped()
        throw NetError.Unreachable(e)
    }
}

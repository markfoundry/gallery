package com.markfoundry.sealedbucket.net

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The one place a connection is opened: `HttpsURLConnection` from the JDK, no OkHttp, no new dependency. One GET per
 * call, no redirect following (the gateway checks each hop), no cache (`useCaches = false`; the JDK then adds a fixed
 * `Cache-Control: no-cache` and `Pragma: no-cache`, Android's own stack adds nothing), and no cookie jar is installed. It sets exactly the
 * headers it is given, so the default user agent (which names the Android version and the phone) is never sent.
 * Cleartext is refused unless [allowCleartext], which only tests and the debug harness pass. [send] is the same for a bucket:
 * any method, a streamed body, no redirects, and only the headers it is handed. A body that stops going out for [stallMs] ends that one
 * request as a broken connection (a socket write has no timeout of its own); the transport goes on working.
 */
class JdkTransport @TestOnlyNetworkHook internal constructor(private val allowCleartext: Boolean, private val stallMs: Long = WRITE_STALL_MS) : HttpTransport, BucketTransport {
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
     * read timeout 60 s: a bucket that goes quiet ends the request instead of holding it for ever. So does a body no byte of which goes out
     * for [stallMs] (a path that died mid-part): **that connection only** is closed, the request fails as a connection that broke
     * ([NetError.Unreachable], tried again like any other), and nothing else of the transport changes, unlike [cancelAll].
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
                val watched = Watched(connection)
                val look = watch.scheduleWithFixedDelay({ watched.look(stallMs) }, stallMs / 4 + 1, stallMs / 4 + 1, TimeUnit.MILLISECONDS)
                try {
                    WatchedStream(connection.outputStream, watched).use { out -> body.writeTo(out) }
                } finally {
                    look.cancel(false)
                }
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

        /** How long a request's body may stand still in one write before its connection is closed under it. */
        const val WRITE_STALL_MS = 60_000L

        /** One quiet thread looks at the bodies being written; it ends when none is. */
        private val watch = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "bucket-write-watch").apply { isDaemon = true } }.apply {
            removeOnCancelPolicy = true
            setKeepAliveTime(10, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
        }

        const val CONNECT_TIMEOUT_MS = 20_000
        const val READ_TIMEOUT_MS = 20_000
        const val BUCKET_READ_TIMEOUT_MS = 60_000
        const val ERROR_BODY_CAP = 4096
    }
}

/** One request's body on its way out: since when the write in hand has not returned ([IDLE]: none is in hand). */
internal class Watched(private val connection: HttpURLConnection) {
    @Volatile var since = IDLE
    @Volatile private var closed = false

    /** Closes the connection, once, when the write in hand has stood for [stallMs]: the write then fails, as on a socket that broke. */
    fun look(stallMs: Long) {
        val from = since
        if (closed || from == IDLE || System.nanoTime() - from < TimeUnit.MILLISECONDS.toNanos(stallMs)) return
        closed = true
        try {
            connection.disconnect()
        } catch (_: RuntimeException) {
            // The JDK's own disconnect can throw; the socket is closed all the same or the next look is too late to matter.
        }
    }

    companion object {
        const val IDLE = Long.MIN_VALUE
    }
}

/** The stream a body is written to: each write goes on in pieces of [PIECE], and [watched] knows since when the piece in hand has not returned. */
internal class WatchedStream(private val out: OutputStream, private val watched: Watched) : OutputStream() {
    override fun write(b: Int) = timed { out.write(b) }

    override fun write(b: ByteArray, off: Int, len: Int) {
        var at = off
        while (at < off + len) {
            val n = minOf(PIECE, off + len - at)
            timed { out.write(b, at, n) }
            at += n
        }
    }

    override fun flush() = timed { out.flush() }

    override fun close() = timed { out.close() }

    private inline fun timed(block: () -> Unit) {
        watched.since = System.nanoTime().let { if (it == Watched.IDLE) it + 1 else it }
        try {
            block()
        } finally {
            watched.since = Watched.IDLE
        }
    }

    private companion object {
        /** Small enough that a slow connection that still moves finishes one well inside the stall time. */
        const val PIECE = 16 * 1024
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

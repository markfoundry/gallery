package com.markfoundry.gallery.net

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * A tiny HTTP/1.1 server on 127.0.0.1 for the downloader tests (tests only: the app itself never speaks plain HTTP). It is
 * written on a plain `ServerSocket` because the Android unit-test compile classpath has no `com.sun.net.httpserver`. It
 * serves bodies with `Range` and `If-Range` the way a CDN does, and can redirect, fail, or drop the connection part way
 * through a body. One request per connection (`Connection: close`). Every request it saw is in [requests], headers included.
 */
class FakeModelServer : AutoCloseable {
    class Seen(val method: String, val path: String, val headers: Map<String, String>)

    class Body(
        val bytes: ByteArray,
        val etag: String? = "\"v1\"",
        val lastModified: String? = null,
        val ranges: Boolean = true,
        /** Send only this many bytes of the body, then close the connection: a dropped connection. */
        val cutAfter: Int? = null,
    )

    private class Reply(val code: Int, val headers: List<Pair<String, String>> = emptyList(), val body: ByteArray = ByteArray(0), val cutAfter: Int? = null)

    val requests = CopyOnWriteArrayList<Seen>()
    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "fake-model-server").apply { isDaemon = true } }
    private val routes = HashMap<String, (Seen) -> Reply>()
    val port: Int get() = socket.localPort
    val base: String get() = "http://127.0.0.1:$port"

    init {
        pool.execute {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                pool.execute { handle(client) }
            }
        }
    }

    fun serve(path: String, body: Body) = synchronized(routes) { routes[path] = { req -> reply(req, body) } }

    fun serve(path: String, bytes: ByteArray) = serve(path, Body(bytes))

    fun redirect(path: String, to: String, code: Int = 302) = synchronized(routes) { routes[path] = { Reply(code, listOf("Location" to to)) } }

    /** An answer that ignores the request: [code], these [headers] and [body], whatever was asked. */
    fun answer(path: String, code: Int, headers: List<Pair<String, String>> = emptyList(), body: ByteArray = ByteArray(0)) =
        synchronized(routes) { routes[path] = { Reply(code, headers, body) } }

    fun status(path: String, code: Int) = synchronized(routes) { routes[path] = { Reply(code) } }

    private fun handle(client: Socket) {
        client.use { c ->
            try {
                val req = read(c.getInputStream()) ?: return
                requests += req
                val route = synchronized(routes) { routes[req.path.substringBefore('?')] }
                write(c, route?.invoke(req) ?: Reply(404))
            } catch (_: Exception) {
                // The client went away: nothing to do.
            }
        }
    }

    private fun read(input: InputStream): Seen? {
        val head = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            head.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) break
            if (head.size() > 16 * 1024) return null
        }
        val lines = head.toString(Charsets.ISO_8859_1.name()).split("\r\n").filter { it.isNotEmpty() }
        val (method, target) = lines.first().split(' ').let { it[0] to it[1] }
        val headers = lines.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        return Seen(method, target, headers)
    }

    private fun reply(req: Seen, b: Body): Reply {
        val headers = ArrayList<Pair<String, String>>()
        b.etag?.let { headers += "ETag" to it }
        b.lastModified?.let { headers += "Last-Modified" to it }
        if (b.ranges) headers += "Accept-Ranges" to "bytes"
        val validator = b.etag ?: b.lastModified
        val start = req.headers["range"]?.let { Regex("""bytes=(\d+)-""").find(it)?.groupValues?.get(1)?.toLong() }
        val ifRange = req.headers["if-range"]
        val honour = b.ranges && start != null && (ifRange == null || ifRange == validator)
        if (honour && start!! >= b.bytes.size) return Reply(416, headers + ("Content-Range" to "bytes */${b.bytes.size}"))
        val from = if (honour) start!!.toInt() else 0
        if (honour) headers += "Content-Range" to "bytes $from-${b.bytes.size - 1}/${b.bytes.size}"
        return Reply(if (honour) 206 else 200, headers, b.bytes.copyOfRange(from, b.bytes.size), b.cutAfter)
    }

    private fun write(c: Socket, r: Reply) {
        val reason = when (r.code) {
            200 -> "OK"
            206 -> "Partial Content"
            302 -> "Found"
            404 -> "Not Found"
            else -> "Status"
        }
        val out = c.getOutputStream()
        val head = StringBuilder("HTTP/1.1 ${r.code} $reason\r\n")
        for ((k, v) in r.headers) head.append(k).append(": ").append(v).append("\r\n")
        head.append("Content-Length: ").append(r.body.size).append("\r\nConnection: close\r\n\r\n")
        out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        out.write(r.body, 0, r.cutAfter?.let { minOf(it, r.body.size) } ?: r.body.size)
        out.flush()
        // Closing before the declared length is a dropped connection: the client sees an early end.
    }

    override fun close() {
        socket.close()
        pool.shutdownNow()
    }
}

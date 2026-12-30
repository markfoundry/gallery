package com.markfoundry.sealedbucket.net

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/**
 * The owner function of the share service (docs/WEB_SHARING.md section 6, API version 2) on 127.0.0.1, for the tests: the app never speaks plain http.
 * Written on a plain `ServerSocket` (the Android unit-test classpath has no `com.sun.net.httpserver`), one request per connection. It answers as
 * `web/service/src/owner-routes.mjs` does (ping, create with 201 or 409 or 400, cancel and cancel all with 204, 401 for a wrong token, 404 for anything
 * else), and **checks every header on its own**: a request with an `Authorization`, cookie, referer or origin header, a wrong user agent, a missing
 * `Accept` or a body without its type is answered 400 and named in [problems]. Faults can be injected ([fault]). The token is built at runtime by the test.
 */
class FakeShareService(private val token: String) : AutoCloseable {
    companion object {
        /** The `User-Agent` the tests give the gateway, and the only one this service takes. */
        const val AGENT = "test-share-links"

        /** An owner value the service takes: 43 base64url characters, made here at runtime (a key-shaped literal trips the secret scanner). */
        fun claim(seed: Int = 1): String = (0 until 43).map { "abcdefXYZ0123456789-_"[(it * 7 + seed) % 21] }.joinToString("")
    }

    class Seen(val method: String, val path: String, val headers: Map<String, String>, val body: ByteArray) {
        override fun toString() = "$method $path"
    }

    class Share(val exp: Long, val keys: List<String>)

    sealed interface Fault {
        class Status(val code: Int, val body: String = "", val headers: List<Pair<String, String>> = emptyList()) : Fault
        data object Drop : Fault
        class Slow(val ms: Long) : Fault
        class Huge(val bytes: Int) : Fault
        /** A 200 whose body never ends (no length, written until the client goes away). */
        data object Endless : Fault
        /** A 200 of [bytes] bytes, one every [everyMs]. */
        class Drip(val bytes: Int, val everyMs: Long) : Fault
    }

    val requests = CopyOnWriteArrayList<Seen>()
    val problems = CopyOnWriteArrayList<String>()
    val shares = ConcurrentHashMap<String, Share>()
    val revoked: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile var revokedBefore = 0
    /** How many of the next PUTs are answered `503 {"error":"retry"}`, as the service does when its clock is at or behind the last cancel-all. */
    @Volatile var retries = 0
    /** When set, the next request is answered by this instead of the routes (once; a [Fault.Drop] until it is cleared). */
    @Volatile var fault: Fault? = null

    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "fake-share-service").apply { isDaemon = true } }
    val port: Int get() = socket.localPort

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

    private class Reply(val code: Int, val body: ByteArray = ByteArray(0), val headers: List<Pair<String, String>> = emptyList())

    private fun handle(client: Socket) {
        client.use { c ->
            try {
                val req = read(c.getInputStream()) ?: return
                requests += req
                // A drop lasts until the test clears it: the JDK sends a GET once more after a connection that closed with no answer.
                val f = fault.also { if (it !is Fault.Drop) fault = null }
                val reply = when (f) {
                    null -> route(req)
                    is Fault.Status -> Reply(f.code, f.body.toByteArray(), f.headers)
                    Fault.Drop -> return
                    is Fault.Slow -> {
                        Thread.sleep(f.ms)
                        route(req)
                    }
                    is Fault.Huge -> Reply(200, ByteArray(f.bytes) { 'a'.code.toByte() })
                    Fault.Endless -> return endless(c)
                    is Fault.Drip -> return drip(c, f)
                }
                write(c, reply)
            } catch (_: Exception) {
                // The client went away: nothing to do.
            }
        }
    }

    private fun json(code: Int, text: String) = Reply(code, text.toByteArray(), listOf("Content-Type" to "application/json; charset=utf-8", "Cache-Control" to "no-store"))

    private fun route(req: Seen): Reply {
        headerProblems(req)?.let {
            problems += "$req: $it"
            return json(400, """{"error":"invalid"}""")
        }
        val share = Regex("/api/owner/shares/([0-9a-f]{32})").matchEntire(req.path)?.groupValues?.get(1)
        val known = req.path == "/api/owner/ping" || req.path == "/api/owner/shares" || share != null
        if (!known) return json(404, """{"error":"not_found"}""")
        if (req.headers["x-gallery-owner"] != token) return json(401, """{"error":"unauthorized"}""")
        return when {
            req.method == "GET" && req.path == "/api/owner/ping" -> json(200, """{"ok":true,"v":2}""")
            req.method == "PUT" && share != null -> create(share, req.body)
            req.method == "DELETE" && share != null -> {
                revoked += share
                Reply(204)
            }
            req.method == "DELETE" && req.path == "/api/owner/shares" -> {
                revokedBefore++
                Reply(204)
            }
            else -> json(404, """{"error":"not_found"}""")
        }
    }

    private fun create(id: String, body: ByteArray): Reply {
        val o = try {
            JSONObject(String(body, Charsets.UTF_8))
        } catch (_: Exception) {
            return json(400, """{"error":"invalid"}""")
        }
        val exp = o.opt("exp") as? Number ?: return json(400, """{"error":"invalid"}""")
        val keys = (o.opt("keys") as? JSONArray)?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: return json(400, """{"error":"invalid"}""")
        val pattern = Regex("s/[0-9a-f]{32}|o/[0-9a-f]{64}|t/[0-9a-f]{64}")
        if (o.length() != 2 || keys.isEmpty() || keys.size > 1001 || keys.any { !pattern.matches(it) } || "s/$id" !in keys || keys.toSet().size != keys.size) {
            return json(400, """{"error":"invalid"}""")
        }
        if (retries > 0) {
            retries--
            return json(503, """{"error":"retry"}""")
        }
        if (shares.putIfAbsent(id, Share(exp.toLong(), keys)) != null) return json(409, """{"error":"exists"}""")
        return json(201, """{"ok":true}""")
    }

    /** What is wrong with the headers of [req] as the app must send them, or null. */
    private fun headerProblems(req: Seen): String? {
        val h = req.headers
        for (bad in listOf("authorization", "cookie", "referer", "origin", "x-requested-with", "x-forwarded-for")) if (bad in h) return "sent $bad"
        if (h["user-agent"] != AGENT) return "user agent ${h["user-agent"]}"
        if (h["accept"] != "application/json") return "accept ${h["accept"]}"
        if (req.body.isNotEmpty() && h["content-type"] != "application/json") return "content type ${h["content-type"]}"
        if (req.body.isEmpty() && "content-type" in h) return "a type without a body"
        return null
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
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        val body = ByteArray(length)
        var at = 0
        while (at < length) {
            val n = input.read(body, at, length - at)
            if (n < 0) return null
            at += n
        }
        return Seen(method, target, headers, body)
    }

    private fun endless(c: Socket) {
        val out = c.getOutputStream()
        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
        val chunk = ByteArray(1024) { 'a'.code.toByte() }
        while (true) out.write(chunk)
    }

    private fun drip(c: Socket, f: Fault.Drip) {
        val out = c.getOutputStream()
        out.write("HTTP/1.1 200 OK\r\nContent-Length: ${f.bytes}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
        out.flush()
        repeat(f.bytes) {
            Thread.sleep(f.everyMs)
            out.write('a'.code)
            out.flush()
        }
    }

    private fun write(c: Socket, r: Reply) {
        val out = c.getOutputStream()
        val head = StringBuilder("HTTP/1.1 ${r.code} Status\r\n")
        for ((k, v) in r.headers) head.append(k).append(": ").append(v).append("\r\n")
        head.append("Content-Length: ").append(r.body.size).append("\r\nConnection: close\r\n\r\n")
        out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        out.write(r.body)
        out.flush()
    }

    override fun close() {
        socket.close()
        pool.shutdownNow()
    }
}

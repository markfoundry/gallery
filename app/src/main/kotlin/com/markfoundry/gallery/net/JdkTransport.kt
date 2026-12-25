package com.markfoundry.gallery.net

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The one place a connection is opened: `HttpsURLConnection` from the JDK, no OkHttp, no new dependency. One GET per
 * call, no redirect following (the gateway checks each hop), no cache (`useCaches = false`; the JDK then adds a fixed
 * `Cache-Control: no-cache` and `Pragma: no-cache`, Android's own stack adds nothing), and no cookie jar is installed. It sets exactly the
 * headers it is given, so the default user agent (which names the Android version and the phone) is never sent.
 * Cleartext is refused unless [allowCleartext], which only tests and the debug harness pass.
 */
class JdkTransport @TestOnlyNetworkHook internal constructor(private val allowCleartext: Boolean) : HttpTransport {
    constructor() : this(allowCleartext = false)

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
            return HttpResponse(code, answer, body) { connection.disconnect() }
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

    private companion object {
        const val CONNECT_TIMEOUT_MS = 20_000
        const val READ_TIMEOUT_MS = 20_000
    }
}

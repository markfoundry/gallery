package com.markfoundry.sealedbucket.net

import java.net.HttpURLConnection

/**
 * A GET as a browser makes it from a presigned address, to the local fake bucket: the address's `https://` is sent as plain http (the signature covers
 * the `Host`, not the scheme), with an optional `Range` and extra headers. Tests only.
 */
object PlainGet {
    class Answer(val code: Int, val contentRange: String?, val body: ByteArray) {
        val error: String get() = if (code >= 400) String(body) else ""
    }

    fun get(url: String, range: String? = null, extra: Map<String, String> = emptyMap()): Answer {
        val c = java.net.URI(url.replaceFirst("https://", "http://")).toURL().openConnection() as HttpURLConnection
        try {
            range?.let { c.setRequestProperty("Range", it) }
            for ((k, v) in extra) c.setRequestProperty(k, v)
            val code = c.responseCode
            val bytes = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            return Answer(code, c.getHeaderField("Content-Range"), bytes)
        } finally {
            c.disconnect()
        }
    }
}

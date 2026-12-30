package com.markfoundry.gallery.cloudlib

import com.markfoundry.gallery.log.Log
import com.markfoundry.sealedbucket.net.BucketRequest
import com.markfoundry.sealedbucket.net.BucketTransport
import com.markfoundry.sealedbucket.net.HttpResponse
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger

/**
 * The integration harness's bucket: the objects a backup would have written, sealed on the phone, held in the app's own files ([root], so a
 * restore goes on after the process was killed), and answered as S3 answers the reads the app makes: `ListObjectsV2`, `GET` (whole or one
 * range, `206` with its `Content-Range`) and `HEAD`. It opens no connection: the gateway hands it each signed request and it answers from the
 * files. Every write is refused (`403`): the cloud library and a restore never write to a bucket, and this one would show it.
 * [slowFile]: a number of milliseconds to wait before each read of an original, to stop or kill a restore part way. [downFile]: while it is
 * there every request fails as an unreachable bucket does (counted), so what still opens came from the phone (docs/CLOUD_BACKUP.md 13.9).
 */
class MemBucket(private val root: File, private val bucket: String, private val slowFile: File, private val downFile: File) : BucketTransport {
    override fun send(request: BucketRequest): HttpResponse {
        val (key, query) = split(request.url)
        val n = served.incrementAndGet()
        if (downFile.isFile) {
            Log.i(TAG, "send: request $n, refused, the bucket is down")
            throw java.io.IOException("the harness bucket is down")
        }
        val kind = when {
            key.isEmpty() && query["list-type"] == "2" -> "list ${query["prefix"].orEmpty()}"
            key.startsWith("o/") -> "original" + if (request.headers.keys.any { it.equals("Range", true) }) " range" else ""
            key.startsWith("t/") -> "thumbnail"
            key.startsWith("x/") -> "segment"
            else -> key
        }
        Log.i(TAG, "send: request $n, ${request.method} $kind")
        return when (request.method) {
            "GET" -> if (key.isEmpty()) list(query) else get(key, request.headers.entries.firstOrNull { it.key.equals("Range", true) }?.value)
            "HEAD" -> head(key)
            else -> error(403, "AccessDenied")
        }
    }

    private fun file(key: String): File? = File(root, key).takeIf { it.isFile && it.canonicalPath.startsWith(root.canonicalPath + File.separator) }

    private fun list(query: Map<String, String>): HttpResponse {
        val prefix = query["prefix"].orEmpty()
        val max = query["max-keys"]?.toIntOrNull()?.coerceIn(1, 1000) ?: 1000
        val after = query["continuation-token"]
        val keys = root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).invariantSeparatorsPath }.filter { it.startsWith(prefix) }.sorted()
            .filter { after == null || it > after }.toList()
        val page = keys.take(max)
        val xml = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?><ListBucketResult><Name>").append(bucket).append("</Name>")
        xml.append("<IsTruncated>").append(keys.size > max).append("</IsTruncated>")
        if (keys.size > max) xml.append("<NextContinuationToken>").append(escape(page.last())).append("</NextContinuationToken>")
        for (k in page) xml.append("<Contents><Key>").append(escape(k)).append("</Key><Size>").append(File(root, k).length()).append("</Size></Contents>")
        xml.append("</ListBucketResult>")
        val body = xml.toString().toByteArray(Charsets.UTF_8)
        return HttpResponse(200, mapOf("Content-Type" to "application/xml", "Content-Length" to body.size.toString()), ByteArrayInputStream(body))
    }

    private fun head(key: String): HttpResponse {
        val f = file(key) ?: return error(404, "NoSuchKey")
        return HttpResponse(200, mapOf("Content-Length" to f.length().toString()), ByteArrayInputStream(ByteArray(0)))
    }

    private fun get(key: String, range: String?): HttpResponse {
        val f = file(key) ?: return error(404, "NoSuchKey")
        if (key.startsWith("o/")) slowFile.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.let { Thread.sleep(it) }
        val total = f.length()
        if (range == null) {
            val bytes = f.readBytes()
            return HttpResponse(200, mapOf("Content-Length" to bytes.size.toString()), ByteArrayInputStream(bytes))
        }
        val m = Regex("""bytes=(\d+)-(\d*)""").matchEntire(range.trim()) ?: return error(416, "InvalidRange")
        val from = m.groupValues[1].toLong()
        if (from >= total) return HttpResponse(416, mapOf("Content-Range" to "bytes */$total"), null, "<Error><Code>InvalidRange</Code></Error>".toByteArray())
        val to = (m.groupValues[2].toLongOrNull() ?: (total - 1)).coerceAtMost(total - 1)
        val bytes = ByteArray((to - from + 1).toInt())
        RandomAccessFile(f, "r").use {
            it.seek(from)
            it.readFully(bytes)
        }
        return HttpResponse(206, mapOf("Content-Range" to "bytes $from-$to/$total", "Content-Length" to bytes.size.toString()), ByteArrayInputStream(bytes))
    }

    private fun error(code: Int, s3Code: String): HttpResponse = HttpResponse(code, emptyMap(), null, "<Error><Code>$s3Code</Code></Error>".toByteArray())

    /** The key (after `/bucket/`) and the query of a path-style address, both decoded. Plain string work: no address class of the platform. */
    private fun split(url: String): Pair<String, Map<String, String>> {
        val rest = url.substringAfter("://").substringAfter('/')
        val path = rest.substringBefore('?')
        val key = decode(path.removePrefix(bucket).removePrefix("/"))
        val query = if ('?' in rest) {
            rest.substringAfter('?').split('&').filter { it.isNotEmpty() }.associate { p -> decode(p.substringBefore('=')) to decode(p.substringAfter('=', "")) }
        } else {
            emptyMap()
        }
        return key to query
    }

    private fun decode(s: String): String {
        if ('%' !in s) return s
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            if (s[i] == '%' && i + 2 < s.length) {
                out.write(s.substring(i + 1, i + 3).toInt(16))
                i += 3
            } else {
                out.write(s[i].toString().toByteArray(Charsets.UTF_8))
                i++
            }
        }
        return out.toString("UTF-8")
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    companion object {
        private const val TAG = "MemBucket"

        /** Requests answered by every harness bucket of this process (the log says each one's kind). */
        val served = AtomicInteger()
    }
}

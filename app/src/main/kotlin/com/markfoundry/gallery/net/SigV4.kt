package com.markfoundry.gallery.net

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The key id and application key of a bucket. Never printed: [toString] says nothing. */
class BucketCredentials(val keyId: String, val secret: String) {
    override fun toString(): String = "BucketCredentials(hidden)"
}

/**
 * AWS Signature Version 4 for S3, header form: a pure function of the request (method, host, path, query, headers, payload
 * hash) and the time, so it does not depend on how a bucket is addressed or which hosts are allowed. Path style and the real
 * payload hash are the caller's choice; the known-answer tests are the worked examples of the S3 documentation.
 */
object SigV4 {
    private const val ALGORITHM = "AWS4-HMAC-SHA256"
    private val HEX = "0123456789abcdef".toCharArray()

    /** What is added to a request: the headers to send. [signature] is kept for the tests. */
    class Signed(val headers: Map<String, String>, val signedHeaders: String, val signature: String)

    /**
     * Signs a request. [headers] are the ones that go with it besides the three this adds (`x-amz-date`,
     * `x-amz-content-sha256`, `Authorization`): `host` is required, and every name is signed in lower case. [path] is the raw
     * (unencoded) path starting with `/`; [query] the raw name and value pairs. [amzDate] is `yyyyMMddTHHmmssZ`.
     */
    fun sign(
        credentials: BucketCredentials,
        region: String,
        method: String,
        path: String,
        query: List<Pair<String, String>>,
        headers: Map<String, String>,
        payloadSha256: String,
        amzDate: String,
        service: String = "s3",
    ): Signed {
        require(amzDate.length == 16 && amzDate[8] == 'T' && amzDate.endsWith("Z")) { "bad date" }
        val all = LinkedHashMap<String, String>()
        for ((k, v) in headers) all[k.lowercase()] = v
        require("host" in all) { "host is signed" }
        all["x-amz-date"] = amzDate
        all["x-amz-content-sha256"] = payloadSha256
        val names = all.keys.sorted()
        val signedHeaders = names.joinToString(";")
        val canonical = buildString {
            append(method).append('\n')
            append(encodePath(path)).append('\n')
            append(canonicalQuery(query)).append('\n')
            for (n in names) append(n).append(':').append(all.getValue(n).trim().replace(Regex(" +"), " ")).append('\n')
            append('\n')
            append(signedHeaders).append('\n')
            append(payloadSha256)
        }
        val day = amzDate.substring(0, 8)
        val scope = "$day/$region/$service/aws4_request"
        val stringToSign = "$ALGORITHM\n$amzDate\n$scope\n${sha256Hex(canonical.toByteArray(StandardCharsets.UTF_8))}"
        var key = hmac(("AWS4" + credentials.secret).toByteArray(StandardCharsets.UTF_8), day)
        key = hmac(key, region)
        key = hmac(key, service)
        key = hmac(key, "aws4_request")
        val signature = hex(hmac(key, stringToSign))
        key.fill(0)
        val out = LinkedHashMap<String, String>()
        out["x-amz-date"] = amzDate
        out["x-amz-content-sha256"] = payloadSha256
        out["Authorization"] = "$ALGORITHM Credential=${credentials.keyId}/$scope, SignedHeaders=$signedHeaders, Signature=$signature"
        return Signed(out, signedHeaders, signature)
    }

    /** The path as it is sent and signed: every byte but `A-Za-z0-9-._~` and `/` is `%XX`. */
    fun encodePath(path: String): String = encode(path, keepSlash = true)

    fun encodeQueryPart(s: String): String = encode(s, keepSlash = false)

    /** `name=value` pairs, each part encoded, sorted by name and then value; a value-less name keeps its `=`. */
    fun canonicalQuery(query: List<Pair<String, String>>): String =
        query.map { encodeQueryPart(it.first) to encodeQueryPart(it.second) }
            .sortedWith(compareBy({ it.first }, { it.second }))
            .joinToString("&") { "${it.first}=${it.second}" }

    private fun encode(s: String, keepSlash: Boolean): String {
        val sb = StringBuilder()
        for (b in s.toByteArray(StandardCharsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val plain = (c in 'A'.code..'Z'.code) || (c in 'a'.code..'z'.code) || (c in '0'.code..'9'.code) ||
                c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code || (keepSlash && c == '/'.code)
            if (plain) {
                sb.append(c.toChar())
            } else {
                sb.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
            }
        }
        return sb.toString()
    }

    fun sha256Hex(bytes: ByteArray, off: Int = 0, len: Int = bytes.size): String =
        hex(MessageDigest.getInstance("SHA-256").also { it.update(bytes, off, len) }.digest())

    const val EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    private fun hmac(key: ByteArray, data: String): ByteArray =
        Mac.getInstance("HmacSHA256").also { it.init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data.toByteArray(StandardCharsets.UTF_8))

    private fun hex(bytes: ByteArray): String {
        val c = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            c[i * 2] = HEX[(bytes[i].toInt() shr 4) and 15]
            c[i * 2 + 1] = HEX[bytes[i].toInt() and 15]
        }
        return String(c)
    }
}

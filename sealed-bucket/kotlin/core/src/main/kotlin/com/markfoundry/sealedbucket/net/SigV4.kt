package com.markfoundry.sealedbucket.net

import com.markfoundry.sealedbucket.backup.cloud.rust.RustSigner
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** The key id and application key of a bucket. Never printed: [toString] says nothing. */
class BucketCredentials(val keyId: String, val secret: String) {
    override fun toString(): String = "BucketCredentials(hidden)"
}

/**
 * AWS Signature Version 4 for S3, header form: a pure function of the request (method, host, path, query, headers, payload
 * hash) and the time, so it does not depend on how a bucket is addressed or which hosts are allowed. Path style and the real
 * payload hash are the caller's choice; the known-answer tests are the worked examples of the S3 documentation. The signing is the Rust
 * core's ([RustSigner], S3 only); the checks of the arguments and the Map of header names stay here, so a call answers as it always did.
 */
object SigV4 {
    private val SPACES = Regex(" +")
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
        require(service == "s3") { "only s3 is signed" }
        // A Map, as before: a name given twice in two cases is one, with its last value. Names are lower-cased and values trimmed here with
        // Kotlin's own rules (Unicode lower case, Char.isWhitespace), so the core's ASCII lower case and its trim find nothing left to change.
        val all = LinkedHashMap<String, String>()
        for ((k, v) in headers) all[k.lowercase()] = v.trim().replace(SPACES, " ")
        require("host" in all) { "host is signed" }
        val s = RustSigner.sign(credentials.keyId, credentials.secret, region, method, path, query, all.toList(), payloadSha256, amzDate)
        return Signed(s.headers.toMap(), s.signedHeaders, s.signature)
    }

    /** A presigned address and its signature (kept for the tests). */
    class Presigned(val url: String, val signature: String)

    /** The longest a presigned address may live: seven days, the S3 limit. */
    const val MAX_EXPIRES_S = 604_800L

    /**
     * Query-string signing for S3, a presigned address (spec/WEB_SHARING.md section 4): **path style** (`https://<host>/<bucket>/<key>`), the one signed header
     * `host`, the payload `UNSIGNED-PAYLOAD`, valid for [expiresSeconds] (1 to [MAX_EXPIRES_S]; anything else is refused) from [amzDate]. Pure: nothing is sent.
     * `Range` is not signed, so the address answers ranged reads. [host] is the `Host` value ([BucketPolicy.hostHeader]); [key] is the raw object key.
     */
    fun presign(credentials: BucketCredentials, region: String, host: String, bucket: String, key: String, amzDate: String, expiresSeconds: Long): Presigned =
        presignPath(credentials, region, host, "/$bucket/$key", amzDate, expiresSeconds)

    /** [presign] for any raw [path] starting with `/`: the documentation's own example is of the virtual-host form. */
    internal fun presignPath(credentials: BucketCredentials, region: String, host: String, path: String, amzDate: String, expiresSeconds: Long, method: String = "GET"): Presigned {
        require(expiresSeconds in 1..MAX_EXPIRES_S) { "a presigned address lives 1 second to 7 days" }
        require(path.startsWith("/")) { "a path starts with /" }
        require(method == "GET") { "only GET is presigned" }
        require(amzDate.length == 16 && amzDate[8] == 'T' && amzDate.endsWith("Z")) { "bad date" }
        // The address carries exactly the encoded text that went into the canonical request: the query as it was signed, then the signature.
        val p = RustSigner.presign(credentials.keyId, credentials.secret, region, host, path, amzDate, expiresSeconds)
        return Presigned(p.address, p.signature)
    }

    const val UNSIGNED_PAYLOAD = "UNSIGNED-PAYLOAD"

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

    private fun hex(bytes: ByteArray): String {
        val c = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            c[i * 2] = HEX[(bytes[i].toInt() shr 4) and 15]
            c[i * 2 + 1] = HEX[bytes[i].toInt() and 15]
        }
        return String(c)
    }
}

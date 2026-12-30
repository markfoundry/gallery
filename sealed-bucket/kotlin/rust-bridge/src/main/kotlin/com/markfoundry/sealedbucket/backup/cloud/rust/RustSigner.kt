package com.markfoundry.sealedbucket.backup.cloud.rust

import com.markfoundry.sealedbucket.ffi.Field
import com.markfoundry.sealedbucket.ffi.HttpRequest
import com.markfoundry.sealedbucket.ffi.presignUrl
import com.markfoundry.sealedbucket.ffi.signRequestAt

/**
 * SigV4 for S3 through the Rust core, in plain Kotlin types: the header form and the presigned address, at a date the caller gives as
 * `yyyyMMddTHHmmssZ`. Every text crosses as the UTF-8 Kotlin makes of it ([utf8]): UniFFI refuses a lone surrogate, which Kotlin signs as
 * `?`, so the signature is made over the same bytes as before. A request the core refuses is an [IllegalArgumentException]; every call passes
 * [RustFormat]'s gate (self-test, [FormatUnavailable]).
 */
object RustSigner {
    /** The fields to add, in the order `x-amz-date`, `x-amz-content-sha256`, `Authorization`; the signed header names; the signature. */
    class Signed(val headers: List<Pair<String, String>>, val signedHeaders: String, val signature: String)

    class Presigned(val address: String, val signature: String)

    /** The header form. [headers] must hold `host`; names are signed in lower case and a name given twice keeps its last value. */
    fun sign(
        keyId: String,
        applicationKey: String,
        region: String,
        method: String,
        path: String,
        query: List<Pair<String, String>>,
        headers: List<Pair<String, String>>,
        payloadSha256: String,
        amzDate: String,
    ): Signed {
        val request = HttpRequest(utf8(method), utf8(path), query.map(::field), headers.map(::field), utf8(payloadSha256))
        val s = refusedAsArgument { signRequestAt(utf8(keyId), utf8(applicationKey), utf8(region), request, utf8(amzDate)) }
        return Signed(s.headers.map { it.name to it.value }, s.signedHeaders, s.signature)
    }

    /** A GET address, path style, for the raw [path] at [host], living [expiresSeconds] (1 to 7 days) from [amzDate]; only `host` is signed. */
    fun presign(keyId: String, applicationKey: String, region: String, host: String, path: String, amzDate: String, expiresSeconds: Long): Presigned {
        val p = refusedAsArgument { presignUrl(utf8(keyId), utf8(applicationKey), utf8(region), utf8(host), utf8(path), utf8(amzDate), expiresSeconds) }
        return Presigned(p.url, p.signature)
    }

    private fun field(p: Pair<String, String>) = Field(utf8(p.first), utf8(p.second))

    /** [s] as `toByteArray(UTF_8)` reads it: the same text, unless it holds a lone surrogate, which becomes `?`. */
    private fun utf8(s: String): String = String(s.toByteArray(Charsets.UTF_8), Charsets.UTF_8)

    private fun <T> refusedAsArgument(f: () -> T): T = try {
        RustFormat.call(f)
    } catch (e: FormatRefusal) {
        throw if (e.why == FormatRefusal.Why.REFUSED) IllegalArgumentException(e.message, e) else e
    }
}

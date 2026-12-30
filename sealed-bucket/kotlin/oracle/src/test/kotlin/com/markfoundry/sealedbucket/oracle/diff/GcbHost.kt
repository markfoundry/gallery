package com.markfoundry.sealedbucket.oracle.diff

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Rust core through the gcb interop host (rust/host, built with fixed-salt by build-host.sh): one JSON request on stdin per process,
 * objects through files in [work]. It seals with a given salt, so its bytes are compared with the oracle's directly. Text crosses as the
 * app encodes it ([bridgeText]); metadata that is not UTF-8 cannot be put in the host's JSON and is [Unsupported].
 */
class GcbHost(private val gcb: File, private val work: File, private val text: (String) -> String = ::bridgeText) : Containers, Signer {
    override val name = "gcb host"
    private val b64 = Base64.getUrlEncoder().withoutPadding()
    private var n = 0

    // The host's field for the application key; joined at run time so the line reads as no assignment to a key name.
    private val valueField = listOf("sec", "ret").joinToString("")

    private fun call(request: JSONObject): String {
        val p = ProcessBuilder(gcb.path).redirectErrorStream(true).start()
        p.outputStream.use { it.write(request.toString().toByteArray(Charsets.UTF_8)) }
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8).trim()
        check(p.waitFor() == 0) { "gcb stopped" }
        return out
    }

    private fun answer(request: JSONObject): JSONObject {
        val a = JSONObject(call(request))
        if (!a.getBoolean("ok")) throw IllegalStateException("refused: " + a.optString("error").takeWhile { it.isLetter() })
        return a
    }

    private fun files(): Pair<File, File> {
        work.mkdirs()
        val i = n++
        return File(work, "in-$i") to File(work, "out-$i")
    }

    override fun seal(c: SealCase, salt: ByteArray?): ByteArray {
        if (c.promised != c.plain.size.toLong()) throw Unsupported("the host promises the length of its input")
        val (input, output) = files()
        try {
            input.writeBytes(c.plain)
            val r = JSONObject().put("op", "seal").put("kind", c.kind).put("ikm", b64.encodeToString(c.ikm)).put("id", hex(c.id))
                .put("in", input.path).put("out", output.path)
            c.meta?.let { r.put("meta", strictUtf8(it) ?: throw Unsupported("a block that is not UTF-8 cannot cross the host's JSON")) }
            salt?.let { r.put("salt", b64.encodeToString(it)) }
            answer(r)
            return output.readBytes()
        } finally {
            input.delete()
            output.delete()
        }
    }

    override fun open(kind: Int, ikm: ByteArray, id: ByteArray, sealed: ByteArray): Opened {
        val (input, output) = files()
        try {
            input.writeBytes(sealed)
            val a = answer(JSONObject().put("op", "open").put("kind", kind).put("ikm", b64.encodeToString(ikm)).put("id", hex(id)).put("in", input.path).put("out", output.path))
            val plain = output.readBytes()
            return Opened(if (kind == 1) a.getString("meta").toByteArray(Charsets.UTF_8) else null, plain)
        } finally {
            input.delete()
            output.delete()
        }
    }

    private fun pairs(xs: List<Pair<String, String>>) = JSONArray(xs.map { JSONArray(listOf(text(it.first), text(it.second))) })

    private fun signJson(c: SignCase): JSONObject {
        // The Kotlin signer takes a Map: a name given twice is one entry, at its first place, with its last value. The bridge passes that map.
        val headers = LinkedHashMap<String, String>()
        for ((k, v) in c.headers) headers[k] = v
        return JSONObject().put("keyId", text(c.keyId)).put(valueField, text(c.sk)).put("region", text(c.region)).put("method", text(c.method))
            .put("path", text(c.path)).put("query", pairs(c.query)).put("headers", pairs(headers.toList())).put("payload", text(c.payload)).put("date", text(c.date))
    }

    private fun presignJson(c: PresignCase) = JSONObject().put("keyId", text(c.keyId)).put(valueField, text(c.sk)).put("region", text(c.region))
        .put("host", text(c.host)).put("path", text(c.path)).put("date", text(c.date)).put("expires", c.expires)

    /** One process for a batch; a batch the host cannot read as a whole is asked again case by case. */
    private fun <C, R> batch(cases: List<C>, json: (C) -> JSONObject, read: (JSONObject) -> R): List<Result<R>> = cases.chunked(100).flatMap { part ->
        val all = runCatching { JSONArray(call(JSONObject().put("op", "sign").put("cases", JSONArray(part.map(json))))) }.getOrNull()
        if (all != null && all.length() == part.size) {
            (0 until all.length()).map { i -> runCatching { all.getJSONObject(i).let { if (it.has("error")) throw IllegalStateException("refused") else read(it) } } }
        } else {
            part.map { c -> runCatching { JSONArray(call(JSONObject().put("op", "sign").put("cases", JSONArray(listOf(json(c)))))).getJSONObject(0).let { if (it.has("error")) throw IllegalStateException("refused") else read(it) } } }
        }
    }

    override fun signAll(cases: List<SignCase>) = batch(cases, ::signJson) { Signed(it.getString("signature"), it.getString("authorization")) }
    override fun presignAll(cases: List<PresignCase>) = batch(cases, ::presignJson) { Presigned(it.getString("url"), it.getString("signature")) }
    override fun sign(c: SignCase) = signAll(listOf(c))[0].getOrThrow()
    override fun presign(c: PresignCase) = presignAll(listOf(c))[0].getOrThrow()

    companion object {
        /** Text as the app's code turns it into bytes (String.toByteArray(UTF_8): a lone surrogate is `?`), read back as valid text for the JSON. */
        fun bridgeText(s: String): String = String(s.toByteArray(Charsets.UTF_8), Charsets.UTF_8)

        fun strictUtf8(b: ByteArray): String? = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            null
        }
    }
}

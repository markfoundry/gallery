package com.markfoundry.sealedbucket.oracle.diff

import com.markfoundry.sealedbucket.ffi.CodeRead
import com.markfoundry.sealedbucket.ffi.Field
import com.markfoundry.sealedbucket.ffi.HttpRequest
import com.markfoundry.sealedbucket.ffi.Keys
import com.markfoundry.sealedbucket.ffi.Sealer
import com.markfoundry.sealedbucket.ffi.codeFormat
import com.markfoundry.sealedbucket.ffi.codeParse
import com.markfoundry.sealedbucket.ffi.decryptRange
import com.markfoundry.sealedbucket.ffi.openObject
import com.markfoundry.sealedbucket.ffi.planRange
import com.markfoundry.sealedbucket.ffi.presignUrl
import com.markfoundry.sealedbucket.ffi.signRequestAt
import com.markfoundry.sealedbucket.ffi.openKeyObject as ffiOpenKeyObject
import com.markfoundry.sealedbucket.ffi.repoCheck as ffiRepoCheck
import java.io.ByteArrayOutputStream

/**
 * The Rust format layer through the UniFFI bindings, called the way a wrapper must call it: originals and small kinds of M through `Keys`
 * (the sealer pushed at most 1 MiB at a time), the key object and a manifest through `Sealer` with their own ikm, text that feeds a MAC or a
 * signature turned into bytes by [bytesOf] (the app's `toByteArray(UTF_8)`; a planted-bug run passes another). The shipped library draws its
 * own salts, so the runner seals again in the oracle with the salt this one drew and compares the bytes.
 */
class Bindings(private val bytesOf: (String) -> ByteArray = { it.toByteArray(Charsets.UTF_8) }) : Containers, MetaBlocks, Ranges, KeyMaker, Codes, Signer {
    override val name = "bindings"
    override val rawBindings = true

    private fun text(s: String) = String(bytesOf(s), Charsets.UTF_8)
    private fun Int.k() = toUByte()

    override fun seal(c: SealCase, salt: ByteArray?): ByteArray {
        if (salt != null) throw Unsupported("the shipped library draws its own salt")
        val keys = if (c.kind <= 3) Keys(c.ikm) else null
        try {
            val sealer = keys?.sealer(c.kind.k(), c.id, c.meta, c.promised) ?: Sealer(c.ikm, c.kind.k(), c.id, c.meta, c.promised)
            sealer.use { s ->
                val out = ByteArrayOutputStream()
                var at = 0
                for (w in c.writes) {
                    var left = w
                    do {
                        val n = minOf(left, PIECE)
                        out.write(s.push(c.plain.copyOfRange(at, at + n)))
                        at += n
                        left -= n
                    } while (left > 0)
                }
                out.write(s.finish())
                return out.toByteArray()
            }
        } finally {
            keys?.close()
        }
    }

    override fun open(kind: Int, ikm: ByteArray, id: ByteArray, sealed: ByteArray): Opened = when (kind) {
        1 -> Keys(ikm).use { k -> Opened(k.openMeta(id, sealed.copyOf(minOf(sealed.size, HEAD))), openObject(ikm, kind.k(), id, sealed)) }
        2, 3 -> Keys(ikm).use { Opened(null, it.open(kind.k(), id, sealed)) }
        else -> Opened(null, openObject(ikm, kind.k(), id, sealed))
    }

    override fun openMeta(master: ByteArray, id: ByteArray, headAndMeta: ByteArray): ByteArray = Keys(master).use { it.openMeta(id, headAndMeta.copyOf(minOf(headAndMeta.size, HEAD))) }

    override fun plan(size: Long, a: Long, b: Long): LongArray = planRange(size, a, b).let { longArrayOf(it.from, it.toInclusive) }

    override fun decrypt(master: ByteArray, header: ByteArray, id: ByteArray, size: Long, a: Long, b: Long, answer: ByteArray): ByteArray {
        val key = Keys(master).use { it.objectKey(1.k(), id, header) }
        try {
            return decryptRange(key, id, header, size, a, b, answer)
        } finally {
            key.fill(0)
        }
    }

    override fun openChunk(master: ByteArray, header: ByteArray, id: ByteArray, size: Long, index: Long, sealedChunk: ByteArray): ByteArray =
        Keys(master).use { it.openChunk(1.k(), id, header, size, index, sealedChunk) }

    override fun id(master: ByteArray, sourceKey: String, size: Long, modifiedMs: Long) = Keys(master).use { it.id(bytesOf(sourceKey), size, modifiedMs) }
    override fun tag(master: ByteArray, id: ByteArray, size: Long, modifiedMs: Long) = Keys(master).use { it.tag(id, size, modifiedMs) }
    override fun stamp(master: ByteArray, targetId: String) = Keys(master).use { it.stamp(bytesOf(targetId)) }
    override fun journalKey(master: ByteArray) = Keys(master).use { it.journalKey() }
    override fun sharesKey(master: ByteArray) = Keys(master).use { it.sharesKey() }
    override fun objectKey(ikm: ByteArray, kind: Int, id: ByteArray, header: ByteArray) = Keys(ikm).use { it.objectKey(kind.k(), id, header) }
    override fun itemKeys(master: ByteArray, id: ByteArray, original: ByteArray, thumb: ByteArray?): List<ByteArray?> =
        Keys(master).use { it.itemKeys(id, original, thumb) }.let { listOf(it.original, it.thumb) }
    override fun repoCheck(code: ByteArray) = ffiRepoCheck(code)
    override fun openKeyObject(code: ByteArray, sealed: ByteArray) = ffiOpenKeyObject(code, sealed)

    override fun parse(typed: String): String = when (val r = codeParse(typed)) {
        is CodeRead.Ok -> Verdict.ok(r.raw)
        is CodeRead.WrongLength -> Verdict.length(r.characters.toInt())
        is CodeRead.BadCharacter -> Verdict.character(r.character)
        CodeRead.BadChecksum -> Verdict.CHECKSUM
        CodeRead.VaultCode -> Verdict.VAULT
    }

    override fun format(code: ByteArray): String = codeFormat(code)

    override fun sign(c: SignCase): Signed {
        // The Kotlin signer takes a Map: a name given twice is one entry, at its first place, with its last value.
        val headers = LinkedHashMap<String, String>()
        for ((k, v) in c.headers) headers[k] = v
        val request = HttpRequest(text(c.method), text(c.path), c.query.map { Field(text(it.first), text(it.second)) }, headers.map { Field(text(it.key), text(it.value)) }, text(c.payload))
        val s = signRequestAt(text(c.keyId), text(c.sk), text(c.region), request, text(c.date))
        return Signed(s.signature, s.headers.first { it.name == "Authorization" }.value)
    }

    override fun presign(c: PresignCase): Presigned =
        presignUrl(text(c.keyId), text(c.sk), text(c.region), text(c.host), text(c.path), text(c.date), c.expires).let { Presigned(it.url, it.signature) }

    private companion object {
        const val PIECE = 1 shl 20
        const val HEAD = 24 + 2048 + 16
    }
}

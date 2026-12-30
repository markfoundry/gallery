package com.markfoundry.sealedbucket.oracle.diff

import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudCryptoException
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudRanged
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudSeal
import com.markfoundry.sealedbucket.oracle.backup.cloud.RangedAnswer
import com.markfoundry.sealedbucket.oracle.backup.cloud.SealingOutputStream
import com.markfoundry.sealedbucket.oracle.backup.cloud.Utf8
import com.markfoundry.sealedbucket.oracle.backup.cloud.contentRangeIs
import com.markfoundry.sealedbucket.oracle.backup.cloud.hkdfSha256
import com.markfoundry.sealedbucket.oracle.net.BucketCredentials
import com.markfoundry.sealedbucket.oracle.net.SigV4
import java.io.ByteArrayOutputStream
import java.security.GeneralSecurityException
import javax.crypto.Cipher

/**
 * The old Kotlin code as a [Subject]: every answer here is made by the copied trunk classes, called as the app called them (the call sites are
 * named on each function). It is the expected side of every comparison, and, run as a subject against itself, the harness's own check.
 */
object Oracle : Containers, MetaBlocks, Ranges, KeyMaker, Codes, Signer {
    override val name = "oracle"

    /** SealingOutputStream fed in [SealCase.writes], with [salt] (CloudFormat.withSalt, as the format tests seal) or a fresh one (CloudFormat.fresh). */
    override fun seal(c: SealCase, salt: ByteArray?): ByteArray {
        val fresh = if (salt == null) CloudFormat.fresh(c.ikm, c.kind, c.id) else CloudFormat.withSalt(c.ikm, c.kind, c.id, salt)
        val block = if (c.kind == CloudFormat.KIND_ORIGINAL) CloudFormat.sealMeta(c.ikm, c.id, fresh.header, c.meta ?: throw IllegalArgumentException("an original has a block")) else null
        if (c.kind != CloudFormat.KIND_ORIGINAL && c.meta != null) throw IllegalArgumentException("only an original has a block")
        val out = ByteArrayOutputStream()
        val s = SealingOutputStream(out, fresh.key, fresh.header, c.id, block, CloudFormat.chunkSize(c.kind), c.promised)
        var at = 0
        for (w in c.writes) {
            s.write(c.plain, at, w)
            at += w
        }
        s.finishStream()
        return out.toByteArray()
    }

    /**
     * Small kinds: CloudSeal.open (and for a manifest ShareSeal.open's two checks first). An original as the reader opens it (CloudChunks.parse, then
     * the windows): the block through openMeta, strict UTF-8, CloudEntry.fromJson, this id, the object of exactly the length the block's size makes.
     */
    override fun open(kind: Int, ikm: ByteArray, id: ByteArray, sealed: ByteArray): Opened {
        if (kind == CloudFormat.KIND_SHARE) {
            // ShareSeal.open: a link's key is 32 bytes, and nothing longer than the biggest manifest is opened.
            if (ikm.size != 32) throw CloudCryptoException("not a link's key")
            if (sealed.size > CloudFormat.objectLength(CloudFormat.KIND_SHARE, 8L * 1024 * 1024)) throw CloudCryptoException("too long")
        }
        if (kind != CloudFormat.KIND_ORIGINAL) return Opened(null, CloudSeal.open(ikm, kind, id, sealed))
        val meta = openMeta(ikm, id, sealed)
        val entry = Utf8.strict(meta)?.let(CloudEntry::fromJson) ?: throw CloudCryptoException("the block is not an entry")
        if (entry.id != CloudKeys.hex(id)) throw CloudCryptoException("the block is another object's")
        if (sealed.size.toLong() != CloudFormat.objectLength(kind, entry.size)) throw CloudCryptoException("not the length the block says")
        val plain = CloudSeal.open(ikm, kind, id, sealed)
        if (plain.size.toLong() != entry.size) throw CloudCryptoException("not the size the block says")
        return Opened(meta, plain)
    }

    override fun openMeta(master: ByteArray, id: ByteArray, headAndMeta: ByteArray): ByteArray =
        CloudFormat.openMeta(master, id, headAndMeta.copyOf(minOf(headAndMeta.size, CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL))))

    /** CloudRanged.read's arithmetic. */
    override fun plan(size: Long, a: Long, b: Long): LongArray {
        val kind = CloudFormat.KIND_ORIGINAL
        if (a < 0 || b < a || b >= size) throw CloudCryptoException("the range is outside the file")
        val chunk = CloudFormat.chunkSize(kind)
        val from = CloudFormat.chunkStart(kind, a / chunk)
        val to = minOf(CloudFormat.objectLength(kind, size), CloudFormat.chunkStart(kind, b / chunk) + chunk + CloudFormat.TAG) - 1
        return longArrayOf(from, to)
    }

    /** CloudRanged.read itself, its one fetch answered with [answer] and the block's size taken as [size] (the head is made to say it). */
    override fun decrypt(master: ByteArray, header: ByteArray, id: ByteArray, size: Long, a: Long, b: Long, answer: ByteArray): ByteArray =
        throw Unsupported("the oracle's ranged read takes the head; use rangedRead")

    fun rangedRead(master: ByteArray, id: ByteArray, headAndMeta: ByteArray, objectLength: Long, a: Long, b: Long, answer: (Long, Long) -> ByteArray): ByteArray {
        val keys = CloudKeys(master)
        try {
            return CloudRanged.read(keys, id, headAndMeta, a, b) { from, to -> RangedAnswer(206, "bytes $from-$to/$objectLength", answer(from, to)) }
        } finally {
            keys.wipe()
        }
    }

    /** CloudChunks.open: its own counter, the last flag on the object's last chunk only, the header and id as associated data. */
    override fun openChunk(master: ByteArray, header: ByteArray, id: ByteArray, size: Long, index: Long, sealedChunk: ByteArray): ByteArray {
        val kind = CloudFormat.KIND_ORIGINAL
        val salt = CloudFormat.parseHeader(header, kind)
        val keys = CloudKeys(master)
        val key = keys.objectKey(kind, id, salt)
        try {
            val count = CloudFormat.chunkCount(size, CloudFormat.chunkSize(kind))
            if (index < 0 || index >= count) throw IllegalArgumentException("no such chunk")
            return CloudFormat.gcm(Cipher.DECRYPT_MODE, key, CloudFormat.nonce(index, index == count - 1), CloudFormat.aad(header, id)).doFinal(sealedChunk)
        } catch (e: GeneralSecurityException) {
            throw CloudCryptoException("a chunk does not open", e)
        } finally {
            key.fill(0)
            keys.wipe()
        }
    }

    private fun <T> keys(master: ByteArray, f: (CloudKeys) -> T): T {
        val k = CloudKeys(master)
        try {
            return f(k)
        } finally {
            k.wipe()
        }
    }

    override fun id(master: ByteArray, sourceKey: String, size: Long, modifiedMs: Long) = keys(master) { it.id(sourceKey, size, modifiedMs) }
    override fun tag(master: ByteArray, id: ByteArray, size: Long, modifiedMs: Long) = keys(master) { it.tag(id, size, modifiedMs) }
    override fun stamp(master: ByteArray, targetId: String) = keys(master) { it.stamp(targetId) }
    override fun journalKey(master: ByteArray) = keys(master) { it.journal() }

    /** ShareList.listKey (ShareList.kt line 128 at trunk): HKDF(M, 32 zero bytes, "gcb1/shares"). */
    override fun sharesKey(master: ByteArray) = hkdfSha256(master, ByteArray(32), "gcb1/shares".toByteArray(), 32)

    /** ShareHeaders.keys: CloudKeys.objectKey with the salt the item's header holds (after the header is checked, as CloudChunks.parse does). */
    override fun objectKey(ikm: ByteArray, kind: Int, id: ByteArray, header: ByteArray): ByteArray =
        CloudFormat.objectKey(ikm, kind, id, CloudFormat.parseHeader(header, kind))

    override fun itemKeys(master: ByteArray, id: ByteArray, original: ByteArray, thumb: ByteArray?): List<ByteArray?> =
        listOf(objectKey(master, CloudFormat.KIND_ORIGINAL, id, original), thumb?.let { objectKey(master, CloudFormat.KIND_THUMB, id, it) })

    override fun repoCheck(code: ByteArray) = CloudRepo.check(codeOf(code))

    override fun openKeyObject(code: ByteArray, sealed: ByteArray): ByteArray = CloudRepo.unwrapMaster(codeOf(code), sealed)

    /** A CloudCode of given bytes: the class has no public way in but parse, so its private constructor is called. */
    fun codeOf(code: ByteArray): CloudCode =
        CloudCode::class.java.getDeclaredConstructor(ByteArray::class.java).apply { isAccessible = true }.newInstance(code.copyOf())

    override fun parse(typed: String): String = when (val p = CloudCode.parse(typed)) {
        is CloudCode.Parsed.Ok -> Verdict.ok(p.code.secret)
        is CloudCode.Parsed.WrongLength -> Verdict.length(p.characters)
        is CloudCode.Parsed.BadCharacter -> Verdict.character(p.char.toString())
        CloudCode.Parsed.BadChecksum -> Verdict.CHECKSUM
        CloudCode.Parsed.VaultCode -> Verdict.VAULT
    }

    override fun format(code: ByteArray): String = codeOf(code).text

    /** SigV4.sign as S3Client calls it: the pairs as a LinkedHashMap (a name given twice keeps its last value), service s3. */
    override fun sign(c: SignCase): Signed {
        val headers = LinkedHashMap<String, String>()
        for ((k, v) in c.headers) headers[k] = v
        val s = SigV4.sign(BucketCredentials(c.keyId, c.sk), c.region, c.method, c.path, c.query, headers, c.payload, c.date, "s3")
        return Signed(s.signature, s.headers.getValue("Authorization"))
    }

    override fun presign(c: PresignCase): Presigned {
        val p = SigV4.presignPath(BucketCredentials(c.keyId, c.sk), c.region, c.host, c.path, c.date, c.expires, "GET")
        return Presigned(p.url, p.signature)
    }

    /** contentRangeIs, for the Content-Range half of a ranged answer. */
    fun rangeIs(header: String, from: Long, to: Long, total: Long) = contentRangeIs(header, from, to, total)
}

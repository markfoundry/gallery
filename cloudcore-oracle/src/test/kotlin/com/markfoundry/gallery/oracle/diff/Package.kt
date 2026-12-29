package com.markfoundry.gallery.oracle.diff

import com.markfoundry.gallery.backup.cloud.CloudCode
import com.markfoundry.gallery.backup.cloud.CloudFormat
import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.CloudRepo
import com.markfoundry.gallery.backup.cloud.CloudSeal
import com.markfoundry.gallery.backup.cloud.hkdfSha256
import com.markfoundry.gallery.net.BucketCredentials
import com.markfoundry.gallery.net.SigV4
import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * The package's own classes (:cloudcore) as the subject: today the JCA code itself (so this run proves the harness against a second copy),
 * after the swap the Kotlin wrappers over Rust, which is the bridge the plan worries about. Only what a host or the engines call is used. The
 * streamed seal of an original is found by reflection, so this file survives the swap: `SealingOutputStream.fresh(out, master, kind, id,
 * metaJson, expected)` when K1 has made it, else today's `CloudFormat.fresh` + `sealMeta` + the constructor.
 */
object Package : Containers, MetaBlocks, KeyMaker, Codes, Signer {
    override val name = "package (:cloudcore)"

    override fun seal(c: SealCase, salt: ByteArray?): ByteArray {
        if (salt != null) throw Unsupported("the package draws its own salt")
        if (c.kind != CloudFormat.KIND_ORIGINAL) {
            if (c.promised != c.plain.size.toLong()) throw Unsupported("CloudSeal promises the length it is given")
            return CloudSeal.seal(c.ikm, c.kind, c.id, c.plain)
        }
        val out = ByteArrayOutputStream()
        val stream = streamFor(out, c)
        try {
            var at = 0
            for (w in c.writes) {
                stream.write(c.plain, at, w)
                at += w
            }
            stream.javaClass.getMethod("finishStream").invoke(stream)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw e.cause ?: e
        } finally {
            stream.close()
        }
        return out.toByteArray()
    }

    private fun streamFor(out: OutputStream, c: SealCase): OutputStream {
        val type = Class.forName("com.markfoundry.gallery.backup.cloud.SealingOutputStream")
        val companion = type.declaredFields.firstOrNull { it.name == "Companion" }?.let { it.isAccessible = true; it.get(null) }
        val fresh = companion?.javaClass?.methods?.firstOrNull { it.name == "fresh" && it.parameterCount == 6 }
        if (fresh != null) return fresh.invoke(companion, out, c.ikm, c.kind, c.id, c.meta, c.promised) as OutputStream
        val made = CloudFormat::class.java.getMethod("fresh", ByteArray::class.java, Int::class.java, ByteArray::class.java).invoke(CloudFormat, c.ikm, c.kind, c.id)
        val header = made.javaClass.getMethod("getHeader").invoke(made) as ByteArray
        val key = made.javaClass.getMethod("getKey").invoke(made) as ByteArray
        val block = CloudFormat.sealMeta(c.ikm, c.id, header, c.meta ?: throw IllegalArgumentException("an original has a block"))
        return type.getConstructor(OutputStream::class.java, ByteArray::class.java, ByteArray::class.java, ByteArray::class.java, ByteArray::class.java, Int::class.java, java.lang.Long::class.java)
            .newInstance(out, key, header, c.id, block, CloudFormat.chunkSize(c.kind), c.promised) as OutputStream
    }

    /** An original as the oracle reads it (block, entry, length) but through the package; small kinds through CloudSeal. */
    override fun open(kind: Int, ikm: ByteArray, id: ByteArray, sealed: ByteArray): Opened {
        if (kind != CloudFormat.KIND_ORIGINAL) return Opened(null, CloudSeal.open(ikm, kind, id, sealed))
        val meta = openMeta(ikm, id, sealed)
        val entry = com.markfoundry.gallery.backup.cloud.Utf8.strict(meta)?.let(com.markfoundry.gallery.backup.cloud.CloudEntry::fromJson) ?: throw IllegalStateException("not an entry")
        if (entry.id != CloudKeys.hex(id) || sealed.size.toLong() != CloudFormat.objectLength(kind, entry.size)) throw IllegalStateException("not this object")
        return Opened(meta, CloudSeal.open(ikm, kind, id, sealed))
    }

    override fun openMeta(master: ByteArray, id: ByteArray, headAndMeta: ByteArray): ByteArray =
        CloudFormat.openMeta(master, id, headAndMeta.copyOf(minOf(headAndMeta.size, CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL))))

    private fun <T> keys(master: ByteArray, f: (CloudKeys) -> T): T = CloudKeys(master).let { k -> try { f(k) } finally { k.wipe() } }

    override fun id(master: ByteArray, sourceKey: String, size: Long, modifiedMs: Long) = keys(master) { it.id(sourceKey, size, modifiedMs) }
    override fun tag(master: ByteArray, id: ByteArray, size: Long, modifiedMs: Long) = keys(master) { it.tag(id, size, modifiedMs) }
    override fun stamp(master: ByteArray, targetId: String) = keys(master) { it.stamp(targetId) }
    override fun journalKey(master: ByteArray) = keys(master) { it.journal() }

    /** ShareList's own key is private: its recipe, as the oracle has it. */
    override fun sharesKey(master: ByteArray) = hkdfSha256(master, ByteArray(32), "gcb1/shares".toByteArray(), 32)
    override fun objectKey(ikm: ByteArray, kind: Int, id: ByteArray, header: ByteArray) = keys(ikm) { it.objectKey(kind, id, CloudFormat.parseHeader(header, kind)) }
    override fun itemKeys(master: ByteArray, id: ByteArray, original: ByteArray, thumb: ByteArray?): List<ByteArray?> =
        listOf(objectKey(master, CloudFormat.KIND_ORIGINAL, id, original), thumb?.let { objectKey(master, CloudFormat.KIND_THUMB, id, it) })

    private fun codeOf(code: ByteArray): CloudCode = CloudCode::class.java.getDeclaredConstructor(ByteArray::class.java).apply { isAccessible = true }.newInstance(code.copyOf())
    private fun bytesOf(code: CloudCode): ByteArray = CloudCode::class.java.getDeclaredField("secret").apply { isAccessible = true }.get(code) as ByteArray

    override fun repoCheck(code: ByteArray) = CloudRepo.check(codeOf(code))
    override fun openKeyObject(code: ByteArray, sealed: ByteArray) = CloudRepo.unwrapMaster(codeOf(code), sealed)

    override fun parse(typed: String): String = when (val p = CloudCode.parse(typed)) {
        is CloudCode.Parsed.Ok -> Verdict.ok(bytesOf(p.code))
        is CloudCode.Parsed.WrongLength -> Verdict.length(p.characters)
        is CloudCode.Parsed.BadCharacter -> Verdict.character(p.char.toString())
        CloudCode.Parsed.BadChecksum -> Verdict.CHECKSUM
        CloudCode.Parsed.VaultCode -> Verdict.VAULT
    }

    override fun format(code: ByteArray): String = codeOf(code).text

    override fun sign(c: SignCase): Signed {
        val headers = LinkedHashMap<String, String>()
        for ((k, v) in c.headers) headers[k] = v
        val s = SigV4.sign(BucketCredentials(c.keyId, c.sk), c.region, c.method, c.path, c.query, headers, c.payload, c.date, "s3")
        return Signed(s.signature, s.headers.getValue("Authorization"))
    }

    /** SigV4.presignPath is internal: found by name, as tools/vectors/KotlinDriver.java finds it. */
    override fun presign(c: PresignCase): Presigned {
        val m = SigV4::class.java.declaredMethods.first { it.name.startsWith("presignPath") && it.parameterCount == 7 }.apply { isAccessible = true }
        val p = try {
            m.invoke(SigV4, BucketCredentials(c.keyId, c.sk), c.region, c.host, c.path, c.date, c.expires, "GET") as SigV4.Presigned
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw e.cause ?: e
        }
        return Presigned(p.url, p.signature)
    }
}

package com.markfoundry.gallery.backup.cloud.share

import com.markfoundry.gallery.backup.cloud.CloudEntry
import com.markfoundry.gallery.backup.cloud.CloudFormat
import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.CloudRepo
import com.markfoundry.gallery.backup.cloud.CloudRig
import com.markfoundry.gallery.backup.cloud.OpeningInputStream
import com.markfoundry.gallery.backup.cloud.SealingOutputStream
import com.markfoundry.gallery.net.BucketCredentials
import com.markfoundry.gallery.net.FakeS3Server
import com.markfoundry.gallery.net.FakeS3Server.Stored
import com.markfoundry.gallery.vault.hkdfSha256
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import java.util.zip.Adler32
import java.util.zip.CRC32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The share vectors (`vectors/share/`, docs/WEB_SHARING.md section 9): made by the **real** creator against the fake bucket, from a fixed master key,
 * salts, ids, `S` and clock, so they are the same bytes on every run. The bucket's objects are under `bucket/` as their keys are (`phone/o/<id>`,
 * `phone/t/<id>`, `phone/s/<shareId>`); the manifests the creator `PUT` are sealed again with a fixed salt (their plaintext is the creator's, byte for
 * byte). It **fails** when a file is missing, differs, or is there and not made any more (so a wrong path cannot pass by writing a fresh copy); the
 * message says how to make them again. The repository vectors in `vectors/repo/` are not touched.
 */
class WebShareFixturesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dir = File("../vectors/share")
    private val master = ByteArray(32) { (0x40 + it).toByte() }
    private val at = Instant.parse("2026-12-29T10:30:00Z").toEpochMilli()
    private val host = "fixture.invalid"
    private val bucket = "fixture-bucket"
    private val region = "us-west-004"
    private val prefix = "phone/"
    private val viewer = "https://viewer.invalid"

    /** The fixed signing pair of the fixtures, made at runtime: not a key of anyone's. */
    private val signing = BucketCredentials("fixture-key-id", "fixture-" + "signing-value")
    private fun salt(n: Int) = ByteArray(16) { (n * 16 + it).toByte() }
    private val shareIds = listOf(ByteArray(16) { (0xA0 + it).toByte() }, ByteArray(16) { (0xB0 + it).toByte() })
    private val shareS = listOf(ByteArray(32) { (0x10 + 7 * it).toByte() }, ByteArray(32) { (0x90 + 5 * it).toByte() })
    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test
    fun theFixturesAreWhatTheCodeMakesNow() {
        val made = make()
        if (System.getenv("WRITE_VECTORS") == "1") {
            dir.walkTopDown().filter { it.isFile && it.relativeTo(dir).invariantSeparatorsPath !in made }.forEach { it.delete() }
            for ((name, bytes) in made) File(dir, name).also { it.parentFile.mkdirs() }.writeBytes(bytes)
        }
        val stale = dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).invariantSeparatorsPath }.filter { it !in made }.toList()
        val differ = made.filter { (name, bytes) -> File(dir, name).let { !it.isFile || !it.readBytes().contentEquals(bytes) } }.keys
        assertTrue(
            "The share vectors in vectors/share/ are not what the code makes now (missing or differ: $differ, not made any more: $stale). If the change is meant " +
                "(a format or a fixture changed on purpose), run WebShareFixturesTest again with WRITE_VECTORS=1: it writes them. Then rerun the other ports' tests.",
            differ.isEmpty() && stale.isEmpty(),
        )
    }

    @Test
    fun theFixturesOpenAsTheViewerOpensThem() {
        val files = make()
        val expected = org.json.JSONObject(String(files.getValue("expected.json")))
        val item = expected.getJSONObject("item")
        for ((n, tier) in listOf(1 to ShareTier.PRESIGNED, 2 to ShareTier.SERVICE)) {
            val t = expected.getJSONObject("tier$n")
            val link = ShareLink.parse(String(files.getValue("link-tier$n.txt")).trim())!!
            assertEquals(tier, link.tier)
            val sealed = files.getValue("bucket/$prefix${link.id.objectName}")
            val plain = ShareSeal.open(link.s(), link.id, sealed)
            assertEquals(t.getString("manifest"), b64(plain))
            assertArrayEquals("K_s derives as the viewer derives it", Base64.getUrlDecoder().decode(t.getString("ks")), hkdfSha256(link.s(), sealed.copyOfRange(8, 24), "gcb1/obj".toByteArray() + byteArrayOf(5) + link.id.id32(), 32))
            val m = (ShareManifest.read(plain, tier) as ShareManifest.Read.Ok).manifest.items.single()
            val o = files.getValue("bucket/${prefix}o/${m.id}")
            val start = CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL)
            val original = OpeningInputStream(ByteArrayInputStream(o, start, o.size - start), m.original, o.copyOf(24), CloudKeys.fromHex(m.id)!!, 1 shl 20).readBytes()
            assertEquals(item.getString("sha256"), sha(original))
            val th = files.getValue("bucket/${prefix}t/${m.id}")
            assertEquals(item.getString("thumbSha256"), sha(OpeningInputStream(ByteArrayInputStream(th, 24, th.size - 24), m.thumb!!, th.copyOf(24), CloudKeys.fromHex(m.id)!!, 1 shl 16).readBytes()))
            assertEquals(item.getString("ko"), b64(m.original))
        }
        assertTrue("an original of one chunk, about 2.5 KiB", item.getLong("size") in 2000..3000)
    }

    /** Every fixture file, by its path under the fixtures folder. */
    private fun make(): Map<String, ByteArray> {
        val png = png(28, 28)
        val thumbPng = png(12, 12)
        val id = MessageDigest.getInstance("SHA-256").digest("fixture original".toByteArray())
        val idHex = CloudKeys.hex(id)
        val entry = CloudEntry(idHex, "fixture.png", "DCIM/Fixture/", "image/png", png.size.toLong(), 1_781_000_000_000, 1_781_519_230_000, 28, 28, false, sha(png), true, 1_781_600_000_000)
        val original = seal(master, CloudFormat.KIND_ORIGINAL, id, salt(1), png, CloudFormat.sealMeta(master, id, CloudFormat.header(CloudFormat.KIND_ORIGINAL, salt(1)), entry.blockJson()))
        val thumb = seal(master, CloudFormat.KIND_THUMB, id, salt(2), thumbPng, null)

        val rig = CloudRig(tmp.newFolder(), FakeS3Server(), prefix)
        val files = LinkedHashMap<String, ByteArray>()
        val tiers = LinkedHashMap<String, Any?>()
        try {
            rig.server.objects["${prefix}repo.json"] = Stored(CloudRepo.repoJson(rig.code), emptyMap())
            rig.server.objects["${prefix}k"] = Stored(CloudRepo.wrapMaster(rig.code, master), emptyMap())
            rig.server.objects["${prefix}o/$idHex"] = Stored(original, emptyMap())
            rig.server.objects["${prefix}t/$idHex"] = Stored(thumb, emptyMap())
            val given = ArrayDeque(listOf(shareIds[0], shareS[0], shareIds[1], shareS[1]).map { it.copyOf() })
            val registrar = ShareKit.Registrar("share.invalid")
            val creator = ShareCreator(rig.reader(master = master), { name, bytes -> rig.s3().put(name, bytes) }, ShareSigning(signing, region, host, bucket, prefix), registrar, { at }, { n -> given.removeFirst().also { check(it.size == n) } })
            for ((n, tier) in listOf(1 to ShareTier.PRESIGNED, 2 to ShareTier.SERVICE)) {
                val expiry = if (tier == ShareTier.PRESIGNED) ShareExpiry.Fixed.DAYS_7 else ShareExpiry.Fixed.DAYS_30
                val made = creator.create(ShareRequest(listOf(entry), expiry, tier, viewer))
                val shareId = made.link.id
                val plain = ShareSeal.open(made.link.s(), shareId, rig.server.objects.getValue(prefix + shareId.objectName).bytes)
                val manifestSalt = salt(2 + n)
                files["bucket/$prefix${shareId.objectName}"] = seal(made.link.s(), CloudFormat.KIND_SHARE, shareId.id32(), manifestSalt, plain, null)
                files["link-tier$n.txt"] = (made.link.text + "\n").toByteArray()
                tiers["tier$n"] = linkedMapOf(
                    "tier" to n, "shareId" to shareId.hex, "s" to b64(made.link.s()), "salt" to b64(manifestSalt),
                    "ks" to b64(CloudFormat.objectKey(made.link.s(), CloudFormat.KIND_SHARE, shareId.id32(), manifestSalt)),
                    "endMs" to made.endMs, "link" to made.link.text, "manifest" to b64(plain), "manifestSha256" to sha(plain),
                    "registered" to registrar.made.lastOrNull()?.takeIf { tier == ShareTier.SERVICE }?.let { linkedMapOf("exp" to it.expMs, "keys" to it.keys) },
                )
            }
        } finally {
            rig.close()
        }
        files["bucket/${prefix}o/$idHex"] = original
        files["bucket/${prefix}t/$idHex"] = thumb
        val expected = linkedMapOf<String, Any?>(
            "about" to "Made by WebShareFixturesTest (app/src/test, package backup.cloud.share) with the app's own code. To make them again, delete this folder and run that test.",
            "bucket" to linkedMapOf("host" to host, "bucket" to bucket, "prefix" to prefix, "region" to region),
            "signing" to linkedMapOf("id" to signing.keyId, "value" to signing.secret, "amzDate" to "20261229T103000Z", "atMs" to at),
            "viewer" to viewer,
            "master" to b64(master),
            "item" to linkedMapOf(
                "id" to idHex, "name" to entry.name, "mime" to entry.mime, "size" to entry.size, "width" to 28, "height" to 28, "dt" to entry.takenMs,
                "sha256" to sha(png), "thumbSha256" to sha(thumbPng), "salt" to b64(salt(1)), "thumbSalt" to b64(salt(2)),
                "ko" to b64(CloudFormat.objectKey(master, CloudFormat.KIND_ORIGINAL, id, salt(1))), "kt" to b64(CloudFormat.objectKey(master, CloudFormat.KIND_THUMB, id, salt(2))),
                "objectLength" to original.size, "thumbLength" to thumb.size,
            ),
        ) + tiers
        files["expected.json"] = (json(expected, "") + "\n").toByteArray()
        return files
    }

    /** A whole object of [kind] sealed with a fixed [salt] (fixtures only: the app always draws one fresh). */
    private fun seal(ikm: ByteArray, kind: Int, id: ByteArray, salt: ByteArray, plain: ByteArray, meta: ByteArray?): ByteArray {
        val fresh = CloudFormat.withSalt(ikm, kind, id, salt)
        val out = ByteArrayOutputStream()
        SealingOutputStream(out, fresh.key, fresh.header, id, meta, CloudFormat.chunkSize(kind), plain.size.toLong()).apply {
            write(plain)
            finishStream()
        }
        return out.toByteArray()
    }

    /** A PNG of [w] by [h] in shades of Persimmon, with stored (uncompressed) deflate blocks: the same bytes from every JDK. */
    private fun png(w: Int, h: Int): ByteArray {
        val raw = ByteArrayOutputStream()
        for (y in 0 until h) {
            raw.write(0)
            for (x in 0 until w) {
                raw.write(0xCC)
                raw.write(0x4A + 4 * y)
                raw.write(0x1E + 4 * x)
            }
        }
        val data = raw.toByteArray()
        val z = ByteArrayOutputStream()
        z.write(0x78)
        z.write(0x01)
        z.write(1)
        z.write(data.size and 0xFF)
        z.write(data.size shr 8)
        z.write(data.size.inv() and 0xFF)
        z.write((data.size.inv() shr 8) and 0xFF)
        z.write(data)
        val adler = Adler32().also { it.update(data) }.value
        for (i in 3 downTo 0) z.write((adler shr (8 * i)).toInt() and 0xFF)
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        fun chunk(type: String, body: ByteArray) {
            for (i in 3 downTo 0) out.write(body.size shr (8 * i))
            val t = type.toByteArray()
            out.write(t)
            out.write(body)
            val crc = CRC32().also { it.update(t); it.update(body) }.value
            for (i in 3 downTo 0) out.write((crc shr (8 * i)).toInt() and 0xFF)
        }
        chunk("IHDR", byteArrayOf(0, 0, 0, w.toByte(), 0, 0, 0, h.toByte(), 8, 2, 0, 0, 0))
        chunk("IDAT", z.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    /** JSON with two spaces of indent, keys in the order given (one key and value a line, so the file is easy to read and to diff). */
    private fun json(v: Any?, indent: String): String = when (v) {
        null -> "null"
        is String -> quote(v)
        is Number, is Boolean -> v.toString()
        is Map<*, *> -> v.entries.joinToString(",\n", "{\n", "\n$indent}") { "$indent  ${quote(it.key as String)}: ${json(it.value, "$indent  ")}" }
        is List<*> -> v.joinToString(", ", "[", "]") { json(it, indent) }
        else -> error("not JSON: $v")
    }

    private fun quote(text: String): String = text.fold(StringBuilder("\"")) { b, c ->
        when {
            c == '"' || c == '\\' -> b.append('\\').append(c)
            c < ' ' -> b.append("\\u%04x".format(c.code))
            else -> b.append(c)
        }
    }.append('"').toString()
}

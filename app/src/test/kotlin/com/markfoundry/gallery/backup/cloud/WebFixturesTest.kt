package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.backup.cloud.library.IndexMerge
import com.markfoundry.gallery.vault.RecoveryCode
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Random
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The web viewer's known answers (`web/test/fixtures`, read by `node --test web/test`), made by this app's own format code: a small repository with a fixed
 * master key, recovery code, salts and ids. **It fails when the committed files are not what the code makes now**, so a change to the format cannot drift
 * from the viewer silently. To make them again after a deliberate change:
 * `WRITE_WEB_FIXTURES=1 ./gradlew :app:testDebugUnitTest --tests '*WebFixturesTest*' --rerun`, then run the node tests.
 */
class WebFixturesTest {
    private val root = File("../web/test/fixtures")

    /** `share/` holds the share fixtures, which `WebShareFixturesTest` makes and checks; this test neither compares nor deletes them. */
    private fun ownFile(f: File) = f.isFile && !f.relativeTo(root).invariantSeparatorsPath.startsWith("share/")

    @Test
    fun theCommittedFixturesAreWhatTheCodeMakesNow() {
        val made = Fixtures().files()
        if (System.getenv("WRITE_WEB_FIXTURES") == "1") write(made)
        val onDisk = if (root.isDirectory) root.walkTopDown().filter(::ownFile).map { it.relativeTo(root).invariantSeparatorsPath }.toSet() else emptySet()
        val diffs = made.filter { (path, bytes) -> !File(root, path).isFile || !File(root, path).readBytes().contentEquals(bytes) }.keys + (onDisk - made.keys)
        assertEquals("web/test/fixtures differ from what the code makes: see this test's comment to make them again", emptyList<String>(), diffs.sorted())
        assertTrue("the fixtures stay under 3 MB", made.values.sumOf { it.size } < 3_000_000)
    }

    @Test
    fun theFixturesOpenWithTheAppsOwnReaders() {
        val f = Fixtures()
        assertTrue(CloudCode.parse(f.code.text) is CloudCode.Parsed.Ok)
        assertEquals(CloudCode.Parsed.VaultCode, CloudCode.parse(f.vault.text))
        assertArrayEquals(f.master, CloudRepo.unwrapMaster(f.code, f.keyObject))
        assertTrue(CloudRepo.parseRepo(f.repoJson)!!.isFor(f.code))
        assertArrayEquals(f.thumbPlain, CloudSeal.open(f.master, CloudFormat.KIND_THUMB, f.originalId, f.thumb))
        val head = f.original.copyOf(CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL))
        assertArrayEquals(f.plain, CloudRanged.read(CloudKeys(f.master), f.originalId, head, 0, f.plain.size - 1L, f.honest()))
        for ((name, _) in f.segments) assertTrue(CloudEntry.parseSegment(CloudSeal.open(f.master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(name)!!, f.sealedSegment(name))) != null)
    }

    private fun write(made: Map<String, ByteArray>) {
        if (root.isDirectory) root.walkTopDown().filter { ownFile(it) && it.relativeTo(root).invariantSeparatorsPath !in made }.forEach { it.delete() }
        for ((path, bytes) in made) File(root, path).also { it.parentFile.mkdirs() }.writeBytes(bytes)
    }

    /** Everything fixed: a label's SHA-256 makes each key, salt and id, and a seeded `Random` makes the content. */
    private class Fixtures {
        fun fixed(label: String, n: Int): ByteArray = MessageDigest.getInstance("SHA-256").digest(label.toByteArray()).copyOf(n)

        val master = fixed("web-fixture master", 32)
        val code: CloudCode = CloudCode::class.java.getDeclaredConstructor(ByteArray::class.java).also { it.isAccessible = true }.newInstance(fixed("web-fixture code", 16))
        val vault: RecoveryCode = RecoveryCode.generate(object : SecureRandom() {
            override fun nextBytes(bytes: ByteArray) {
                fixed("web-fixture vault", bytes.size).copyInto(bytes)
            }
        })
        private val keys = CloudKeys(master)

        // The original: three chunks of 1 MiB, the last one short (about 2.3 MiB).
        val plain = ByteArray(2_411_724).also { Random(2026).nextBytes(it) }
        private val source = "DCIM/Camera/VID_0001.mp4"
        private val mod = 1_735_000_000_000L
        val originalId = keys.id(source, plain.size.toLong(), mod)
        private val e1 = CloudEntry(CloudKeys.hex(originalId), "VID_0001.mp4", "DCIM/Camera/", "video/mp4", plain.size.toLong(), mod, 1_734_999_000_000, 1920, 1080, false, sha256Hex(plain), true, 1_735_300_000_000)
        val original: ByteArray = sealOriginal()
        val thumbPlain = ByteArray(3000).also { Random(7).nextBytes(it) }
        val thumb = sealSmall(master, CloudFormat.KIND_THUMB, originalId, thumbPlain, "t")
        val keyObject = sealSmall(code.secret, CloudFormat.KIND_KEY, CloudFormat.NO_ID, byteArrayOf(1) + master, "k")
        val repoJson = CloudRepo.repoJson(code)

        private fun entry(n: Int, name: String, folder: String, size: Long, mod: Long, taken: Long, at: Long, hash: Boolean = true, inPrivate: Boolean = false) =
            CloudEntry(CloudKeys.hex(keys.id(folder + name, size, mod)), name, folder, "image/jpeg", size, mod, taken, 4000, 3000, inPrivate, if (hash) CloudKeys.hex(fixed("hash $n", 32)) else null, true, at)

        private val e2 = entry(2, "IMG_0002.jpg", "DCIM/Camera/", 2002, 1_735_000_000_002, 1_735_100_000_000, 1_735_300_000_500)
        private val e3 = entry(3, "IMG_0003.jpg", "DCIM/Camera/", 2003, 1_735_000_000_003, 1_734_000_000_000, 1_735_300_001_000)
        private val e4 = entry(4, "IMG_0004.jpg", "DCIM/Camera/", 2004, 1_735_000_000_004, 1_733_000_000_000, 1_735_300_002_000, hash = false)
        private val e5 = entry(5, "IMG_0005.jpg", "Pictures/Edits/", 2005, 1_700_000_000_000, 1_732_000_000_000, 1_735_300_003_000)
        private val e6 = entry(6, "IMG_0005.jpg", "Pictures/Edits/", 2006, 1_700_000_100_000, 1_732_000_000_000, 1_735_300_004_000)
        private val e7 = entry(7, "Screenshot.png", "Private/", 2007, 1_735_000_000_007, 0, 1_735_300_005_000, inPrivate = true).copy(mime = "image/png", thumbnail = false)

        /** Listed as S3 lists them (ascending), numbered 1 and 3: number 2 is a gap. */
        val segments: List<Pair<String, ByteArray>> = run {
            val (first, second) = listOf(CloudKeys.hex(fixed("web-fixture segment a", 16)), CloudKeys.hex(fixed("web-fixture segment b", 16))).sorted()
            // The first has damaged lines (not JSON, a number as a text, a key twice), a newer format's line and a blank line; the second has rebuilt entries.
            val lines = String(CloudEntry.segment(1, listOf(e1, e2, e3, e5, e7)), Charsets.UTF_8).split('\n').toMutableList()
            lines.add(2, "  \r")
            lines.add(3, """{"id":"${e2.id}","n":""")
            lines.add(5, """{"id":"${e3.id}","n":"BAD.jpg","s":"5"}""")
            lines.add(6, """{"v":2,"id":"later","n":"FUTURE.jpg","s":"any"}""")
            lines.add("""{"id":"${e5.id}","n":"DUP.jpg","s":1,"s":2}""")
            val a = lines.joinToString("\n").toByteArray(Charsets.UTF_8)
            val b = CloudEntry.segment(
                3,
                listOf(
                    e1.copy(sha256 = null, atMs = 1_735_400_000_000),
                    e2.copy(name = "IMG_0002 copy.jpg"),
                    e3.copy(name = "IMG_00", folder = "", sha256 = null, rebuilt = true, atMs = 1_799_000_000_000),
                    e4.copy(rebuilt = true),
                    e6,
                ),
            )
            listOf(first to a, second to b)
        }

        fun sealedSegment(name: String) = sealSmall(master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(name)!!, segments.first { it.first == name }.second, "x/$name")

        /** What CloudSeal.seal makes, with a fixed salt (the format's test hook) instead of a fresh one. */
        private fun sealSmall(ikm: ByteArray, kind: Int, id: ByteArray, content: ByteArray, label: String): ByteArray {
            val fresh = CloudFormat.withSalt(ikm, kind, id, fixed("salt $label", CloudFormat.SALT))
            val out = ByteArrayOutputStream()
            SealingOutputStream(out, fresh.key, fresh.header, id, null, CloudFormat.chunkSize(kind), content.size.toLong()).apply {
                write(content)
                finishStream()
            }
            return out.toByteArray()
        }

        private fun sealOriginal(): ByteArray {
            val fresh = CloudFormat.withSalt(master, CloudFormat.KIND_ORIGINAL, originalId, fixed("salt o", CloudFormat.SALT))
            val block = CloudFormat.sealMeta(master, originalId, fresh.header, e1.blockJson())
            val out = ByteArrayOutputStream()
            SealingOutputStream(out, fresh.key, fresh.header, originalId, block, CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL), plain.size.toLong()).apply {
                write(plain)
                finishStream()
            }
            return out.toByteArray()
        }

        fun honest() = { from: Long, to: Long -> RangedAnswer(206, "bytes $from-$to/${original.size}", original.copyOfRange(from.toInt(), to.toInt() + 1)) }

        fun files(): Map<String, ByteArray> {
            val bucket = sortedMapOf(
                "repo.json" to repoJson,
                "k" to keyObject,
                "o/" + CloudKeys.hex(originalId) to original,
                "t/" + CloudKeys.hex(originalId) to thumb,
            )
            for ((name, _) in segments) bucket["x/$name"] = sealedSegment(name)
            return bucket.mapKeys { "bucket/" + it.key } + ("expected.json" to expected(bucket.keys.toList()).toString(1).toByteArray())
        }

        private fun json(e: CloudEntry) = JSONObject()
            .put("id", e.id).put("name", e.name).put("folder", e.folder).put("mime", e.mime).put("size", e.size).put("modifiedMs", e.modifiedMs)
            .put("takenMs", e.takenMs).put("width", e.width).put("height", e.height).put("privateFolder", e.privateFolder)
            .put("sha256", e.sha256 ?: JSONObject.NULL).put("thumbnail", e.thumbnail).put("atMs", e.atMs).put("rebuilt", e.rebuilt)

        private fun expected(listing: List<String>): JSONObject {
            val parsed = segments.map { (name, plain) -> name to CloudEntry.parseSegment(plain)!! }
            val built = IndexMerge.build(segments.map { it.first }, { n -> segments.first { it.first == n }.second }, 0, emptySet(), { false })
            val merged = CloudEntry.merge(parsed.flatMap { it.second.entries }).associateBy { it.id }
            val rows = built.rows
            val entries = JSONArray()
            for (i in 0 until rows.size) {
                entries.put(json(merged.getValue(rows.id(i))).put("older", JSONArray(rows.olderWhere(i).map { json(merged.getValue(it.id)) })))
            }
            val s = built.stats
            val block = CloudEntry.fromJson(Utf8.strict(CloudFormat.openMeta(master, originalId, original))!!)!!
            val ranges = JSONArray()
            for ((a, b) in listOf(0L to 99L, 1_048_000L to 1_049_000L, 1_048_576L to 1_048_576L, 2_000_000L to plain.size - 1L, 0L to plain.size - 1L)) {
                val got = CloudRanged.read(CloudKeys(master), originalId, original.copyOf(CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL)), a, b, honest())
                check(got.contentEquals(plain.copyOfRange(a.toInt(), b.toInt() + 1)))
                ranges.put(JSONObject().put("from", a).put("to", b).put("sha256", sha256Hex(got)))
            }
            return JSONObject()
                .put("code", code.text)
                .put("vaultCode", vault.text)
                .put("check", CloudRepo.check(code))
                .put("listing", JSONArray(listing))
                .put("original", JSONObject().put("id", e1.id).put("size", plain.size).put("objectLength", original.size).put("sha256", sha256Hex(plain)).put("block", json(block)).put("ranges", ranges))
                .put("thumbnail", JSONObject().put("id", e1.id).put("size", thumbPlain.size).put("sha256", sha256Hex(thumbPlain)))
                .put("segments", JSONArray(parsed.map { (name, seg) -> JSONObject().put("name", name).put("seq", seg.seq).put("entries", seg.entries.size).put("badLines", seg.malformed) }))
                .put("entries", entries)
                .put("stats", JSONObject().put("segments", s.segments).put("unreadable", s.unreadable).put("gaps", s.gaps).put("maxSeq", s.maxSeq).put("duplicateSeqs", s.duplicateSeqs).put("strays", s.strays).put("badLines", s.badLines))
                .put("idCheck", JSONObject().put("source", source).put("size", plain.size).put("modifiedMs", mod).put("id", e1.id))
        }
    }
}

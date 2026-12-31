package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudIndex
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudSeal
import com.markfoundry.sealedbucket.backup.cloud.IndexRead
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The library's merge against the one of version 1 (`CloudIndex.read()`): 500 random buckets, each with the same segments, read by both. The bucket holds what
 * goes wrong in practice and what only a bug would write: the same file in several segments with equal times, rebuilt entries, entries with and without a hash,
 * segments that replace others (themselves, ones that are not there), repeated and missing numbers, strays, lines of a newer format, damaged lines, a first line
 * that is no header, bytes that are not UTF-8, a changed byte, a segment sealed for another name, a cut object. Every count, and every entry (name, folder, hash, the
 * lot) through the library's own `entry` and `olderCopies`, must equal version 1's; the rows must be the entries folded and sorted as the design says.
 */
class LibraryIndexPropertyTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val reader by lazy { rig.reader() }

    @After
    fun stop() {
        reader.close()
        rig.close()
    }

    private class Bucket(val segments: Map<String, ByteArray>, val strays: Map<String, ByteArray>)

    private val hashes = listOf(LibraryKit.sha("a"), LibraryKit.sha("b"), LibraryKit.sha("c"))
    private val names = listOf("IMG_1.jpg", "IMG_2.jpg", "IMG_3.jpg", "VID_1.mp4")
    private val folders = listOf("DCIM/Camera/", "Pictures/")
    private val mimes = listOf("image/jpeg", "video/mp4", "image/png", "")

    private fun randomEntry(r: Random): CloudEntry {
        val n = r.nextInt(10)
        return LibraryKit.entry(
            n,
            name = names[r.nextInt(names.size)],
            folder = folders[r.nextInt(folders.size)],
            taken = listOf(0L, 5L, 5L, 7L, 9L)[r.nextInt(5)],
            size = r.nextLong(0, 5000),
            mod = r.nextLong(0, 4),
            at = r.nextLong(0, 5),
            mime = mimes[r.nextInt(mimes.size)],
            sha = if (r.nextBoolean()) null else hashes[r.nextInt(hashes.size)],
            thumbnail = r.nextBoolean(),
            isPrivate = r.nextInt(10) == 0,
            rebuilt = r.nextInt(7) == 0,
            width = r.nextInt(0, 5000),
            height = r.nextInt(0, 5000),
        )
    }

    private fun badLine(r: Random): String {
        val id = LibraryKit.id(r.nextInt(10))
        return listOf(
            "not json", "", "   ", """{"id":"zz","n":"x","s":1}""", """{"id":"$id","n":"x","s":"5"}""", """{"id":"$id","n":"x","s":-1}""",
            """{"v":2,"id":"$id","n":"x","s":1}""", """{"id":"$id","n":"x","s":1,"h256":""}""", """{"id":"$id","n":"x"}""", """{"id":"$id","n":"x","s":5.5}""",
        )[r.nextInt(10)]
    }

    private fun header(r: Random, seq: Int, replaces: List<Int>): String? = when (r.nextInt(100)) {
        in 0..5 -> null // no header at all: the first line is an entry
        in 6..8 -> """{"seg":2,"seq":$seq}"""
        in 9..10 -> """{"seg":1,"seq":0}"""
        11 -> """{"seg":1,"seq":$seq,"replaces":["a"]}"""
        12 -> "[1]"
        13 -> "garbage"
        else -> """{"seg":1,"seq":$seq,"replaces":${replaces.joinToString(",", "[", "]")}}"""
    }

    private fun bucket(seed: Int): Bucket {
        val r = Random(seed)
        val segments = LinkedHashMap<String, ByteArray>()
        repeat(r.nextInt(0, 12)) {
            val seq = r.nextInt(1, 9)
            val replaces = if (r.nextInt(4) == 0) List(r.nextInt(1, 4)) { r.nextInt(1, 10) } else emptyList()
            val lines = ArrayList<String>()
            repeat(r.nextInt(0, 7)) { lines += randomEntry(r).toJson() }
            if (r.nextInt(5) == 0) lines.add(r.nextInt(lines.size + 1), badLine(r))
            val head = header(r, seq, replaces)
            val text = (listOfNotNull(head) + lines).joinToString("\n")
            val plain = if (r.nextInt(20) == 0) text.toByteArray() + byteArrayOf(0xC0.toByte(), 0x80.toByte()) else text.toByteArray()
            val raw = r.nextBytes(16)
            val name = CloudRigNames.hex(raw)
            // What the bucket holds: sealed for this name, or changed, or sealed for another name, or cut short.
            var sealed = CloudSeal.seal(rig.master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(raw), plain)
            when (r.nextInt(100)) {
                in 0..7 -> sealed = sealed.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
                in 8..11 -> sealed = CloudSeal.seal(rig.master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(r.nextBytes(16)), plain)
                in 12..13 -> sealed = sealed.copyOf(r.nextInt(0, CloudFormat.HEADER + 4))
            }
            segments[name] = sealed
        }
        val strays = LinkedHashMap<String, ByteArray>()
        val someName = CloudRigNames.hex(r.nextBytes(16))
        val pool = listOf(".bzEmpty", someName.uppercase(), someName.dropLast(1), someName + "0", "$someName.bak", "sub/$someName", "")
        repeat(r.nextInt(0, 4)) { strays[pool[r.nextInt(pool.size)]] = r.nextBytes(40) }
        // An empty or repeated stray name is the same object: only the distinct ones count.
        strays.remove("")
        return Bucket(segments, strays)
    }

    private fun load(b: Bucket) {
        rig.server.requests.clear()
        LibraryBucket.clearSegments(rig)
        for ((n, bytes) in b.segments) rig.server.objects["x/$n"] = Stored(bytes, emptyMap())
        for ((n, bytes) in b.strays) rig.server.objects["x/$n"] = Stored(bytes, emptyMap())
    }

    private fun assertSameAsV1(seed: Int, b: Bucket): IndexRead {
        val where = "seed $seed"
        val v1: IndexRead = rig.index().read()
        val root = File(tmp.root, "cache$seed")
        val index = LibraryIndex(reader, SegmentCache(root, reader.stamp) { 10L shl 30 })
        val done = runBlocking { index.visit(allowMetered = false) } as LibraryIndex.Visit.Done
        val stats = done.stats

        // The counts.
        assertEquals("$where: segments", v1.segments, stats.segments)
        assertEquals("$where: unreadable", v1.unreadable, stats.unreadable)
        assertEquals("$where: gaps", v1.gaps.size, stats.gaps)
        assertEquals("$where: maxSeq", v1.maxSeq, stats.maxSeq)
        assertEquals("$where: duplicateSeqs", v1.duplicateSeqs, stats.duplicateSeqs)
        assertEquals("$where: strays", v1.strays, stats.strays)
        assertEquals("$where: badLines", v1.badLines, stats.badLines)
        assertEquals("$where: health", LibraryHealth(unreadable = v1.unreadable, gaps = v1.gaps.size, badLines = v1.badLines), done.health)

        // The rows: one per file (the same folder, name, size and bytes; an entry with no hash is a file of its own), the newest copy shown, sorted
        // by date taken with none last, the id breaking a tie.
        val expected = v1.entries
        val groups = expected.groupBy { if (it.sha256 == null) it.id else listOf(it.folder, it.name, it.size, it.sha256) }.values.map { g -> g.sortedWith(compareByDescending<CloudEntry> { it.modifiedMs }.thenByDescending { it.atMs }.thenBy { it.id }) }
        val shown = groups.sortedWith(compareBy<List<CloudEntry>>({ it[0].takenMs == 0L }, { -it[0].takenMs }, { it[0].id }))
        val rows = done.rows
        assertEquals("$where: rows", shown.size, rows.size)
        assertEquals("$where: entryCount", expected.size, rows.entryCount)
        assertEquals("$where: entryBytes", expected.sumOf { it.size }, rows.entryBytes)
        for ((i, g) in shown.withIndex()) {
            val e = g[0]
            val at = "$where row $i"
            assertEquals("$at id", e.id, rows.id(i))
            assertEquals("$at taken", e.takenMs, rows.takenMs(i))
            assertEquals("$at size", e.size, rows.sizeBytes(i))
            assertEquals("$at mime", e.mime, rows.mime(i))
            assertEquals("$at video", e.mime.startsWith("video/"), rows.isVideo(i))
            assertEquals("$at width", e.width, rows.width(i))
            assertEquals("$at height", e.height, rows.height(i))
            assertEquals("$at private", e.privateFolder, rows.isPrivate(i))
            assertEquals("$at thumb", e.thumbnail, rows.hasThumb(i))
            assertEquals("$at older", g.size - 1, rows.olderCount(i))
            assertEquals("$at index", i, rows.indexOf(e.id))
            // The whole entry as version 1 merges it, read back through the library: name, folder, hash and the rest.
            assertEquals("$at entry", e, runBlocking { index.entry(e.id) })
            assertEquals("$at older copies", g.drop(1), runBlocking { index.olderCopies(e.id) })
            for (o in g.drop(1)) assertEquals("$at older entry", o, runBlocking { index.entry(o.id) })
        }
        // No server request wrote anything, and no stray was ever asked for.
        assertEquals(emptyList<Any>(), LibraryBucket.writes(rig))
        val asked = rig.server.requests.filter { it.method == "GET" && it.key.startsWith("x/") }.map { it.key.removePrefix("x/") }.toSet()
        assertTrue("$where: a stray was fetched: ${asked.filter { it !in b.segments }}", asked.all { it in b.segments })
        // What is on the disk is what the bucket holds, sealed.
        for ((n, bytes) in b.segments) {
            val f = File(root, "x/$n")
            if (f.exists()) assertTrue("$where: a saved copy is the bucket's own bytes", bytes.contentEquals(f.readBytes()))
        }
        return v1
    }

    @Test
    fun fiveHundredRandomBucketsAreReadAsVersionOneReadsThem() {
        var withEntries = 0
        var withDamage = 0
        for (seed in 1..500) {
            val b = bucket(seed)
            load(b)
            val v1 = assertSameAsV1(seed, b)
            if (v1.entries.isNotEmpty()) withEntries++
            if (v1.unreadable > 0 || v1.badLines > 0 || v1.gaps.isNotEmpty() || v1.duplicateSeqs > 0) withDamage++
        }
        // The generator must reach what it is for: buckets that hold something, and buckets that are damaged.
        assertTrue("buckets with entries: $withEntries", withEntries > 300)
        assertTrue("damaged buckets: $withDamage", withDamage > 250)
    }

    /** Hex of a segment's 16 name bytes (as the bucket names them). */
    private object CloudRigNames {
        fun hex(raw: ByteArray) = raw.joinToString("") { "%02x".format(it) }
    }
}

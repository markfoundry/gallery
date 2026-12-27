package com.markfoundry.gallery.backup.cloud

import java.io.ByteArrayOutputStream
import javax.crypto.Cipher
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * What a reader written from docs/CLOUD_BACKUP.md refuses, and this one must too: wrong types and wrong shapes are damage, never coerced (Android's
 * `org.json` turns a number into a string and may read a JSON null as the text "null", and the JVM's does not, so the cases are written out), a segment
 * without its header is unreadable, a replaced segment is not read, a rebuilt entry never beats a full one, and a block or an object that no writer makes is refused.
 */
class CloudStrictnessTest {
    private val master = ByteArray(32) { (it * 5 + 3).toByte() }
    private val keys = CloudKeys(master)
    private val id = keys.id("DCIM/IMG_1.jpg", 10, 1_700_000_000_000)
    private val hexId = CloudKeys.hex(id)

    private fun entry() = CloudEntry(hexId, "IMG_1.jpg", "DCIM/", "image/jpeg", 10, 1_700_000_000_000, 1_699_999_999_000, 4000, 3000, false, null, true, 1_735_300_000_000)

    private fun line(change: JSONObject.() -> Unit) = JSONObject(entry().toJson()).also(change).toString()

    // ------------------------------------------------------------------------------------------------------ one line

    @Test
    fun aLineWhoseFieldIsOfTheWrongJsonTypeIsDamageNeverCoerced() {
        val numberForText = listOf("id", "n", "d", "m").map { key -> key to line { put(key, 12345) } }
        val nullForText = listOf("id", "n", "d", "m").map { key -> key to line { put(key, JSONObject.NULL) } }
        val textForNumber = listOf("s", "mod", "t", "w", "h", "at").map { key -> key to line { put(key, "123") } }
        val floatForNumber = listOf("s", "mod", "t", "w", "h", "at").map { key -> key to line { put(key, 5.5) } }
        val textForFlag = listOf("p", "th", "rb").map { key -> key to line { put(key, "true") } }
        val numberForFlag = listOf("p", "th").map { key -> key to line { put(key, 1) } }
        for ((key, text) in numberForText + nullForText + textForNumber + floatForNumber + textForFlag + numberForFlag) {
            assertTrue("$key: $text", CloudEntry.parseLine(text) === CloudEntry.Companion.Line.Malformed)
        }
        // The version is an integer too, and a hash is text (a JSON null is still "no hash").
        assertTrue(CloudEntry.parseLine(line { put("v", "1") }) === CloudEntry.Companion.Line.Malformed)
        assertTrue(CloudEntry.parseLine(line { put("h256", 5) }) === CloudEntry.Companion.Line.Malformed)
        assertNull(CloudEntry.fromJson(line { put("h256", JSONObject.NULL) })!!.sha256)
        // A missing required field is damage; a missing optional one is its default.
        assertTrue(CloudEntry.parseLine(line { remove("s") }) === CloudEntry.Companion.Line.Malformed)
        assertTrue(CloudEntry.parseLine(line { put("s", -1) }) === CloudEntry.Companion.Line.Malformed)
        val bare = CloudEntry.fromJson(JSONObject().put("id", hexId).put("n", "a").put("s", 3).toString())!!
        assertEquals(CloudEntry(hexId, "a", "", "", 3, 0, 0, 0, 0, false, null, false, 0), bare)
        // A line of a newer format is skipped whatever its fields look like.
        assertTrue(CloudEntry.parseLine("""{"v":2,"id":5,"n":null}""") === CloudEntry.Companion.Line.Newer)
    }

    @Test
    fun anIdIs64CharactersOfLowerCaseHexAndNothingElse() {
        for (bad in listOf(hexId.uppercase(), hexId.dropLast(1), hexId + "0", "g" + hexId.drop(1), "", " $hexId")) {
            assertTrue("[$bad]", CloudEntry.parseLine(line { put("id", bad) }) === CloudEntry.Companion.Line.Malformed)
        }
        assertEquals(hexId, CloudEntry.fromJson(entry().toJson())!!.id)
    }

    // --------------------------------------------------------------------------------------------------------- segments

    private fun segment(header: String, vararg lines: String) = (header + "\n" + lines.joinToString("\n")).toByteArray()

    @Test
    fun aSegmentWithoutAValidFirstLineIsUnreadableAndItsLinesAreNotTakenForEntries() {
        val e = entry().toJson()
        val bad = listOf(
            """{"seg":1}""", """{"seq":3}""", """{"seg":2,"seq":3}""", """{"seg":"1","seq":3}""", """{"seg":1.0,"seq":3}""", """{"seg":null,"seq":3}""",
            """{"seg":1,"seq":0}""", """{"seg":1,"seq":-2}""", """{"seg":1,"seq":"3"}""", """{"seg":1,"seq":3.5}""", """{"seg":1,"seq":99999999999}""",
            """{"seg":1,"seq":3,"replaces":"1"}""", """{"seg":1,"seq":3,"replaces":["1"]}""", """{"seg":1,"seq":3,"replaces":[0]}""", """{"seg":1,"seq":3,"replaces":[1.5]}""", """{"seg":1,"seq":3,"replaces":{"a":1}}""",
            "not json", "[1]", "",
        )
        for (h in bad) assertNull("[$h]", CloudEntry.parseSegment(segment(h, e)))
        // An entry as the first line is no header, and a header that comes second is not looked for.
        assertNull(CloudEntry.parseSegment(segment(e, e)))
        assertNull(CloudEntry.parseSegment(segment(e, """{"seg":1,"seq":3}""", e)))
        assertNull(CloudEntry.parseSegment(ByteArray(0)))
        assertNull(CloudEntry.parseSegment("\n\n  \n".toByteArray()))
    }

    @Test
    fun theHeaderIsTheFirstNonBlankLineAndBlankLinesAnywhereElseAreIgnored() {
        val a = entry()
        val b = a.copy(id = "b".repeat(64))
        val seg = CloudEntry.parseSegment("\n  \n{\"seg\":1,\"seq\":4}\n\n${a.toJson()}\n \n\n${b.toJson()}\n\n".toByteArray())!!
        assertEquals(4, seg.seq)
        assertEquals(emptyList<Int>(), seg.replaces)
        assertEquals(listOf(a, b), seg.entries)
        assertEquals(0, seg.malformed)
    }

    @Test
    fun theGoodLinesOfASegmentWithDamagedLinesAreKeptAndTheDamageIsCounted() {
        val a = entry()
        val seg = CloudEntry.parseSegment(segment("""{"seg":1,"seq":2}""", a.toJson(), "not json", line { put("n", 5) }, JSONObject(a.toJson()).put("id", "c".repeat(64)).toString(), """{"v":2,"x":1}"""))!!
        assertEquals(2, seg.entries.size)
        assertEquals("a line of a newer format is skipped on purpose and is not damage", 2, seg.malformed)
    }

    // ------------------------------------------------------------------------------------------ the bucket's own segments

    private fun withIndex(block: (rig: CloudRig) -> Unit) {
        val dir = java.nio.file.Files.createTempDirectory(java.io.File("build").also { it.mkdirs() }.toPath(), "strict").toFile()
        val rig = CloudRig(dir)
        try {
            rig.writeRepo()
            block(rig)
        } finally {
            rig.close()
            dir.deleteRecursively()
        }
    }

    private fun CloudRig.putSegment(name: String, plain: ByteArray) {
        server.objects["x/$name"] = com.markfoundry.gallery.net.FakeS3Server.Stored(CloudSeal.seal(master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(name)!!, plain), emptyMap())
    }

    private fun e(n: Int) = entry().copy(id = "%064x".format(n), name = "IMG_$n.jpg")

    @Test
    fun aSegmentWithNoHeaderLeavesAGapAndIsCountedNotReadAsEntriesWithNoNumber() = withIndex { rig ->
        rig.putSegment("0".repeat(31) + "1", CloudEntry.segment(1, listOf(e(1))))
        rig.putSegment("0".repeat(31) + "2", CloudEntry.lines(listOf(e(2)))) // an entry list with no header
        rig.putSegment("0".repeat(31) + "3", CloudEntry.segment(3, listOf(e(3))))
        val read = rig.index().read()
        assertEquals(listOf(1, 3), read.entries.map { it.id }.map { it.toInt(16) }.sorted())
        assertEquals(1, read.unreadable)
        assertEquals("the number 2 is nowhere", listOf(2), read.gaps)
    }

    @Test
    fun aSegmentWhoseNumberAnotherSegmentReplacesIsNotReadAndItsNumberIsNotAGap() = withIndex { rig ->
        rig.putSegment("0".repeat(31) + "1", CloudEntry.segment(1, listOf(e(1), e(2))))
        rig.putSegment("0".repeat(31) + "2", CloudEntry.segment(2, listOf(e(3))))
        // A hand-made segment 3 that stands in for 1 and 2 with a single entry (a later format's compaction): their entries are not merged in.
        rig.putSegment("0".repeat(31) + "3", CloudEntry.segment(3, listOf(e(9)), replaces = listOf(1, 2)))
        val read = rig.index().read()
        assertEquals(listOf(9), read.entries.map { it.id.toInt(16) })
        assertEquals(emptyList<Int>(), read.gaps)
        assertEquals(3, read.maxSeq)
        // The numbers a segment replaces need not be there at all: they are no gap.
        rig.server.objects.remove("x/" + "0".repeat(31) + "1")
        rig.server.objects.remove("x/" + "0".repeat(31) + "2")
        assertEquals(emptyList<Int>(), rig.index().read().gaps)
        assertEquals(listOf(9), rig.index().read().entries.map { it.id.toInt(16) })
    }

    @Test
    fun aSegmentThatListsItsOwnNumberAsReplacedStillStands() = withIndex { rig ->
        rig.putSegment("0".repeat(31) + "1", CloudEntry.segment(1, listOf(e(1)), replaces = listOf(1)))
        assertEquals(listOf(1), rig.index().read().entries.map { it.id.toInt(16) })
    }

    @Test
    fun twoSegmentsWithOneNumberAreBothReadAndTheDuplicateIsCounted() = withIndex { rig ->
        rig.putSegment("0".repeat(31) + "1", CloudEntry.segment(1, listOf(e(1))))
        rig.putSegment("0".repeat(31) + "2", CloudEntry.segment(1, listOf(e(2))))
        val read = rig.index().read()
        assertEquals(listOf(1, 2), read.entries.map { it.id.toInt(16) }.sorted())
        assertEquals(1, read.duplicateSeqs)
        assertEquals(0, rig.index().let { rig.putSegment("0".repeat(31) + "3", CloudEntry.segment(2, listOf(e(3)))); it.read().let { r -> r.duplicateSeqs - 1 } })
    }

    @Test
    fun aSegmentNamedInUpperCaseHexIsNotASegmentName() = withIndex { rig ->
        rig.putSegment("0".repeat(31) + "1", CloudEntry.segment(1, listOf(e(1))))
        val upper = "ABCDEF" + "0".repeat(26)
        rig.server.objects["x/$upper"] = com.markfoundry.gallery.net.FakeS3Server.Stored(ByteArray(80), emptyMap())
        rig.server.objects["x/.bzEmpty"] = com.markfoundry.gallery.net.FakeS3Server.Stored(ByteArray(0), emptyMap())
        val read = rig.index().read()
        assertEquals("a warning, not damage: the list of files is not incomplete for a stray file", 0, read.unreadable)
        assertEquals(2, read.strays)
        assertEquals("the name is looked at before any read", emptyList<String>(), rig.server.requests("GET").map { it.key }.filter { it == "x/$upper" || it == "x/.bzEmpty" })
        assertEquals(listOf(1), read.entries.map { it.id.toInt(16) })
        assertNull(CloudIndex.segmentId(upper))
        assertNull(CloudIndex.segmentId("g" + "0".repeat(31)))
        assertNull(CloudIndex.segmentId("0".repeat(30)))
    }

    // ------------------------------------------------------------------------------------------------- a rebuilt entry

    @Test
    fun aFullEntryAlwaysBeatsARebuiltOneWhateverTheirTimes() {
        val full = entry().copy(atMs = 100, sha256 = "ab".repeat(32))
        val cut = entry().copy(atMs = 900, name = "IMG_", folder = "", rebuilt = true)
        for (order in listOf(listOf(full, cut), listOf(cut, full))) {
            val merged = CloudEntry.merge(order).single()
            assertEquals("IMG_1.jpg", merged.name)
            assertEquals("ab".repeat(32), merged.sha256)
            assertFalse(merged.rebuilt)
        }
        // With nothing else, the rebuilt entry stands, and it says what it is.
        assertTrue(CloudEntry.merge(listOf(cut)).single().rebuilt)
        assertTrue(JSONObject(cut.toJson()).getBoolean("rb"))
        assertFalse("a full entry carries no mark", JSONObject(full.toJson()).has("rb"))
        assertEquals(cut, CloudEntry.fromJson(cut.toJson()))
        // Of two rebuilt ones the later stands.
        assertEquals(900L, CloudEntry.merge(listOf(cut.copy(atMs = 5), cut)).single().atMs)
    }

    // ------------------------------------------------------------------------------------------------- the metadata block

    /** A block as a writer would make it, but with [padding] after the JSON instead of zeros. */
    private fun blockWith(header: ByteArray, json: ByteArray, padding: (Int) -> Byte): ByteArray {
        val plain = ByteArray(CloudFormat.META_PLAIN) { padding(it) }
        plain[0] = (json.size ushr 8).toByte()
        plain[1] = json.size.toByte()
        json.copyInto(plain, 2)
        val key = CloudFormat.metaKey(master, CloudFormat.KIND_ORIGINAL, id, header.copyOfRange(8, CloudFormat.HEADER))
        return CloudFormat.gcm(Cipher.ENCRYPT_MODE, key, ByteArray(12), "gcb1/meta".toByteArray() + CloudFormat.aad(header, id)).doFinal(plain)
    }

    @Test
    fun aMetadataBlockWhosePaddingIsNotAllZeroIsRefused() {
        val fresh = CloudFormat.withSalt(master, CloudFormat.KIND_ORIGINAL, id, ByteArray(16) { 9 })
        val json = entry().blockJson()
        val good = CloudFormat.sealMeta(master, id, fresh.header, json)
        assertArrayEquals(json, CloudFormat.openMeta(master, id, fresh.header + good))
        // Writers pad with zeros: a block with anything else after the JSON (data smuggled in, or a different writer's habit) is not one of ours.
        for (at in listOf(2 + json.size, 2 + json.size + 100, CloudFormat.META_PLAIN - 1)) {
            val tainted = blockWith(fresh.header, json) { if (it == at) 1 else 0 }
            try {
                CloudFormat.openMeta(master, id, fresh.header + tainted)
                fail("padding that is not zero at $at was accepted")
            } catch (_: CloudCryptoException) {
            }
        }
        assertArrayEquals(json, CloudFormat.openMeta(master, id, fresh.header + blockWith(fresh.header, json) { 0 }))
    }

    // ------------------------------------------------------------------------------------------------------- the chunks

    @Test
    fun aFullChunkFollowedByAnEmptyLastChunkIsNotCanonicalAndIsRefused() {
        val chunk = CloudFormat.chunkSize(CloudFormat.KIND_THUMB)
        val fresh = CloudFormat.withSalt(master, CloudFormat.KIND_THUMB, id, ByteArray(16) { 4 })
        val aad = CloudFormat.aad(fresh.header, id)
        val data = ByteArray(chunk) { (it % 251).toByte() }
        fun seal(content: ByteArray, counter: Long, last: Boolean) = CloudFormat.gcm(Cipher.ENCRYPT_MODE, fresh.key, CloudFormat.nonce(counter, last), aad).doFinal(content)
        // What a writer makes for exactly one chunk of content: that chunk, flagged last.
        assertArrayEquals(data, OpeningInputStream(seal(data, 0, true).inputStream(), fresh.key.copyOf(), fresh.header, id, chunk).readBytes())
        // What no writer makes: the same chunk not flagged, then an empty last chunk.
        val padded = seal(data, 0, false) + seal(ByteArray(0), 1, true)
        try {
            OpeningInputStream(padded.inputStream(), fresh.key.copyOf(), fresh.header, id, chunk).readBytes()
            fail("an empty last chunk after a full one was accepted")
        } catch (_: CloudCryptoException) {
        }
        // An empty content is one empty chunk, and that stays valid.
        assertEquals(0, OpeningInputStream(seal(ByteArray(0), 0, true).inputStream(), fresh.key.copyOf(), fresh.header, id, chunk).readBytes().size)
        // A longer object still ends in a last chunk with a byte or more.
        val two = seal(data, 0, false) + seal(byteArrayOf(7), 1, true)
        assertEquals(chunk + 1, OpeningInputStream(two.inputStream(), fresh.key.copyOf(), fresh.header, id, chunk).readBytes().size)
    }

    @Test
    fun theWholeObjectRoundTripsAcrossTheChunkBoundariesAWriterMakes() {
        val chunk = CloudFormat.chunkSize(CloudFormat.KIND_THUMB)
        for (n in listOf(0, 1, chunk - 1, chunk, chunk + 1, 2 * chunk, 2 * chunk + 5)) {
            val fresh = CloudFormat.withSalt(master, CloudFormat.KIND_THUMB, id, ByteArray(16) { 4 })
            val out = ByteArrayOutputStream()
            val stream = SealingOutputStream(out, fresh.key.copyOf(), fresh.header, id, null, chunk, n.toLong())
            val data = ByteArray(n) { (it % 253).toByte() }
            stream.write(data)
            stream.finishStream()
            val sealed = out.toByteArray()
            val body = sealed.copyOfRange(CloudFormat.HEADER, sealed.size)
            assertArrayEquals("$n bytes", data, OpeningInputStream(body.inputStream(), fresh.key.copyOf(), fresh.header, id, chunk).readBytes())
        }
    }

    @Test
    fun aContentRangeIsAcceptedInTheSpellingsTheSpecNames() {
        assertTrue(contentRangeIs("bytes 0-2087/5000", 0, 2087, 5000))
        assertTrue("the unit is case-insensitive in HTTP and surrounding spaces are not part of the value", contentRangeIs("  Bytes   0-2087/5000 ", 0, 2087, 5000))
        for (bad in listOf("bytes 0-2087/*", "bytes 0-2088/5000", "bytes 1-2087/5000", "bytes 0-2087/5001", "items 0-2087/5000", "bytes=0-2087/5000", "bytes 0-2087", "bytes -1-5/10", "bytes 0 - 2087/5000", "")) {
            assertFalse("[$bad]", contentRangeIs(bad, 0, 2087, 5000))
        }
        assertFalse(contentRangeIs(null, 0, 2087, 5000))
    }
}

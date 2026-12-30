package com.markfoundry.sealedbucket.backup.cloud

import java.io.ByteArrayOutputStream
import javax.crypto.Cipher
import com.markfoundry.sealedbucket.oracle.diff.OldReaders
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

    private val malformed = CloudEntry.Companion.Line.Malformed

    private fun base() = JSONObject().put("id", hexId).put("n", "a").put("s", 3)

    /**
     * Android's parser stores a number as an `Int`, a `Long` or a `Double`; the JVM library the tests parse with also makes a `BigDecimal` or a `BigInteger`, so a
     * test that parses text never sees the `Double` the app sees. These objects **hold** the types, so what the type checks do with each is what they did on the phone.
     * Since stage 1b the package reads the text in Rust and has no such step: the objects are read by the oracle's copy of the Kotlin reader ([OldReaders]), and
     * [aNumberWrittenAsAnythingButAWholeNumberIsDamageInTheReader] holds the package to the same rules on the texts that make these types.
     */
    @Test
    fun aNumberThatIsNotAnIntOrALongIsDamageWhateverTypeAParserStoresItAs() {
        val notWhole = listOf<Any>(5.5, 5.0, 5.5f, java.math.BigDecimal("5"), java.math.BigInteger.TEN, java.lang.Double.valueOf(1e20), "5", true)
        for (key in listOf("s", "mod", "t", "w", "h", "at", "v")) {
            for (value in notWhole) {
                val o = base().put(key, value)
                assertEquals("$key = $value (${value.javaClass.simpleName})", "D", OldReaders.entryOf(o))
            }
            if (key != "v") for (value in listOf<Any>(5, 5L)) assertEquals("$key = $value", "E", OldReaders.entryOf(base().put(key, value)))
        }
        for (key in listOf("p", "th", "rb")) {
            for (value in listOf<Any>(1, 0L, 1.0, "true", java.math.BigDecimal.ONE)) assertEquals("$key = $value", "D", OldReaders.entryOf(base().put(key, value)))
            assertEquals("E", OldReaders.entryOf(base().put(key, true)))
        }
        // The fields that are text: a number, a null or a flag is damage.
        for (key in listOf("id", "n", "d", "m")) for (value in listOf<Any>(5, 5.5, true, JSONObject.NULL)) assertEquals("$key = $value", "D", OldReaders.entryOf(base().put(key, value)))
    }

    /**
     * The texts a parser makes those types from (a fraction, an exponent, a number past a `Long`, a string, a flag, a null), in every field: the package's reader
     * (Rust since stage 1b) reads each as damage, and a whole number or a flag where one belongs as an entry.
     */
    @Test
    fun aNumberWrittenAsAnythingButAWholeNumberIsDamageInTheReader() {
        fun read(key: String, text: String): CloudEntry.Companion.Line {
            val fields = linkedMapOf("id" to "\"$hexId\"", "n" to "\"a\"", "s" to "3").also { it[key] = text }
            return CloudEntry.parseLine(fields.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" })
        }
        val notWhole = listOf("5.5", "5.0", "5e0", "5E0", "50e-1", "1e20", "1.0E20", "99999999999999999999", "-0.0", "\"5\"", "true", "null")
        for (key in listOf("s", "mod", "t", "w", "h", "at", "v")) {
            for (text in notWhole) assertTrue("$key = $text", read(key, text) === malformed)
            // -0 is 0, as Android's org.json read it (the JVM's stored a Double: class C2 of the parsers differential).
            if (key != "v") for (text in listOf("5", "0", "-0")) assertTrue("$key = $text", read(key, text) is CloudEntry.Companion.Line.Entry)
        }
        for (key in listOf("p", "th", "rb")) {
            for (text in listOf("1", "0", "1.0", "1e0", "\"true\"", "null")) assertTrue("$key = $text", read(key, text) === malformed)
            assertTrue(read(key, "true") is CloudEntry.Companion.Line.Entry)
        }
        for (key in listOf("id", "n", "d", "m")) for (text in listOf("5", "5.5", "true", "null")) assertTrue("$key = $text", read(key, text) === malformed)
        for (n in listOf("2147483648", "-2147483649", "1e3")) assertTrue("w = $n", read("w", n) === malformed)
    }

    @Test
    fun aMarkerVersionPastIntIsANewerOneAndNeverDamage() {
        for (v in listOf<Any>(3_000_000_000L, Long.MAX_VALUE, java.math.BigInteger("99999999999999999999"))) {
            assertEquals("$v", Int.MAX_VALUE, CoreKit.repoOf(JSONObject().put("gcb", v))?.version)
        }
        assertNull(CoreKit.repoOf(JSONObject().put("gcb", -3_000_000_000L)))
        assertNull(CoreKit.repoOf(JSONObject().put("gcb", java.math.BigInteger("-99999999999999999999"))))
        assertEquals(Int.MAX_VALUE, CloudRepo.markerVersion("""{"gcb":99999999999999999999}""".toByteArray()))
        assertEquals("a version the strict reader cannot parse is still read from the field", 2, CloudRepo.markerVersion("\uFEFF{\"gcb\":2}".toByteArray()))
        assertEquals(1, CloudRepo.markerVersion("""{"gcb":1,"gcb":1}""".toByteArray()))
        assertNull("no version said", CloudRepo.markerVersion("garbage".toByteArray()))
        assertTrue(CloudRepo.isNewer("""{"gcb":2}""".toByteArray()) && !CloudRepo.isNewer("""{"gcb":1}""".toByteArray()) && !CloudRepo.isNewer("garbage".toByteArray()))
    }

    @Test
    fun aSegmentHeaderAndAMarkerWithNumbersThatAreNotWholeAreNotRead() {
        // The JSONObject step of the Kotlin reader, in the oracle's copy (see aNumberThatIsNotAnIntOrALongIsDamageWhateverTypeAParserStoresItAs).
        assertEquals(2 to emptyList<Int>(), OldReaders.segmentHeader(JSONObject().put("seg", 1).put("seq", 2)))
        assertEquals(2 to listOf(1), OldReaders.segmentHeader(JSONObject().put("seg", 1L).put("seq", 2L).put("replaces", org.json.JSONArray(listOf(1)))))
        for (bad in listOf<Any>(2.0, 2.5, java.math.BigDecimal("2"), "2", 0, -1, 2_147_483_648L)) assertNull("seq $bad", OldReaders.segmentHeader(JSONObject().put("seg", 1).put("seq", bad)))
        for (bad in listOf<Any>(1.0, 2, "1", true)) assertNull("seg $bad", OldReaders.segmentHeader(JSONObject().put("seg", bad).put("seq", 2)))
        for (bad in listOf<Any>(1.5, java.math.BigDecimal.ONE, "1", 0)) assertNull("replaces $bad", OldReaders.segmentHeader(JSONObject().put("seg", 1).put("seq", 2).put("replaces", org.json.JSONArray(listOf(bad)))))
        assertNull(OldReaders.segmentHeader(JSONObject().put("seg", 1).put("seq", 2).put("replaces", 5)))
        // The same as text, through the package's reader (Rust since stage 1b).
        fun seg(head: String) = CloudEntry.parseSegment(head.toByteArray())
        assertEquals(2, seg("""{"seg":1,"seq":2}""")?.seq)
        assertEquals(listOf(1), seg("""{"seg":1,"seq":2,"replaces":[1]}""")?.replaces)
        for (bad in listOf("2.0", "2.5", "2e0", "\"2\"", "0", "-1", "2147483648")) assertNull("seq $bad", seg("""{"seg":1,"seq":$bad}"""))
        for (bad in listOf("1.0", "2", "\"1\"", "true", "1e0")) assertNull("seg $bad", seg("""{"seg":$bad,"seq":2}"""))
        for (bad in listOf("1.5", "1e0", "\"1\"", "0")) assertNull("replaces $bad", seg("""{"seg":1,"seq":2,"replaces":[$bad]}"""))
        assertNull(seg("""{"seg":1,"seq":2,"replaces":5}"""))
        assertEquals(CloudRepo.Repo(1, "x"), CoreKit.repoOf(JSONObject().put("gcb", 1).put("check", "x")))
        for (bad in listOf<Any>(1.0, 1.5, java.math.BigDecimal.ONE, "1", true)) assertNull("gcb $bad", CoreKit.repoOf(JSONObject().put("gcb", bad).put("check", "x")))
        assertNull("a check that is not text is no check", CoreKit.repoOf(JSONObject().put("gcb", 1).put("check", 5))?.check)
    }

    /**
     * Android's `org.json` reads what the library the tests use refuses, or reads it differently: these texts are damage on every platform because they are not
     * strict JSON ([StrictJson]), not because of the parser that happens to read them. Spec section 5: **only strict JSON is accepted** (RFC 8259, no key twice).
     */
    @Test
    fun aTextThatIsNotStrictJsonIsDamageInALineAHeaderAndAMarkerWhateverAParserWouldMakeOfIt() {
        fun entryText(sValue: String) = """{"id":"$hexId","n":"a","s":$sValue}"""
        val quirks = listOf(
            "octal" to entryText("010"), "hex" to entryText("0x10"), "plus sign" to entryText("+3"), "leading dot" to entryText(".5"), "trailing dot" to entryText("3."),
            "leading zeros" to entryText("00"), "bare word" to entryText("three"), "bare key" to """{id:"$hexId","n":"a","s":3}""", "single quotes" to """{'id':'$hexId','n':'a','s':3}""",
            "semicolon" to """{"id":"$hexId";"n":"a";"s":3}""", "arrow" to """{"id"=>"$hexId","n":"a","s":3}""", "equals" to """{"id"="$hexId","n":"a","s":3}""",
            "line comment" to entryText("3") + " // c", "block comment" to """{"id":"$hexId",/* c */"n":"a","s":3}""", "hash comment" to entryText("3") + " # c",
            "trailing comma" to """{"id":"$hexId","n":"a","s":3,}""", "key twice" to """{"id":"$hexId","n":"a","s":3,"s":4}""", "key twice by escape" to """{"id":"$hexId","n":"a","s":3,"\u0073":4}""",
            "control character in a string" to "{\"id\":\"$hexId\",\"n\":\"a\tb\",\"s\":3}", "NaN" to entryText("NaN"), "Infinity" to entryText("Infinity"),
            "text after the object" to entryText("3") + " x", "two objects" to entryText("3") + entryText("4"), "empty" to "", "unterminated" to """{"id":"$hexId","n":"a","s":3""",
            "unterminated string" to """{"id":"$hexId","n":"a,"s":3}""", "bad escape" to """{"id":"$hexId","n":"\q","s":3}""", "short unicode escape" to """{"id":"$hexId","n":"\u12","s":3}""",
        )
        for ((what, text) in quirks) {
            assertTrue("$what: $text", CloudEntry.parseLine(text) === malformed)
        }
        // The same kinds of text where a segment's header should be (a header-shaped line, so only the quirk can make it unreadable).
        val headers = listOf(
            "single quotes" to "{'seg':1,'seq':2}", "bare key" to "{seg:1,\"seq\":2}", "semicolon" to "{\"seg\":1;\"seq\":2}", "trailing comma" to "{\"seg\":1,\"seq\":2,}",
            "line comment" to "{\"seg\":1,\"seq\":2} // c", "block comment" to "{\"seg\":1,/* c */\"seq\":2}", "text after" to "{\"seg\":1,\"seq\":2} x", "key twice" to "{\"seg\":1,\"seq\":2,\"seq\":3}",
            "bare word" to "{\"seg\":1,\"seq\":2,\"replaces\":none}", "unterminated" to "{\"seg\":1,\"seq\":2",
        )
        for ((what, text) in headers) assertNull("$what as a header", CloudEntry.parseSegment((text + "\n" + entryText("3")).toByteArray()))
        assertEquals("a strict header of the same shape is read", 2, CloudEntry.parseSegment(("{\"seg\":1,\"seq\":2}\n" + entryText("3")).toByteArray())!!.seq)
        // The same quirks in a header's number and in a marker.
        for (n in listOf("010", "0x10", "+2", "two")) {
            assertNull("header seq $n", CloudEntry.parseSegment("""{"seg":1,"seq":$n}""".toByteArray()))
            assertNull("marker gcb $n", CloudRepo.parseRepo("""{"gcb":$n,"check":"x"}""".toByteArray()))
        }
        for (text in listOf("""{"gcb":1,"gcb":1,"check":"x"}""", """{gcb:1,"check":"x"}""", """{'gcb':1}""", """{"gcb":1,"check":"x",}""", """{"gcb":1} // c""", "\u0000")) assertNull(text, CloudRepo.parseRepo(text.toByteArray()))
        assertNull("a header with a key twice", CloudEntry.parseSegment("""{"seg":1,"seq":2,"seq":3}""".toByteArray()))
        // What is strict JSON is read as before: white space around, escapes, any key order, a number written with an exponent is a number that is not whole.
        assertEquals(3L, (CloudEntry.parseLine(" \n" + entryText("3") + "\t") as CloudEntry.Companion.Line.Entry).entry.size)
        assertEquals("A", (CloudEntry.parseLine("""{"id":"$hexId","n":"\u0041","s":3}""") as CloudEntry.Companion.Line.Entry).entry.name)
        assertEquals(0L, (CloudEntry.parseLine(entryText("0")) as CloudEntry.Companion.Line.Entry).entry.size)
        assertTrue(CloudEntry.parseLine(entryText("1e2")) === malformed)
        assertTrue(CloudEntry.parseLine(entryText("3.0")) === malformed)
        assertEquals(CloudRepo.Repo(1, "x"), CloudRepo.parseRepo(""" { "check" : "x" , "gcb" : 1 } """.toByteArray()))
        // Nesting past the limit is refused (no stack of a hostile depth).
        assertFalse(StrictJson.isValid("[".repeat(StrictJson.MAX_DEPTH + 2) + "]".repeat(StrictJson.MAX_DEPTH + 2)))
        assertTrue(StrictJson.isValid("[".repeat(StrictJson.MAX_DEPTH) + "]".repeat(StrictJson.MAX_DEPTH)))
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
        server.objects["x/$name"] = com.markfoundry.sealedbucket.net.FakeS3Server.Stored(CloudSeal.seal(master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(name)!!, plain), emptyMap())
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
        rig.server.objects["x/$upper"] = com.markfoundry.sealedbucket.net.FakeS3Server.Stored(ByteArray(80), emptyMap())
        rig.server.objects["x/.bzEmpty"] = com.markfoundry.sealedbucket.net.FakeS3Server.Stored(ByteArray(0), emptyMap())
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
        val key = CoreKit.metaKey(master, CloudFormat.KIND_ORIGINAL, id, header.copyOfRange(8, CloudFormat.HEADER))
        return JcaKit.gcm(Cipher.ENCRYPT_MODE, key, ByteArray(12), "gcb1/meta".toByteArray() + JcaKit.aad(header, id)).doFinal(plain)
    }

    @Test
    fun aMetadataBlockWhosePaddingIsNotAllZeroIsRefused() {
        val fresh = CoreKit.withSalt(master, CloudFormat.KIND_ORIGINAL, id, ByteArray(16) { 9 })
        val json = entry().blockJson()
        val good = JcaKit.sealMeta(master, id, fresh.header, json)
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
        val fresh = CoreKit.withSalt(master, CloudFormat.KIND_THUMB, id, ByteArray(16) { 4 })
        val aad = JcaKit.aad(fresh.header, id)
        val data = ByteArray(chunk) { (it % 251).toByte() }
        fun seal(content: ByteArray, counter: Long, last: Boolean) = JcaKit.gcm(Cipher.ENCRYPT_MODE, fresh.key, JcaKit.nonce(counter, last), aad).doFinal(content)
        // The reader is the app's (the Rust layer through CloudSeal); the chunks are made apart, with the counters and flags each case needs.
        fun open(body: ByteArray) = CloudSeal.open(master, CloudFormat.KIND_THUMB, id, fresh.header + body)
        // What a writer makes for exactly one chunk of content: that chunk, flagged last.
        assertArrayEquals(data, open(seal(data, 0, true)))
        // What no writer makes: the same chunk not flagged, then an empty last chunk.
        val padded = seal(data, 0, false) + seal(ByteArray(0), 1, true)
        try {
            open(padded)
            fail("an empty last chunk after a full one was accepted")
        } catch (_: CloudCryptoException) {
        }
        // An empty content is one empty chunk, and that stays valid.
        assertEquals(0, open(seal(ByteArray(0), 0, true)).size)
        // A longer object still ends in a last chunk with a byte or more.
        val two = seal(data, 0, false) + seal(byteArrayOf(7), 1, true)
        assertEquals(chunk + 1, open(two).size)
    }

    @Test
    fun theWholeObjectRoundTripsAcrossTheChunkBoundariesAWriterMakes() {
        val chunk = CloudFormat.chunkSize(CloudFormat.KIND_THUMB)
        for (n in listOf(0, 1, chunk - 1, chunk, chunk + 1, 2 * chunk, 2 * chunk + 5)) {
            val out = ByteArrayOutputStream()
            val stream = SealingOutputStream.fresh(out, master, CloudFormat.KIND_THUMB, id, null, n.toLong())
            val data = ByteArray(n) { (it % 253).toByte() }
            stream.write(data)
            stream.finishStream()
            val sealed = out.toByteArray()
            // Read back by the JCA reader (the old code, its own key from the header's salt) and by the app's reader.
            val header = sealed.copyOf(CloudFormat.HEADER)
            val key = JcaKit.objectKey(master, CloudFormat.KIND_THUMB, id, CloudFormat.parseHeader(header, CloudFormat.KIND_THUMB))
            val body = sealed.copyOfRange(CloudFormat.HEADER, sealed.size)
            assertArrayEquals("$n bytes", data, JcaKit.Opening(body.inputStream(), key, header, id, chunk).readBytes())
            assertArrayEquals("$n bytes", data, CloudSeal.open(master, CloudFormat.KIND_THUMB, id, sealed))
        }
    }

    // ------------------------------------------------------------------------------------- the reader of text (round 5)

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun textThatIsNotValidUtf8IsDamageEverywhereItIsReadAndNeverBecomesAReplacementCharacter() {
        val bad = listOf(
            "a byte that starts nothing" to bytes(0xFF), "an overlong zero" to bytes(0xC0, 0x80), "a surrogate" to bytes(0xED, 0xA0, 0x80),
            "a lone continuation byte" to bytes(0x80), "a cut character" to bytes(0xE2, 0x82), "past U+10FFFF" to bytes(0xF4, 0x90, 0x80, 0x80),
        )
        for ((what, b) in bad) assertNull(what, Utf8.strict(b))
        assertEquals("", Utf8.strict(ByteArray(0)))
        assertEquals("e\u00e9\u20ac\uD83D\uDE00", Utf8.strict("e\u00e9\u20ac\uD83D\uDE00".toByteArray()))
        val head = """{"seg":1,"seq":2}""" + "\n"
        val good = entry().toJson()
        val at = good.indexOf("IMG_1")
        for ((what, b) in bad) {
            // The same bytes inside a string of a line of a segment, of a list of lines and of a marker: the whole text is damage, however good the rest of it is (a lenient
            // decode would put U+FFFD in their place and read the line as a good entry with a changed name).
            val inLine = good.toByteArray().let { it.copyOfRange(0, at) + b + it.copyOfRange(at + 1, it.size) }
            assertNull("segment with $what", CloudEntry.parseSegment((head).toByteArray() + inLine))
            assertEquals("lines with $what", emptyList<CloudEntry>(), CloudEntry.parseLines(inLine))
            assertNull("marker with $what", CloudRepo.parseRepo("""{"gcb":1,"check":"x","z":"""".toByteArray() + b + """"}""".toByteArray()))
        }
        assertEquals("the good text of the same shape is read", listOf(entry()), CloudEntry.parseLines(good.toByteArray()))
    }

    @Test
    fun aMetadataBlockWhoseJsonIsNotValidUtf8IsRefusedByTheRangedRead() {
        val fresh = CoreKit.withSalt(master, CloudFormat.KIND_ORIGINAL, id, ByteArray(16) { 9 })
        fun readWith(json: ByteArray): ByteArray {
            val block = blockWith(fresh.header, json) { 0 }
            return CoreKit.readRanged(keys, id, fresh.header + block, 0, 0) { _, _ -> RangedAnswer(206, "bytes 0-0/1", ByteArray(1)) }
        }
        val json = entry().blockJson()
        // An invalid byte inside a string of the block (the name's first letter): with a lenient decode it would read as a good entry whose name has U+FFFD in it.
        val at = String(json, Charsets.UTF_8).indexOf("IMG_1")
        assertTrue(at > 0)
        val broken = json.copyOf().also { it[at] = 0xFF.toByte() }
        assertEquals("the same block with a good letter is read as far as the ranged answer", "the server did not answer the range that was asked", messageOf { readWith(json) })
        assertEquals("the metadata block is not readable", messageOf { readWith(broken) })
    }

    private fun messageOf(block: () -> Unit): String? = try {
        block()
        null
    } catch (e: CloudCryptoException) {
        e.message
    }

    @Test
    fun aLineIsBlankOnlyWhenItHoldsNothingButAsciiSpaceTabAndReturnAndLinesEndOnlyAtNewLine() {
        val a = entry()
        val b = a.copy(id = "b".repeat(64))
        val head = """{"seg":1,"seq":4}"""
        // Blank lines of every ASCII kind, a Windows file's line ends, and the header and entries are read as before.
        val crlf = CloudEntry.parseSegment("$head\r\n\r\n \t \r\n${a.toJson()}\r\n\t\n${b.toJson()}\r\n".toByteArray())!!
        assertEquals(listOf(a, b), crlf.entries)
        assertEquals(0, crlf.malformed)
        // A line that holds only a no-break space, an ideographic space, U+0085 or U+2028 is content, and content that is no entry is damage.
        for (odd in listOf("\u00A0", "\u3000", "\u0085", "\u2028", "\u2007 ", "\u00A0\r")) {
            val seg = CloudEntry.parseSegment("$head\n${a.toJson()}\n$odd\n".toByteArray())!!
            assertEquals("[${odd.map { it.code.toString(16) }}]", 1, seg.malformed)
            assertEquals(listOf(a), seg.entries)
            assertEquals("lines [${odd.map { it.code.toString(16) }}]", 1, CloudEntry.parseLines("${a.toJson()}\n$odd\n".toByteArray()).size)
        }
        // A bare return does not end a line: two entries joined by one are one line, which is no entry.
        val joined = CloudEntry.parseSegment("$head\n${a.toJson()}\r${b.toJson()}\n".toByteArray())!!
        assertEquals(emptyList<CloudEntry>(), joined.entries)
        assertEquals(1, joined.malformed)
        assertEquals(emptyList<CloudEntry>(), CloudEntry.parseLines((a.toJson() + "\r" + b.toJson()).toByteArray()))
        // The header is the first non-blank line even after a return-only line, and a header line ended by a bare return is not a header.
        assertNull(CloudEntry.parseSegment("$head\r${a.toJson()}\n".toByteArray()))
        assertEquals(4, CloudEntry.parseSegment("\r\n \r\n$head\n".toByteArray())!!.seq)
    }

    @Test
    fun anEmptyHashIsDamageAndOnlyAMissingOrNullHashIsNoHash() {
        assertTrue(CloudEntry.parseLine(line { put("h256", "") }) === malformed)
        assertNull(CloudEntry.fromJson(line { remove("h256") })!!.sha256)
        assertNull(CloudEntry.fromJson(line { put("h256", JSONObject.NULL) })!!.sha256)
        assertEquals("ab".repeat(32), CloudEntry.fromJson(line { put("h256", "ab".repeat(32)) })!!.sha256)
    }

    @Test
    fun aContentRangeNumberHasNoLeadingZerosAndOnlyAsciiSpacesAreTrimmed() {
        assertTrue(contentRangeIs("bytes 0-2087/5000", 0, 2087, 5000))
        for (bad in listOf("bytes 00-2087/5000", "bytes 0-02087/5000", "bytes 0-2087/05000", "bytes 0-2087/005000", "bytes 000-2087/5000")) {
            assertFalse("[$bad]", contentRangeIs(bad, 0, 2087, 5000))
        }
        // Not a space: a no-break space, an ideographic space or a form feed around the value is not trimmed, and Arabic-Indic digits are no digits.
        for (bad in listOf("\u00A0bytes 0-2087/5000", "bytes 0-2087/5000\u00A0", "\u3000bytes 0-2087/5000", "bytes 0-2087/5000\u000C", "bytes\u00A00-2087/5000", "bytes 0-2087/\u0665\u0660\u0660\u0660")) {
            assertFalse("[${bad.map { it.code.toString(16) }}]", contentRangeIs(bad, 0, 2087, 5000))
            assertFalse("[${bad.map { it.code.toString(16) }}] as a head read", contentRangeStarts(bad, 2088))
        }
        assertTrue(contentRangeStarts("bytes 0-2087/5000", 2088))
        assertFalse("a head read of another length than the object's is no read of it", contentRangeStarts("bytes 0-2087/5000", 2088, total = 5001))
        assertTrue(contentRangeStarts("bytes 0-2087/5000", 2088, total = 5000))
        assertFalse(contentRangeStarts("bytes 0-2087/05000", 2088, total = 5000))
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

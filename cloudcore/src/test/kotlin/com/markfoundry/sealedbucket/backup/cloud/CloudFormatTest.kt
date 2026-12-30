@file:OptIn(com.markfoundry.sealedbucket.oracle.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.oracle.diff.Oracle
import com.markfoundry.sealedbucket.oracle.diff.SealCase
import java.io.ByteArrayOutputStream
import java.util.Random
import javax.crypto.Cipher
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudFormat as OracleFormat
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudKeys as OracleKeys
import com.markfoundry.sealedbucket.oracle.backup.cloud.OpeningInputStream as OracleOpening
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The format through the package's classes, which seal and open with the Rust layer. Objects that need a salt of the test's choosing are sealed by
 * the oracle (the old JCA code, `:cloudcore-oracle`) and opened here by the Rust-backed classes; what the Rust classes seal, the oracle opens.
 */
class CloudFormatTest {
    private val master = ByteArray(32) { (it * 7 + 1).toByte() }
    private val keys = CloudKeys(master)
    private val id = keys.id("DCIM/Camera/IMG_1.jpg", 1234, 1_700_000_000_000)

    private fun plain(n: Int, seed: Long = 1) = ByteArray(n).also { Random(seed).nextBytes(it) }

    private fun entry() = CloudEntry(CloudKeys.hex(id), "IMG_1.jpg", "DCIM/Camera/", "image/jpeg", 1234, 1_700_000_000_000, 1_699_999_999_000, 4000, 3000, false, null, true, 1_735_300_000_000)

    /** A whole original as the oracle seals it with [salt]: header, metadata block, chunks. */
    private fun sealOriginal(data: ByteArray, meta: CloudEntry = entry().copy(size = data.size.toLong()), salt: ByteArray = ByteArray(16) { 9 }): ByteArray =
        Oracle.seal(SealCase(CloudFormat.KIND_ORIGINAL, master, id, data, meta.blockJson(), salt, intArrayOf(data.size), "original"), salt)

    /** The answer a bucket that honours `Range` gives for bytes [from, to] of [sealed]. */
    private fun honest(sealed: ByteArray) = { from: Long, to: Long ->
        RangedAnswer(206, "bytes $from-$to/${sealed.size}", sealed.copyOfRange(from.toInt(), to.toInt() + 1))
    }

    private fun read(sealed: ByteArray, a: Long, b: Long, fetch: (Long, Long) -> RangedAnswer = honest(sealed)) =
        CoreKit.readRanged(keys, id, sealed.copyOf(CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL)), a, b, fetch)

    /** An original's content opened by the package (Rust, chunk by chunk) with [withKeys]' master key. */
    private fun openOriginal(bytes: ByteArray, forId: ByteArray = id, withKeys: CloudKeys = keys): ByteArray {
        val m = withKeys.master()
        try {
            return CloudSeal.open(m, CloudFormat.KIND_ORIGINAL, forId, bytes)
        } finally {
            m.fill(0)
        }
    }

    /** An object the package sealed, opened by the oracle with the key of its own header's salt. */
    private fun oracleOpens(kind: Int, sealed: ByteArray, forId: ByteArray = id): ByteArray {
        val header = sealed.copyOf(CloudFormat.HEADER)
        val key = OracleKeys(master).objectKey(kind, forId, OracleFormat.parseHeader(header, kind))
        val start = CloudFormat.dataStart(kind)
        return OracleOpening(sealed.inputStream(start, sealed.size - start), key, header, forId, CloudFormat.chunkSize(kind)).readBytes()
    }

    private fun ByteArray.inputStream(from: Int, length: Int) = java.io.ByteArrayInputStream(this, from, length)

    private fun assertRejected(what: String, block: () -> Unit) {
        try {
            block()
            fail("$what was accepted")
        } catch (_: CloudCryptoException) {
        }
    }

    @Test
    fun anObjectRoundTripsForEverySizeAroundAChunkBoundary() {
        val c = CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL)
        for (n in listOf(0, 1, 100, c - 1, c, c + 1, 2 * c, 2 * c + 5, 3 * c - 1)) {
            val data = plain(n, n.toLong())
            val sealed = sealOriginal(data)
            assertEquals("length of $n", CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, n.toLong()), sealed.size.toLong())
            assertEquals("plain length of $n", n.toLong(), CloudFormat.plainLength(CloudFormat.KIND_ORIGINAL, sealed.size.toLong()))
            assertArrayEquals("round trip of $n", data, openOriginal(sealed))
        }
    }

    @Test
    fun noContentHasALengthBetweenTwoObjectLengths() {
        val kind = CloudFormat.KIND_ORIGINAL
        val short = CloudFormat.objectLength(kind, 10)
        assertEquals(10L, CloudFormat.plainLength(kind, short))
        assertEquals(-1L, CloudFormat.plainLength(kind, CloudFormat.dataStart(kind) + 5L))
        assertEquals(-1L, CloudFormat.plainLength(kind, 3))
        // A length one chunk and one byte too long is not an object's either.
        val c = CloudFormat.chunkSize(kind).toLong()
        assertEquals(-1L, CloudFormat.plainLength(kind, CloudFormat.objectLength(kind, c) + 1))
    }

    @Test
    fun aRangedReadOfAnyWindowGivesTheSameBytesAsTheWholeFile() {
        val kind = CloudFormat.KIND_ORIGINAL
        val c = CloudFormat.chunkSize(kind)
        val data = plain(c * 2 + 12345, 5)
        val sealed = sealOriginal(data)
        val windows = listOf(0L to 0L, 0L to 99L, (c - 10L) to (c + 10L), c.toLong() to (2L * c), (2L * c) to (data.size - 1L), 0L to (data.size - 1L), (data.size - 1L) to (data.size - 1L))
        for ((a, b) in windows) {
            assertArrayEquals("window $a..$b", data.copyOfRange(a.toInt(), b.toInt() + 1), read(sealed, a, b))
        }
        assertRejected("a range past the end") { read(sealed, 0, data.size.toLong()) }
    }

    @Test
    fun aRangedReadNeverFetchesMoreThanTheChunksItNeeds() {
        val c = CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL)
        val data = plain(c * 4, 6)
        val sealed = sealOriginal(data)
        var fetched = 0L
        var requests = 0
        read(sealed, c * 2L + 5, c * 2L + 50) { from, to ->
            fetched += to - from + 1
            requests++
            honest(sealed)(from, to)
        }
        assertEquals(c + CloudFormat.TAG.toLong(), fetched)
        assertEquals("one ranged request per read", 1, requests)
    }

    @Test
    fun aServerThatIgnoresTheRangeOrAnswersAnotherOneIsAnErrorNotSomethingToRead() {
        val c = CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL)
        val data = plain(c * 2 + 10, 12)
        val sealed = sealOriginal(data)
        // 200 with the whole object (a provider that does not do Range)
        assertRejected("a 200") { read(sealed, 5, 50) { _, _ -> RangedAnswer(200, null, sealed) } }
        // 200 that even says the right range: still not a ranged answer
        assertRejected("a 200 with the right header") { read(sealed, 5, 50) { f, t -> RangedAnswer(200, "bytes $f-$t/${sealed.size}", honest(sealed)(f, t).bytes) } }
        // 206 for another range than the one asked, or with no Content-Range
        assertRejected("another range") { read(sealed, 5, 50) { f, t -> RangedAnswer(206, "bytes ${f + 1}-${t + 1}/${sealed.size}", honest(sealed)(f, t).bytes) } }
        assertRejected("no Content-Range") { read(sealed, 5, 50) { f, t -> RangedAnswer(206, null, honest(sealed)(f, t).bytes) } }
        // the object is another length than the metadata says
        assertRejected("another total") { read(sealed, 5, 50) { f, t -> RangedAnswer(206, "bytes $f-$t/${sealed.size + 1}", honest(sealed)(f, t).bytes) } }
        assertRejected("cut short") { read(sealed, 5, 50) { f, t -> RangedAnswer(206, "bytes $f-$t/${sealed.size}", honest(sealed)(f, t).bytes.copyOf(10)) } }
    }

    @Test
    fun aSegmentIsBoundToItsOwnNameAndOpensUnderNoOther() {
        val a = CloudIndex.segmentId("00112233445566778899aabbccddeeff")!!
        val b = CloudIndex.segmentId("ffeeddccbbaa99887766554433221100")!!
        assertEquals(32, a.size)
        assertArrayEquals("the name, then 16 zero bytes", ByteArray(16), a.copyOfRange(16, 32))
        val sealed = CloudSeal.seal(master, CloudFormat.KIND_INDEX, a, plain(40))
        assertArrayEquals(plain(40), CloudSeal.open(master, CloudFormat.KIND_INDEX, a, sealed))
        assertRejected("another segment's name") { CloudSeal.open(master, CloudFormat.KIND_INDEX, b, sealed) }
        assertRejected("no name at all") { CloudSeal.open(master, CloudFormat.KIND_INDEX, CloudFormat.NO_ID, sealed) }
        // The key and the authentication each carry the name (the other half of the same change is checked by the first rejection): a name of
        // another length is refused when it is made.
        try {
            CloudIndex.segmentId(ByteArray(15))
            fail("a name of 15 bytes was accepted")
        } catch (_: IllegalArgumentException) {
        }
        assertNull(CloudIndex.segmentId("not-hex-not-hex-not-hex-not-hex!"))
        assertNull(CloudIndex.segmentId("0011"))
    }

    @Test
    fun equivalentSpellingsOfAContentRangeAreAcceptedAndNothingThatIsNotTheRangeAsked() {
        val c = CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL)
        val data = plain(c * 2 + 10, 14)
        val sealed = sealOriginal(data)
        fun withHeader(h: (Long, Long) -> String): ByteArray = read(sealed, 5, 50) { f, t -> RangedAnswer(206, h(f, t), honest(sealed)(f, t).bytes) }
        val n = sealed.size
        for (ok in listOf<(Long, Long) -> String>({ f, t -> "Bytes $f-$t/$n" }, { f, t -> "BYTES  $f-$t/$n" }, { f, t -> "  bytes $f-$t/$n  " })) {
            assertArrayEquals(data.copyOfRange(5, 51), withHeader(ok))
        }
        assertRejected("an unknown total") { withHeader { f, t -> "bytes $f-$t/*" } }
        assertRejected("a wrong end") { withHeader { f, t -> "bytes $f-${t - 1}/$n" } }
        assertRejected("a wrong start") { withHeader { f, t -> "bytes ${f + 1}-$t/$n" } }
        assertRejected("a wrong total") { withHeader { f, t -> "bytes $f-$t/${n - 1}" } }
        assertRejected("an equals sign") { withHeader { f, t -> "bytes=$f-$t/$n" } }
        assertRejected("another unit") { withHeader { f, t -> "items $f-$t/$n" } }
        assertRejected("trailing text") { withHeader { f, t -> "bytes $f-$t/${n}x" } }
        assertRejected("a list of ranges") { withHeader { f, t -> "bytes $f-$t/$n, bytes 0-1/$n" } }
    }

    @Test
    fun aNameIsCutOnWholeCodePointsAndNeverInTheMiddleOfAPair() {
        // 900 emoji (two chars, four bytes each) and one plain letter at the end: cutting eight chars would split a pair.
        val long = "\uD83D\uDE00".repeat(900) + "a"
        val json = entry().copy(name = long).blockJson()
        assertTrue(json.size <= CloudEntry.MAX_BLOCK_JSON)
        val back = CloudEntry.fromJson(String(json, Charsets.UTF_8))!!
        assertFalse("no lone half of a pair became a question mark", back.name.contains('?'))
        assertEquals("what is left is a whole beginning of the name", long.substring(0, back.name.length), back.name)
        assertTrue(back.name.isNotEmpty())
        assertEquals("a cut on code points", "\uD83D\uDE00\uD83D\uDE00", CloudEntry.dropCodePoints("\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00", 2))
        assertEquals("", CloudEntry.dropCodePoints("ab", 8))
    }

    @Test
    fun theLengthOfARangedReadComesFromTheAuthenticatedMetadataNotFromTheServer() {
        val c = CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL)
        val data = plain(c + 100, 13)
        // Metadata that says a bigger file than the object holds: the last chunk is then asked for as a middle one and does not open.
        val sealed = sealOriginal(data, entry().copy(size = data.size.toLong() + c))
        assertRejected("a size that lies") { read(sealed, c + 10L, c + 20L) { f, t -> RangedAnswer(206, "bytes $f-$t/${CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, data.size + c.toLong())}", sealed.copyOfRange(f.toInt(), minOf(sealed.size, t.toInt() + 1))) } }
        // The right metadata reads, whatever the server's headers say about other things.
        val good = sealOriginal(data)
        assertArrayEquals(data.copyOfRange(c + 10, c + 21), read(good, c + 10L, c + 20L))
    }

    @Test
    fun aSealingStreamThatWasClosedOrCutShortNeverComesOutAsAValidObject() {
        // closed without finishing: poisoned, so finishing it later (or writing) throws and nothing valid was produced
        val out = ByteArrayOutputStream()
        val closed = SealingOutputStream.fresh(out, master, CloudFormat.KIND_THUMB, id, null, null)
        closed.write(plain(100))
        closed.close()
        try {
            closed.finishStream()
            fail("finished after close")
        } catch (_: java.io.IOException) {
        }
        assertTrue("no last chunk was ever written", out.size() <= CloudFormat.HEADER)
        // another length than promised
        val short = SealingOutputStream.fresh(ByteArrayOutputStream(), master, CloudFormat.KIND_THUMB, id, null, 200)
        short.write(plain(100))
        try {
            short.finishStream()
            fail("finished short")
        } catch (_: java.io.IOException) {
        }
        try {
            short.write(1)
            fail("wrote after a refusal")
        } catch (_: java.io.IOException) {
        }
        // A finished stream closed after (a `use { }`, a finally) stays finished: no throw, the same count, a second finish does nothing.
        val done = ByteArrayOutputStream()
        val finished = SealingOutputStream.fresh(done, master, CloudFormat.KIND_THUMB, id, null, 100)
        finished.write(plain(100))
        finished.finishStream()
        val made = done.toByteArray()
        finished.close()
        finished.finishStream()
        assertEquals(100L, finished.plainBytes)
        assertArrayEquals(made, done.toByteArray())
        assertArrayEquals(plain(100), CloudSeal.open(master, CloudFormat.KIND_THUMB, id, made))
    }

    @Test
    fun aChangedByteAnywhereIsRefused() {
        val c = CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL)
        val sealed = sealOriginal(plain(c + 100, 7))
        val start = CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL)
        for (at in listOf(start, start + 1000, start + c + 16 + 3, sealed.size - 1)) {
            val bad = sealed.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
            assertRejected("a flipped byte at $at") { openOriginal(bad) }
        }
        // The header is in the associated data (and the salt picks the key): a change there is refused too.
        for (at in listOf(5, 8, 20)) {
            val bad = sealed.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
            assertRejected("a flipped header byte at $at") { openOriginal(bad) }
        }
    }

    @Test
    fun aStreamCutAtAChunkBoundaryOrInsideAChunkIsRefused() {
        val c = CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL)
        val sealed = sealOriginal(plain(c * 2 + 10, 8))
        val start = CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL)
        val boundary = start + 2 * (c + CloudFormat.TAG)
        assertRejected("a cut after the second chunk") { openOriginal(sealed.copyOf(boundary)) }
        assertRejected("a cut after the first chunk") { openOriginal(sealed.copyOf(start + c + CloudFormat.TAG)) }
        assertRejected("a cut inside a chunk") { openOriginal(sealed.copyOf(sealed.size - 5)) }
        assertRejected("nothing after the header") { openOriginal(sealed.copyOf(start)) }
    }

    @Test
    fun reorderedOrSwappedChunksAndObjectsAreRefused() {
        val c = CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL)
        val sealed = sealOriginal(plain(c * 3, 9))
        val start = CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL)
        val step = c + CloudFormat.TAG
        val swapped = sealed.copyOf()
        sealed.copyInto(swapped, start, start + step, start + 2 * step)
        sealed.copyInto(swapped, start + step, start, start + step)
        assertRejected("chunks 0 and 1 swapped") { openOriginal(swapped) }
        val extra = sealed + sealed.copyOfRange(start, start + step)
        assertRejected("a chunk appended") { openOriginal(extra) }
        // The same bytes under another id, or opened with another master key, do not open.
        assertRejected("another id") { openOriginal(sealed, keys.id("other", 1234, 1)) }
        assertRejected("another master key") { openOriginal(sealed, withKeys = CloudKeys(ByteArray(32) { 3 })) }
    }

    @Test
    fun anOriginalAndItsThumbnailNeverShareAKeyAndTwoSealsDiffer() {
        val salt = ByteArray(16) { 4 }
        val original = keys.objectKey(CloudFormat.KIND_ORIGINAL, id, salt)
        val thumb = keys.objectKey(CloudFormat.KIND_THUMB, id, salt)
        val segment = keys.objectKey(CloudFormat.KIND_INDEX, id, salt)
        assertNotEquals(original.toList(), thumb.toList())
        assertNotEquals(original.toList(), segment.toList())
        assertNotEquals(thumb.toList(), segment.toList())
        // Another salt (a re-upload of the same id) gives another key, so a counter nonce is never reused under one.
        assertNotEquals(original.toList(), keys.objectKey(CloudFormat.KIND_ORIGINAL, id, ByteArray(16) { 5 }).toList())
        val a = CloudSeal.seal(master, CloudFormat.KIND_THUMB, id, plain(500))
        val b = CloudSeal.seal(master, CloudFormat.KIND_THUMB, id, plain(500))
        assertFalse(a.contentEquals(b))
        assertArrayEquals(plain(500), CloudSeal.open(master, CloudFormat.KIND_THUMB, id, a))
    }

    @Test
    fun theNonceIsAnElevenByteCounterAndTheLastChunkFlag() {
        assertEquals("000000000000000000000000", CloudKeys.hex(OracleFormat.nonce(0, false)))
        assertEquals("000000000000000000000001", CloudKeys.hex(OracleFormat.nonce(0, true)))
        assertEquals("000000000000000000000500", CloudKeys.hex(OracleFormat.nonce(5, false)))
        assertNotEquals(CloudKeys.hex(OracleFormat.nonce(1, false)), CloudKeys.hex(OracleFormat.nonce(1, true)))
        assertNotEquals(CloudKeys.hex(OracleFormat.nonce(1, false)), CloudKeys.hex(OracleFormat.nonce(2, false)))
        // A cipher does NOT refuse a repeated key and nonce: what keeps a key and a counter from ever being used twice is the fresh random salt of
        // every object (the test below), not the library.
        val a = OracleFormat.gcm(Cipher.ENCRYPT_MODE, ByteArray(32), OracleFormat.nonce(0, false), ByteArray(0)).doFinal(ByteArray(5))
        val b = OracleFormat.gcm(Cipher.ENCRYPT_MODE, ByteArray(32), OracleFormat.nonce(0, false), ByteArray(0)).doFinal(ByteArray(5))
        assertArrayEquals("the same key and nonce gave the same bytes: nothing stops a reuse but the salt", a, b)
        // The package's reader takes the oracle's counters and flags: every chunk of a three-chunk thumbnail, the last one flagged.
        val small = CloudFormat.chunkSize(CloudFormat.KIND_THUMB)
        val content = plain(2 * small + 7, 3)
        val salt = ByteArray(16) { 6 }
        val sealed = Oracle.seal(SealCase(CloudFormat.KIND_THUMB, master, id, content, null, salt, intArrayOf(content.size), "thumb"), salt)
        assertArrayEquals(content, CloudSeal.open(master, CloudFormat.KIND_THUMB, id, sealed))
    }

    @Test
    fun everyObjectGetsAFreshSaltSoTwoSealsOfTheSameIdNeverShareAKeyOrAHeader() {
        fun stream(): ByteArray {
            val out = ByteArrayOutputStream()
            SealingOutputStream.fresh(out, master, CloudFormat.KIND_ORIGINAL, id, entry().copy(size = 300).blockJson(), 300).apply {
                write(plain(300))
                finishStream()
            }
            return out.toByteArray()
        }
        val a = stream()
        val b = stream()
        assertNotEquals(a.copyOf(CloudFormat.HEADER).toList(), b.copyOf(CloudFormat.HEADER).toList())
        assertNotEquals(a.copyOfRange(CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL), a.size).toList(), b.copyOfRange(CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL), b.size).toList())
        // The key is the one each header's salt gives (the oracle opens each with it): header and key are made together.
        assertArrayEquals(plain(300), oracleOpens(CloudFormat.KIND_ORIGINAL, a))
        assertArrayEquals(plain(300), oracleOpens(CloudFormat.KIND_ORIGINAL, b))
        assertArrayEquals(entry().copy(size = 300).blockJson(), OracleFormat.openMeta(master, id, a))
        // A whole object sealed twice (a thumbnail, an index segment, the key object) differs in its header too.
        assertNotEquals(CloudSeal.seal(master, CloudFormat.KIND_THUMB, id, plain(10)).copyOf(24).toList(), CloudSeal.seal(master, CloudFormat.KIND_THUMB, id, plain(10)).copyOf(24).toList())
    }

    @Test
    fun theIdInTheAssociatedDataIsZerosForAnIndexSegmentAndTheKeyObject() {
        // Spec section 4: kinds 3 and 4 have no id; their AAD carries 32 zero bytes, and a segment opens only under that.
        val name = CloudIndex.segmentId("00112233445566778899aabbccddeeff")!!
        val sealed = CloudSeal.seal(master, CloudFormat.KIND_INDEX, name, plain(50))
        assertArrayEquals(plain(50), CloudSeal.open(master, CloudFormat.KIND_INDEX, name, sealed))
        assertRejected("a segment opened under an object's id") { CloudSeal.open(master, CloudFormat.KIND_INDEX, id, sealed) }
        val header = sealed.copyOf(CloudFormat.HEADER)
        assertArrayEquals("gcb1".toByteArray() + header + ByteArray(32), OracleFormat.aad(header, CloudFormat.NO_ID))
    }

    @Test
    fun theIdIsDeterministicKeyedAndMovesWithTheSizeAndTime() {
        val a = keys.id("DCIM/Camera/IMG_1.jpg", 1234, 100)
        assertArrayEquals(a, keys.id("DCIM/Camera/IMG_1.jpg", 1234, 100))
        assertEquals(32, a.size)
        assertEquals(64, CloudKeys.hex(a).length)
        assertNotEquals(a.toList(), keys.id("DCIM/Camera/IMG_2.jpg", 1234, 100).toList())
        assertNotEquals(a.toList(), keys.id("DCIM/Camera/IMG_1.jpg", 1235, 100).toList())
        assertNotEquals(a.toList(), keys.id("DCIM/Camera/IMG_1.jpg", 1234, 101).toList())
        assertNotEquals(a.toList(), CloudKeys(ByteArray(32) { 1 }).id("DCIM/Camera/IMG_1.jpg", 1234, 100).toList())
        // Two keys that run together must not collide ("ab" + size vs "a" + "b" bytes): the length is part of the input.
        assertNotEquals(keys.id("a", 1, 1).toList(), keys.id("a\u0000", 1, 1).toList())
    }

    @Test
    fun theMetadataBlockOpensWithTheMasterKeyAndHoldsNoHashOrPlainName() {
        val e = entry().copy(sha256 = "ab".repeat(32))
        val sealed = sealOriginal(plain(10), e)
        val block = sealed.copyOf(CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL))
        val json = String(CloudFormat.openMeta(master, id, block))
        val back = CloudEntry.fromJson(json)!!
        assertEquals(e.copy(sha256 = null), back)
        assertNull(back.sha256)
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("IMG_1"))
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("DCIM"))
        assertRejected("a block of another id") { CloudFormat.openMeta(master, keys.id("x", 1, 1), block) }
        assertRejected("a block with another master") { CloudFormat.openMeta(ByteArray(32) { 2 }, id, block) }
    }

    @Test
    fun aVeryLongFolderAndNameAreCutToFitTheBlockAndStayValidUtf8() {
        val long = entry().copy(folder = "x".repeat(3000), name = "é".repeat(2000) + ".jpg")
        val json = long.blockJson()
        assertTrue(json.size <= CloudEntry.MAX_BLOCK_JSON)
        val back = CloudEntry.fromJson(String(json, Charsets.UTF_8))
        assertNotNull(back)
        assertEquals("", back!!.folder)
        assertTrue(back.name.startsWith("é"))
        assertEquals(long.id, back.id)
    }

    @Test
    fun aSegmentHoldsEntriesAndAReaderMergesByIdLatestWriteWins() {
        val a = entry()
        val b = entry().copy(id = "f".repeat(64), name = "IMG_2.jpg")
        val newer = a.copy(atMs = a.atMs + 5, sha256 = "cd".repeat(32))
        val segment = CloudSeal.seal(master, CloudFormat.KIND_INDEX, CloudIndex.segmentId("00112233445566778899aabbccddeeff")!!, CloudEntry.lines(listOf(a, b, newer)))
        val read = CloudEntry.parseLines(CloudSeal.open(master, CloudFormat.KIND_INDEX, CloudIndex.segmentId("00112233445566778899aabbccddeeff")!!, segment))
        assertEquals(3, read.size)
        val merged = CloudEntry.merge(read)
        assertEquals(2, merged.size)
        assertEquals("cd".repeat(32), merged.first { it.id == a.id }.sha256)
        assertFalse(String(segment, Charsets.ISO_8859_1).contains("IMG_2"))
    }

    @Test
    fun aSegmentCarriesItsNumberAndAFirstLineThatThisVersionsEntryParserDrops() {
        val a = entry()
        val plain = CloudEntry.segment(7, listOf(a), replaces = listOf(1, 2, 3))
        val first = String(plain, Charsets.UTF_8).lines().first()
        val head = org.json.JSONObject(first)
        assertEquals(setOf("seg", "seq", "replaces"), head.keys().asSequence().toSet())
        assertEquals(1, head.getInt("seg"))
        assertEquals(7, head.getInt("seq"))
        assertNull("the first line is not an entry", CloudEntry.fromJson(first))
        val seg = CloudEntry.parseSegment(plain)!!
        assertEquals(7, seg.seq)
        assertEquals(listOf(1, 2, 3), seg.replaces)
        assertEquals(listOf(a), seg.entries)
        // A segment with no header is unreadable (counted, a gap), not entries with no number.
        assertNull(CloudEntry.parseSegment(CloudEntry.lines(listOf(a))))
    }

    @Test
    fun aLineOfANewerFormatIsSkippedAndNeverGuessedAt() {
        val newer = org.json.JSONObject(entry().toJson()).put("v", 2).toString()
        // A JSON null is "no hash", never the text "null".
        assertNull(CloudEntry.fromJson(org.json.JSONObject(entry().toJson()).put("h256", org.json.JSONObject.NULL).toString())!!.sha256)
        assertEquals("ab".repeat(32), CloudEntry.fromJson(entry().copy(sha256 = "ab".repeat(32)).toJson())!!.sha256)
        assertNull(CloudEntry.fromJson(newer))
        assertNotNull(CloudEntry.fromJson(entry().toJson()))
        val read = CloudEntry.parseLines((newer + "\n" + entry().toJson()).toByteArray())
        assertEquals(1, read.size)
    }

    @Test
    fun mergingKeepsAnyHashOfTheSameFileEvenWhenTheLatestWriteHasNone() {
        val withHash = entry().copy(sha256 = "ab".repeat(32), atMs = 10)
        val later = entry().copy(sha256 = null, atMs = 20, name = "renamed.jpg")
        val merged = CloudEntry.merge(listOf(withHash, later)).single()
        assertEquals("renamed.jpg", merged.name)
        assertEquals("ab".repeat(32), merged.sha256)
        // And with two hashes the latest one wins.
        assertEquals("cd".repeat(32), CloudEntry.merge(listOf(withHash, later.copy(sha256 = "cd".repeat(32)))).single().sha256)
    }

    @Test
    fun aRepositoryOpensWithItsCodeAndNoOtherAndTheCheckSaysWhichIsWrong() {
        val code = CloudCode.generate()
        val other = CloudCode.generate()
        val m = CloudRepo.newMaster()
        val keyObject = CloudRepo.wrapMaster(code, m)
        assertArrayEquals(m, CloudRepo.unwrapMaster(code, keyObject))
        assertRejected("another code") { CloudRepo.unwrapMaster(other, keyObject) }
        assertEquals(CloudRepo.check(code), CloudRepo.check(code))
        assertNotEquals(CloudRepo.check(code), CloudRepo.check(other))
        val repo = CloudRepo.parseRepo(CloudRepo.repoJson(code))!!
        assertEquals(1, repo.version)
        assertEquals(CloudRepo.check(code), repo.check)
        // repo.json holds only the version and the check.
        assertEquals(setOf("gcb", "check"), org.json.JSONObject(String(CloudRepo.repoJson(code))).keys().asSequence().toSet())
        // A field this version does not know is ignored, and a newer version is still read (the caller refuses it).
        assertEquals(CloudRepo.Repo(1, "x"), CloudRepo.parseRepo("{\"gcb\":1,\"check\":\"x\",\"extra\":2}".toByteArray()))
        assertEquals(CloudRepo.Repo(2, "x"), CloudRepo.parseRepo("{\"gcb\":2,\"check\":\"x\",\"new\":{\"a\":1}}".toByteArray()))
        assertNull(CloudRepo.parseRepo("not json".toByteArray()))
        assertNull(CloudRepo.parseRepo("{\"check\":\"x\"}".toByteArray()))
        // A version above 1 is a newer format whatever else the file holds or lacks; a version that is not an integer is damage; a check of another type is no check.
        assertEquals(CloudRepo.Repo(2, null), CloudRepo.parseRepo("{\"gcb\":2}".toByteArray()))
        assertEquals(CloudRepo.Repo(7, null), CloudRepo.parseRepo("{\"gcb\":7,\"check\":5}".toByteArray()))
        assertEquals(CloudRepo.Repo(1, null), CloudRepo.parseRepo("{\"gcb\":1,\"check\":null}".toByteArray()))
        assertEquals(CloudRepo.Repo(1, null), CloudRepo.parseRepo("{\"gcb\":1,\"check\":[\"x\"]}".toByteArray()))
        for (bad in listOf("{\"gcb\":\"1\",\"check\":\"x\"}", "{\"gcb\":1.5}", "{\"gcb\":null}", "{\"gcb\":true}", "{\"gcb\":[1]}", "[1]")) {
            assertNull(bad, CloudRepo.parseRepo(bad.toByteArray()))
        }
        assertEquals("a version past Int is a newer format, not damage", CloudRepo.Repo(Int.MAX_VALUE, null), CloudRepo.parseRepo("{\"gcb\":99999999999}".toByteArray()))
        // The key object is only the wrapped key: the master does not appear in it.
        assertFalse(String(keyObject, Charsets.ISO_8859_1).contains(String(m, Charsets.ISO_8859_1)))
    }

    @Test
    fun theTagIsKeyedAndMovesWithTheSizeAndTime() {
        val t = keys.tag(id, 10, 20)
        assertEquals(t, keys.tag(id, 10, 20))
        assertEquals(22, t.length)
        assertNotEquals(t, keys.tag(id, 11, 20))
        assertNotEquals(t, keys.tag(id, 10, 21))
        assertNotEquals(t, CloudKeys(ByteArray(32) { 8 }).tag(id, 10, 20))
    }

    @Test
    fun aHeaderThatIsNotOursIsNamedAsSuch() {
        assertRejected("garbage") { CloudFormat.parseHeader(ByteArray(24), CloudFormat.KIND_ORIGINAL) }
        assertRejected("a thumbnail read as an original") { CloudFormat.parseHeader(CloudFormat.header(CloudFormat.KIND_THUMB, ByteArray(16)), CloudFormat.KIND_ORIGINAL) }
        val future = CloudFormat.header(CloudFormat.KIND_ORIGINAL, ByteArray(16)).also { it[3] = 2 }
        assertRejected("a newer version") { CloudFormat.parseHeader(future, CloudFormat.KIND_ORIGINAL) }
    }

    @Test
    fun anObjectsHeldContentIsZeroedWhenItsStreamIsFinishedOrClosedEarly() {
        // The key lives in Rust and is wiped there with the sealer; what the stream holds here is the content not yet crossed.
        fun held(s: SealingOutputStream) = SealingOutputStream::class.java.getDeclaredField("batch").apply { isAccessible = true }.get(s) as ByteArray
        val finished = SealingOutputStream.fresh(ByteArrayOutputStream(), master, CloudFormat.KIND_THUMB, id, null, null).also {
            it.write(plain(10))
            assertTrue("held while the stream is open", held(it).any { b -> b.toInt() != 0 })
            it.finishStream()
        }
        assertTrue("zeroed once finished", held(finished).all { it.toInt() == 0 })
        val cut = SealingOutputStream.fresh(ByteArrayOutputStream(), master, CloudFormat.KIND_THUMB, id, null, null)
        cut.write(plain(10))
        cut.close()
        assertTrue("zeroed when closed unfinished", held(cut).all { it.toInt() == 0 })
    }

    @Test
    fun wipedKeysRefuseToWorkInsteadOfMakingWrongOnes() {
        val mine = CloudKeys(ByteArray(32) { 5 })
        val before = mine.id("DCIM/a.jpg", 1, 2).toList()
        mine.wipe()
        assertRejectedState { mine.id("DCIM/a.jpg", 1, 2) }
        assertRejectedState { mine.master() }
        assertRejectedState { mine.tag(id, 1, 2) }
        assertRejectedState { mine.stamp("x") }
        assertRejectedState { mine.journal() }
        assertEquals("a key set that works makes real ids", 32, before.size)
    }

    private fun assertRejectedState(block: () -> Unit) {
        try {
            block()
            fail("a wiped key set was used")
        } catch (_: IllegalStateException) {
        }
    }
}

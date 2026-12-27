package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.vault.RecoveryCode
import java.io.ByteArrayOutputStream
import java.util.Random
import javax.crypto.Cipher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CloudFormatTest {
    private val master = ByteArray(32) { (it * 7 + 1).toByte() }
    private val keys = CloudKeys(master)
    private val id = keys.id("DCIM/Camera/IMG_1.jpg", 1234, 1_700_000_000_000)

    private fun plain(n: Int, seed: Long = 1) = ByteArray(n).also { Random(seed).nextBytes(it) }

    private fun entry() = CloudEntry(CloudKeys.hex(id), "IMG_1.jpg", "DCIM/Camera/", "image/jpeg", 1234, 1_700_000_000_000, 1_699_999_999_000, 4000, 3000, false, null, true, 1_735_300_000_000)

    /** A whole original: header, metadata block, chunks. */
    private fun sealOriginal(data: ByteArray, meta: CloudEntry = entry(), salt: ByteArray = ByteArray(16) { 9 }): ByteArray {
        val header = CloudFormat.header(CloudFormat.KIND_ORIGINAL, salt)
        val key = keys.objectKey(CloudFormat.KIND_ORIGINAL, id, salt)
        val block = CloudFormat.sealMeta(master, id, header, meta.blockJson())
        val out = ByteArrayOutputStream()
        SealingOutputStream(out, key, header, id, block, CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL)).use { it.write(data) }
        return out.toByteArray()
    }

    private fun openOriginal(bytes: ByteArray, forId: ByteArray = id, withKeys: CloudKeys = keys): ByteArray {
        val header = bytes.copyOf(CloudFormat.HEADER)
        val salt = CloudFormat.parseHeader(header, CloudFormat.KIND_ORIGINAL)
        val key = withKeys.objectKey(CloudFormat.KIND_ORIGINAL, forId, salt)
        val start = CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL)
        return OpeningInputStream(bytes.inputStream(start, bytes.size - start), key, header, forId, CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL)).readBytes()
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
        val header = sealed.copyOf(CloudFormat.HEADER)
        val fetch = { from: Long, to: Long -> sealed.copyOfRange(from.toInt(), to.toInt() + 1) }
        val windows = listOf(0L to 0L, 0L to 99L, (c - 10L) to (c + 10L), c.toLong() to (2L * c), (2L * c) to (data.size - 1L), 0L to (data.size - 1L), (data.size - 1L) to (data.size - 1L))
        for ((a, b) in windows) {
            val got = CloudRanged.read(keys, id, header, sealed.size.toLong(), a, b, fetch)
            assertArrayEquals("window $a..$b", data.copyOfRange(a.toInt(), b.toInt() + 1), got)
        }
        assertRejected("a range past the end") { CloudRanged.read(keys, id, header, sealed.size.toLong(), 0, data.size.toLong(), fetch) }
    }

    @Test
    fun aRangedReadNeverFetchesMoreThanTheChunksItNeeds() {
        val c = CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL)
        val data = plain(c * 4, 6)
        val sealed = sealOriginal(data)
        var fetched = 0L
        CloudRanged.read(keys, id, sealed.copyOf(CloudFormat.HEADER), sealed.size.toLong(), c * 2L + 5, c * 2L + 50) { from, to ->
            fetched += to - from + 1
            sealed.copyOfRange(from.toInt(), to.toInt() + 1)
        }
        assertEquals(c + CloudFormat.TAG.toLong(), fetched)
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
        assertEquals("000000000000000000000000", CloudKeys.hex(CloudFormat.nonce(0, false)))
        assertEquals("000000000000000000000001", CloudKeys.hex(CloudFormat.nonce(0, true)))
        assertEquals("000000000000000000000500", CloudKeys.hex(CloudFormat.nonce(5, false)))
        assertNotEquals(CloudKeys.hex(CloudFormat.nonce(1, false)), CloudKeys.hex(CloudFormat.nonce(1, true)))
        assertNotEquals(CloudKeys.hex(CloudFormat.nonce(1, false)), CloudKeys.hex(CloudFormat.nonce(2, false)))
        // JCA refuses to encrypt twice with one key and nonce, so the format could not even be written that way.
        val cipher = CloudFormat.gcm(Cipher.ENCRYPT_MODE, ByteArray(32), CloudFormat.nonce(0, false), ByteArray(0))
        assertEquals(16, cipher.doFinal(ByteArray(0)).size)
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
        val segment = CloudSeal.seal(master, CloudFormat.KIND_INDEX, CloudFormat.NO_ID, CloudEntry.lines(listOf(a, b, newer)))
        val read = CloudEntry.parseLines(CloudSeal.open(master, CloudFormat.KIND_INDEX, CloudFormat.NO_ID, segment))
        assertEquals(3, read.size)
        val merged = CloudEntry.merge(read)
        assertEquals(2, merged.size)
        assertEquals("cd".repeat(32), merged.first { it.id == a.id }.sha256)
        assertFalse(String(segment, Charsets.ISO_8859_1).contains("IMG_2"))
    }

    @Test
    fun aRepositoryOpensWithItsCodeAndNoOtherAndTheCheckSaysWhichIsWrong() {
        val code = RecoveryCode.generate()
        val other = RecoveryCode.generate()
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
        assertNull(CloudRepo.parseRepo("{\"gcb\":1,\"check\":\"x\",\"extra\":2}".toByteArray()))
        assertNull(CloudRepo.parseRepo("not json".toByteArray()))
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
}

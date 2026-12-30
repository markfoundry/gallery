package com.markfoundry.sealedbucket.backup.cloud.rust

import java.io.File
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The pipeline, end to end, with the four calls the Rust layer has today: the host library is built by Gradle, JNA loads it from
 * `jna.library.path` (the bindings check their contract version and every function's checksum on that first load), and what the committed
 * vectors hold opens through it. Not a test of the format (the Rust crate and the vectors do that): a test that the bridge carries bytes,
 * kinds, ids and errors the right way.
 */
class RustBridgeSmokeTest {
    private val vectors = File("../../vectors")
    private val expected = JSONObject(File(vectors, "repo/expected.json").readText())

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    /** The first 16 bytes of the cloud code's 32 characters (5 bits each): the key material that opens the key object. */
    private fun codeMaterial(code: String): ByteArray {
        val alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        val bits = code.filter { it != '-' }.flatMap { c -> (4 downTo 0).map { (alphabet.indexOf(c) shr it) and 1 } }
        return ByteArray(16) { b -> (0 until 8).fold(0) { acc, i -> acc shl 1 or bits[b * 8 + i] }.toByte() }
    }

    private val thumb = expected.getJSONObject("thumbnail")
    private val thumbId = unhex(thumb.getString("id"))
    private val kObject get() = File(vectors, "repo/bucket/k").readBytes()
    private val thumbObject get() = File(vectors, "repo/bucket/t/${thumb.getString("id")}").readBytes()

    /** The 32 bytes M inside the key object (a version byte, then M). */
    private fun master(): ByteArray {
        val k = RustFormat.openObject(codeMaterial(expected.getString("code")), KIND_KEY, ByteArray(32), kObject)
        assertEquals(33, k.size)
        assertEquals(1, k[0].toInt())
        return k.copyOfRange(1, 33)
    }

    @Test
    fun theLibraryIsTheOneGradleBuilt() {
        // Without this a missing path would not fail here: JNA would look in the system folders and the test would be about something else.
        val dir = File(System.getProperty("jna.library.path") ?: "")
        assertTrue("jna.library.path names no folder with the built library: $dir", File(dir, "libgcb_ffi.dylib").isFile)
    }

    @Test
    fun theCommittedKeyObjectAndThumbnailOpen() {
        val plain = RustFormat.openObject(master(), KIND_THUMB, thumbId, thumbObject)
        assertEquals(thumb.getInt("size"), plain.size)
        assertEquals(thumb.getString("sha256"), hex(sha256(plain)))
    }

    @Test
    fun anObjectSealedHereReopensAndAChangedByteIsRefused() {
        val m = master()
        val sealed = RustFormat.sealObject(m, KIND_THUMB, thumbId, "a thumbnail".toByteArray(), null)
        assertArrayEquals("a thumbnail".toByteArray(), RustFormat.openObject(m, KIND_THUMB, thumbId, sealed))
        val changed = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        try {
            RustFormat.openObject(m, KIND_THUMB, thumbId, changed)
            fail("a changed byte opened")
        } catch (e: FormatRefusal) {
            assertEquals(FormatRefusal.Why.TAG, e.why)
        }
    }

    @Test
    fun theKindAndTheIdTravelAsGiven() {
        val m = master()
        val sealed = RustFormat.sealObject(m, KIND_THUMB, thumbId, "x".toByteArray(), null)
        val otherId = thumbId.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        for ((kind, id) in listOf(KIND_SEGMENT to thumbId, KIND_THUMB to otherId)) {
            try {
                RustFormat.openObject(m, kind, id, sealed)
                fail("opened as kind $kind of another id")
            } catch (_: FormatRefusal) {
            }
        }
    }

    @Test
    fun aDerivedKeyIsThirtyTwoBytesAndFollowsItsInputs() {
        val m = master()
        val header = thumbObject.copyOfRange(0, 24)
        val key = RustFormat.deriveKey(m, KIND_THUMB, thumbId, header)
        assertEquals(32, key.size)
        assertArrayEquals(key, RustFormat.deriveKey(m, KIND_THUMB, thumbId, header))
        val otherId = thumbId.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertTrue(!key.contentEquals(RustFormat.deriveKey(m, KIND_THUMB, otherId, header)))
        // The header says it is a thumbnail: asking for the key of another kind is refused, so the kind crosses as given.
        try {
            RustFormat.deriveKey(m, KIND_SEGMENT, thumbId, header)
            fail("a key of the wrong kind was derived")
        } catch (e: FormatRefusal) {
            assertEquals(FormatRefusal.Why.DAMAGED, e.why)
        }
    }

    @Test
    fun theSignerReproducesTheS3DocumentationExample() {
        // "GET with a Range" of the AWS documentation. The example key is built from halves, so no key-shaped literal sits in the source.
        val kid = "AKIA" + "IOSFODNN7EXAMPLE"
        val kmat = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLE" + "KEY"
        val emptySha = hex(sha256(ByteArray(0)))
        val signed = RustFormat.signRequest(
            kid, kmat, "us-east-1", "GET", "/test.txt", emptyList(),
            listOf("Host" to "examplebucket.s3.amazonaws.com", "Range" to "bytes=0-9"), emptySha, 1_369_353_600_000L,
        )
        assertEquals(listOf("x-amz-date", "x-amz-content-sha256", "Authorization"), signed.map { it.first })
        assertEquals("20130524T000000Z", signed[0].second)
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=$kid/20130524/us-east-1/s3/aws4_request, " +
                "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date, Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41",
            signed[2].second,
        )
    }

    private companion object {
        // The kinds of docs/CLOUD_BACKUP.md section 2: 1 original, 2 thumbnail, 3 segment, 4 key object, 5 share.
        const val KIND_THUMB = 2
        const val KIND_SEGMENT = 3
        const val KIND_KEY = 4
    }
}

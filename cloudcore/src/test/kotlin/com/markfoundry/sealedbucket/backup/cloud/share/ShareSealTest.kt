package com.markfoundry.sealedbucket.backup.cloud.share

import com.markfoundry.sealedbucket.backup.cloud.CloudCryptoException
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudSeal
import com.markfoundry.sealedbucket.backup.cloud.hkdfSha256
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudFormat as OracleFormat
import com.markfoundry.sealedbucket.oracle.backup.cloud.SealedBucketInternal as OracleInternal
import java.io.ByteArrayOutputStream
import java.util.Random
import javax.crypto.Cipher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Kind 5, the share manifest (docs/WEB_SHARING.md section 3): the round trip, and every way an object that is not this manifest is refused. */
class ShareSealTest {
    private val rnd = Random(5)
    private fun bytes(n: Int) = ByteArray(n).also(rnd::nextBytes)
    private val s = bytes(32)
    private val id = ShareId.random(::bytes)
    private val chunk = 1 shl 16

    private fun refused(what: String, block: () -> Unit) {
        try {
            block()
            fail("$what was opened")
        } catch (_: CloudCryptoException) {
        }
    }

    /**
     * An object sealed by hand: [header] as given (any kind, exponent or reserved bytes), the key of **kind 5** for [id] (what a reader that skipped the header
     * check would derive), and the chunks of [plain] in 64 KiB with the flags [lastFlags] says (by default only the last one is the last). The cipher is
     * the oracle's (the old JCA code), so the Rust-backed [ShareSeal] opens what another implementation wrote.
     */
    @OptIn(OracleInternal::class)
    private fun handMade(header: ByteArray, plain: ByteArray, lastFlags: (Int, Int) -> Boolean = { i, n -> i == n - 1 }): ByteArray {
        val salt = header.copyOfRange(8, 24)
        val id32 = id.id32()
        val key = hkdfSha256(s, salt, "gcb1/obj".toByteArray() + byteArrayOf(5) + id32, 32)
        val aad = "gcb1".toByteArray() + header + id32
        val n = maxOf(1, (plain.size + chunk - 1) / chunk)
        val out = ByteArrayOutputStream().also { it.write(header) }
        for (i in 0 until n) {
            val part = plain.copyOfRange(i * chunk, minOf(plain.size, (i + 1) * chunk))
            out.write(OracleFormat.gcm(Cipher.ENCRYPT_MODE, key, OracleFormat.nonce(i.toLong(), lastFlags(i, n)), aad).doFinal(part))
        }
        return out.toByteArray()
    }

    private fun header(kind: Int = 5, exponent: Int = 16, reserved: Int = 0) = ByteArray(24).also {
        "GCB".toByteArray().copyInto(it)
        it[3] = 1
        it[4] = kind.toByte()
        it[5] = exponent.toByte()
        it[6] = reserved.toByte()
        bytes(16).copyInto(it, 8)
    }

    @Test
    fun aManifestOpensWithItsOwnSAndNameAtEverySize() {
        for (size in listOf(0, 1, 1000, chunk - 1, chunk, chunk + 1, 3 * chunk + 17)) {
            val plain = bytes(size)
            val sealed = ShareSeal.seal(s, id, plain)
            assertEquals("kind 5", 5, sealed[4].toInt())
            assertEquals("exponent 16", 16, sealed[5].toInt())
            assertEquals(CloudFormat.objectLength(CloudFormat.KIND_SHARE, size.toLong()), sealed.size.toLong())
            assertArrayEquals("size $size", plain, ShareSeal.open(s, id, sealed))
        }
    }

    @Test
    fun theKeyIsMadeFromSTheHeaderSaltAndTheNamePaddedWithZeros() {
        // What the viewer derives (section 3): HKDF(S, salt, "gcb1/obj" || 0x05 || the 16 bytes of the name || 16 zero bytes), AAD "gcb1" || header || id32.
        val plain = bytes(100)
        val made = handMade(header(), plain)
        assertArrayEquals(plain, ShareSeal.open(s, id, made))
        assertArrayEquals(ByteArray(32).also { out -> for (i in 0 until 16) out[i] = id.hex.substring(2 * i, 2 * i + 2).toInt(16).toByte() }, id.id32())
    }

    @Test
    fun everyWriteHasAFreshSalt() {
        val plain = bytes(10)
        val a = ShareSeal.seal(s, id, plain)
        val b = ShareSeal.seal(s, id, plain)
        assertFalse(a.copyOfRange(8, 24).contentEquals(b.copyOfRange(8, 24)))
        assertFalse(a.contentEquals(b))
    }

    @Test
    fun anotherKindIsRefusedEvenWithTheKeyOfAManifest() {
        // Sealed with the kind 5 key and its own header in the AAD: only the header check tells it apart.
        for (kind in listOf(1, 2, 3, 4, 6)) refused("kind $kind") { ShareSeal.open(s, id, handMade(header(kind = kind), bytes(50))) }
        refused("a segment of the same name and S") { ShareSeal.open(s, id, CloudSeal.seal(s, CloudFormat.KIND_INDEX, id.id32(), bytes(50))) }
        val manifest = ShareSeal.seal(s, id, bytes(50))
        refused("a manifest read as a segment") { CloudSeal.open(s, CloudFormat.KIND_INDEX, id.id32(), manifest) }
    }

    @Test
    fun anyExponentButSixteenIsRefused() {
        // A chunk size is never taken from an object: one sealed under exponent 20 with the right key opens for a reader that skipped the check.
        for (e in listOf(0, 15, 17, 20, 30)) refused("exponent $e") { ShareSeal.open(s, id, handMade(header(exponent = e), bytes(40))) }
        refused("a reserved byte") { ShareSeal.open(s, id, handMade(header(reserved = 1), bytes(40))) }
        assertEquals(16, CloudFormat.chunkLog2(CloudFormat.KIND_SHARE))
        assertEquals(16, CloudFormat.header(CloudFormat.KIND_SHARE, ByteArray(16))[5].toInt())
    }

    @Test
    fun anotherNameOrAnotherSDoesNotOpen() {
        val sealed = ShareSeal.seal(s, id, bytes(70))
        refused("another name") { ShareSeal.open(s, ShareId.random(::bytes), sealed) }
        refused("another S") { ShareSeal.open(bytes(32), id, sealed) }
        refused("an S of the wrong length") { ShareSeal.open(s.copyOf(31), id, sealed) }
    }

    @Test
    fun aCutReorderedOrChangedObjectIsRefused() {
        val sealed = ShareSeal.seal(s, id, bytes(3 * chunk + 5))
        val step = chunk + 16
        refused("cut at a chunk boundary") { ShareSeal.open(s, id, sealed.copyOf(24 + 3 * step)) }
        refused("cut inside a chunk") { ShareSeal.open(s, id, sealed.copyOf(24 + step + 100)) }
        refused("the header only") { ShareSeal.open(s, id, sealed.copyOf(24)) }
        refused("shorter than a header") { ShareSeal.open(s, id, sealed.copyOf(10)) }
        val swapped = sealed.copyOf().also { sealed.copyInto(it, 24, 24 + step, 24 + 2 * step); sealed.copyInto(it, 24 + step, 24, 24 + step) }
        refused("two chunks swapped") { ShareSeal.open(s, id, swapped) }
        val flipped = sealed.copyOf().also { it[24 + 7] = (it[24 + 7].toInt() xor 1).toByte() }
        refused("a changed byte") { ShareSeal.open(s, id, flipped) }
        val salted = sealed.copyOf().also { it[9] = (it[9].toInt() xor 1).toByte() }
        refused("a changed salt") { ShareSeal.open(s, id, salted) }
    }

    @Test
    fun aChunkWithTheWrongFlagIsRefused() {
        refused("one chunk that does not say it is the last") { ShareSeal.open(s, id, handMade(header(), bytes(30)) { _, _ -> false }) }
        refused("a first chunk that says it is the last") { ShareSeal.open(s, id, handMade(header(), bytes(chunk + 30)) { _, _ -> true }) }
        assertEquals(chunk + 30, ShareSeal.open(s, id, handMade(header(), bytes(chunk + 30))).size)
    }

    @Test
    fun anObjectLongerThanTheBiggestManifestIsRefusedBeforeItIsOpened() {
        // A real kind 5 object of 8 MiB and one byte, sealed past the writer's own limit: it would open without the cap.
        val big = CloudSeal.seal(s, CloudFormat.KIND_SHARE, id.id32(), ByteArray(ShareSeal.MAX_PLAIN + 1))
        refused("8 MiB and a byte") { ShareSeal.open(s, id, big) }
        assertEquals(ShareSeal.MAX_PLAIN, ShareSeal.open(s, id, CloudSeal.seal(s, CloudFormat.KIND_SHARE, id.id32(), ByteArray(ShareSeal.MAX_PLAIN))).size)
        try {
            ShareSeal.seal(s, id, ByteArray(ShareSeal.MAX_PLAIN + 1))
            fail("a writer never makes one")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun aNameIsExactlyThirtyTwoLowerCaseHexCharacters() {
        val good = "0123456789abcdef0123456789abcdef"
        assertEquals(good, ShareId.parse(good)!!.hex)
        assertEquals("s/$good", ShareId.parse(good)!!.objectName)
        for (bad in listOf("", good.dropLast(1), good + "0", good.uppercase(), good.replaceFirst('a', 'g'), "s/$good", " $good", "$good/", good.dropLast(2) + "١٢")) {
            assertNull("[$bad]", ShareId.parse(bad))
        }
        assertFalse("an id never prints itself", ShareId.parse(good).toString().contains(good))
        assertTrue(ShareId.parse(good) == ShareId.parse(good))
    }

    @Test
    fun sealingAManifestWipesItsKeysWhetherItWasSealedOrNot() {
        fun manifest(title: String?, k: ByteArray, t: ByteArray) =
            ShareManifest(1_000, 0, title, listOf(ShareManifest.Item("ab".repeat(32), "a.jpg", "image/jpeg", 10, 1, 1, 0, k, t, null)))
        val k = bytes(32)
        val t = bytes(32)
        val text = manifest(null, k.copyOf(), t.copyOf()).toBytes()
        val sealed = ShareSeal.sealManifest(s, id, manifest(null, k, t))
        assertTrue("K_o and K_t are wiped once sealed", (k + t).all { it == 0.toByte() })
        assertArrayEquals(text, ShareSeal.open(s, id, sealed))
        val k2 = bytes(32)
        val t2 = bytes(32)
        try {
            ShareSeal.sealManifest(s, id, manifest("t".repeat(ShareSeal.MAX_PLAIN), k2, t2))
            fail("a manifest over 8 MiB was sealed")
        } catch (_: IllegalArgumentException) {
        }
        assertTrue("and when it could not be", (k2 + t2).all { it == 0.toByte() })
    }
}

package com.markfoundry.gallery.vault

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.GeneralSecurityException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CryptoTest {
    @Test
    fun streamingRoundTripWithTinkOnTheJvm() {
        val keys = VaultKeys.generate()
        val plain = randomBytes(300_000)
        val out = ByteArrayOutputStream()
        keys.media.newEncryptingStream(out, Labels.media("a")).use { it.write(plain) }
        val back = keys.media.newDecryptingStream(ByteArrayInputStream(out.toByteArray()), Labels.media("a")).readBytes()
        assertArrayEquals(plain, back)
    }

    @Test
    fun keysSurviveSerialization() {
        val keys = VaultKeys.generate()
        val sealed = keys.meta.encrypt("hello".toByteArray(), Labels.index("v"))
        val again = VaultKeys.fromBytes(keys.toBytes())
        assertEquals("hello", String(again.meta.decrypt(sealed, Labels.index("v"))))
    }

    @Test
    fun damagedKeyBytesAreRefused() {
        val bytes = VaultKeys.generate().toBytes()
        assertThrows(GeneralSecurityException::class.java) { VaultKeys.fromBytes(bytes.copyOf(bytes.size - 3)) }
        assertThrows(GeneralSecurityException::class.java) { VaultKeys.fromBytes(byteArrayOf(9) + bytes.copyOfRange(1, bytes.size)) }
    }

    @Test
    fun gcmRefusesAWrongKeyAChangedByteAndOtherAssociatedData() {
        val key = randomBytes(32)
        val sealed = Gcm.seal(key, "data".toByteArray(), "ad".toByteArray())
        assertEquals("data", String(Gcm.open(key, sealed, "ad".toByteArray())))
        assertThrows(GeneralSecurityException::class.java) { Gcm.open(randomBytes(32), sealed, "ad".toByteArray()) }
        assertThrows(GeneralSecurityException::class.java) { Gcm.open(key, sealed, "other".toByteArray()) }
        val flipped = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertThrows(GeneralSecurityException::class.java) { Gcm.open(key, flipped, "ad".toByteArray()) }
        assertThrows(GeneralSecurityException::class.java) { Gcm.open(key, ByteArray(5), "ad".toByteArray()) }
    }

    @Test
    fun gcmUsesAFreshNonceEachTime() {
        val key = randomBytes(32)
        assertNotEquals(Gcm.seal(key, ByteArray(4), ByteArray(0)).toHex(), Gcm.seal(key, ByteArray(4), ByteArray(0)).toHex())
    }

    @Test
    fun hkdfMatchesRfc5869TestCase1() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = ByteArray(13) { it.toByte() }
        val info = ByteArray(10) { (0xf0 + it).toByte() }
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            hkdfSha256(ikm, salt, info, 42).toHex(),
        )
    }

    @Test
    fun sha256HexOfKnownInput() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            sha256Hex(ByteArrayInputStream("abc".toByteArray())),
        )
    }
}

internal fun randomBytes(n: Int): ByteArray = Rng.bytes(n)

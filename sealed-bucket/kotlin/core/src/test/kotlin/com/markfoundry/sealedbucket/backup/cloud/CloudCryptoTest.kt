package com.markfoundry.sealedbucket.backup.cloud

import java.security.GeneralSecurityException
import java.security.SecureRandom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The cloud format's own AES-GCM, HKDF and random bytes, held to known answers (the vault's copy is held to the same ones, CryptoTest). */
class CloudCryptoTest {
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun hkdfMatchesRfc5869TestCase1() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = ByteArray(13) { it.toByte() }
        val info = ByteArray(10) { (0xf0 + it).toByte() }
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", hkdfSha256(ikm, salt, info, 42).hex())
    }

    @Test
    fun gcmMatchesAFixedVectorFromWebCrypto() {
        val k = ByteArray(32) { it.toByte() }
        val nonces = object : SecureRandom() {
            override fun nextBytes(bytes: ByteArray) = bytes.indices.forEach { bytes[it] = (0xa0 + it).toByte() }
        }
        val expected = "a0a1a2a3a4a5a6a7a8a9aaab957d1d4120af22dd1706ecb673d64fc43df573b7cf4741dc06b9c17c72"
        assertEquals(expected, Gcm.seal(k, "sealed bucket".toByteArray(), "gcb1/test".toByteArray(), nonces).hex())
        assertEquals("sealed bucket", String(Gcm.open(k, bytes(expected), "gcb1/test".toByteArray())))
    }

    @Test
    fun gcmRefusesAnotherKeyAChangedByteOtherDataAndAShortBlob() {
        val k = Rng.bytes(32)
        val sealed = Gcm.seal(k, "data".toByteArray(), "ad".toByteArray())
        assertThrows(GeneralSecurityException::class.java) { Gcm.open(Rng.bytes(32), sealed, "ad".toByteArray()) }
        assertThrows(GeneralSecurityException::class.java) { Gcm.open(k, sealed, "other".toByteArray()) }
        val flipped = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertThrows(GeneralSecurityException::class.java) { Gcm.open(k, flipped, "ad".toByteArray()) }
        assertThrows(GeneralSecurityException::class.java) { Gcm.open(k, ByteArray(5), "ad".toByteArray()) }
        assertNotEquals("a fresh nonce each time", Gcm.seal(k, ByteArray(4), ByteArray(0)).hex(), Gcm.seal(k, ByteArray(4), ByteArray(0)).hex())
    }
}

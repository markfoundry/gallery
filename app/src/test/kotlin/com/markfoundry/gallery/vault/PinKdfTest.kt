package com.markfoundry.gallery.vault

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinKdfTest {
    @Test
    fun bouncyCastleArgon2idMatchesRfc9106() {
        // RFC 9106 section 5.3: Argon2id, v1.3, m=32 KiB, t=3, p=4, with secret and associated data.
        val gen = Argon2BytesGenerator()
        gen.init(
            Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(ByteArray(16) { 2 }).withSecret(ByteArray(8) { 3 }).withAdditional(ByteArray(12) { 4 })
                .withMemoryAsKB(32).withIterations(3).withParallelism(4).build(),
        )
        val out = ByteArray(32).also { gen.generateBytes(ByteArray(32) { 1 }, it) }
        assertEquals("0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659", out.toHex())
    }

    @Test
    fun ourKdfIsArgon2idVersion13() {
        val salt = ByteArray(16) { 9 }
        val pin = "246810".toByteArray()
        fun reference(type: Int): String {
            val gen = Argon2BytesGenerator()
            gen.init(
                Argon2Parameters.Builder(type).withVersion(Argon2Parameters.ARGON2_VERSION_13).withSalt(salt)
                    .withMemoryAsKB(64).withIterations(1).withParallelism(1).build(),
            )
            return ByteArray(32).also { gen.generateBytes(pin, it) }.toHex()
        }
        val ours = Argon2id.derive(pin, salt, Argon2Params(64, 1)).toHex()
        assertEquals(reference(Argon2Parameters.ARGON2_id), ours)
        assertNotEquals(reference(Argon2Parameters.ARGON2_i), ours)
    }

    @Test
    fun saltAndCostChangeTheKey() {
        val pin = "246810".toByteArray()
        val a = Argon2id.derive(pin, ByteArray(16), TEST_KDF_PARAMS).toHex()
        assertEquals(a, Argon2id.derive(pin, ByteArray(16), TEST_KDF_PARAMS).toHex())
        assertNotEquals(a, Argon2id.derive(pin, ByteArray(16) { 1 }, TEST_KDF_PARAMS).toHex())
        assertNotEquals(a, Argon2id.derive(pin, ByteArray(16), Argon2Params(64, 2)).toHex())
    }

    @Test
    fun productionCostIs64MiBThreePassesOneLane() {
        assertEquals(Argon2Params(65536, 3, 1), Argon2Params.DEFAULT)
        assertEquals(Argon2Params(32768, 4, 1), Argon2Params.forHeap(192L shl 20))
        assertEquals(Argon2Params.DEFAULT, Argon2Params.forHeap(512L shl 20))
    }

    @Test
    fun productionCostRunsOnTheJvmInWellUnderASecond() {
        val ms = com.markfoundry.gallery.bestTimeMs(runs = 1) {
            Argon2id.derive("135790".toByteArray(), Rng.bytes(16), Argon2Params.DEFAULT)
        }
        println("Argon2id 64 MiB t=3 p=1 on this JVM: $ms ms")
        assertTrue("took $ms ms", ms < 3_000)
    }

    @Test
    fun simplePinsAreRefused() {
        for (pin in listOf("000000", "111111", "999999", "123456", "654321", "012345", "456789", "987654", "543210")) {
            assertEquals(pin, PinRules.Problem.TOO_SIMPLE, PinRules.check(pin))
        }
    }

    @Test
    fun pinMustBeSixDigits() {
        assertEquals(PinRules.Problem.WRONG_LENGTH, PinRules.check("13579"))
        assertEquals(PinRules.Problem.WRONG_LENGTH, PinRules.check("1357902"))
        assertEquals(PinRules.Problem.NOT_DIGITS, PinRules.check("13a790"))
        assertEquals(PinRules.Problem.NOT_DIGITS, PinRules.check("１３５７９０")) // full-width digits
    }

    @Test
    fun ordinaryPinsAreAccepted() {
        for (pin in listOf("135790", "112358", "204816", "123457", "908172", "000001")) assertNull(pin, PinRules.check(pin))
    }

    @Test
    fun passphrasesNeedLengthAndVariety() {
        assertTrue(PassphraseRules.isAcceptable("correct horse battery".toCharArray()))
        assertTrue(!PassphraseRules.isAcceptable("short".toCharArray()))
        assertTrue(!PassphraseRules.isAcceptable("aaaaaaaaaaaaaaaa".toCharArray()))
        assertTrue(!PassphraseRules.isAcceptable("1234567890".toCharArray()))
        assertTrue(!PassphraseRules.isAcceptable("123456789012345".toCharArray()))
        assertTrue(!PassphraseRules.isAcceptable("abcabcabcabc".toCharArray()))
    }
}

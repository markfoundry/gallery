package com.markfoundry.gallery.ml

import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test

/**
 * The layout [KeystoreKeyWrapper] stores the face data key in ([IvPrefixedGcm]), run with a software AES key. What
 * stays Android-only and is not tested here: making the Keystore key (no user authentication, never exported),
 * finding it by alias, and deleting it; see docs/models.md, section 9.
 */
class KeyWrapFormatTest {
    private fun key(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256, SecureRandom()) }.generateKey()

    private fun expectSecurityError(block: () -> Unit) {
        try {
            block()
            fail("expected GeneralSecurityException")
        } catch (_: GeneralSecurityException) {
        }
    }

    @Test
    fun aWrappedKeyIsIvThenCiphertextAndOpensWithTheSameKey() {
        val k = key()
        val plain = ByteArray(FaceCipher.KEY_BYTES) { it.toByte() }
        val wrapped = IvPrefixedGcm.seal(k, plain)
        assertEquals(IvPrefixedGcm.IV_BYTES + plain.size + IvPrefixedGcm.TAG_BITS / 8, wrapped.size)
        assertArrayEquals(plain, IvPrefixedGcm.open(k, wrapped))
    }

    @Test
    fun everyWrapGetsItsOwnIv() {
        val k = key()
        val a = IvPrefixedGcm.seal(k, ByteArray(32))
        val b = IvPrefixedGcm.seal(k, ByteArray(32))
        assertFalse(a.copyOf(IvPrefixedGcm.IV_BYTES).contentEquals(b.copyOf(IvPrefixedGcm.IV_BYTES)))
    }

    @Test
    fun aChangedByteOrAnotherKeyIsASecurityError() {
        val k = key()
        val wrapped = IvPrefixedGcm.seal(k, ByteArray(32) { 9 })
        for (i in listOf(0, IvPrefixedGcm.IV_BYTES, wrapped.lastIndex)) {
            val bad = wrapped.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            expectSecurityError { IvPrefixedGcm.open(k, bad) }
        }
        expectSecurityError { IvPrefixedGcm.open(key(), wrapped) }
    }

    @Test
    fun aTruncatedFileIsASecurityErrorNotAnArgumentError() {
        // A face.key cut short (disk full) must read as "cannot unwrap", which PeopleRuntime handles by starting over.
        val k = key()
        for (n in listOf(0, 5, IvPrefixedGcm.IV_BYTES, IvPrefixedGcm.IV_BYTES + 15)) expectSecurityError { IvPrefixedGcm.open(k, ByteArray(n)) }
    }
}

package com.markfoundry.sealedbucket.oracle.backup.cloud

import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// The cloud format's AES-GCM, HKDF and random bytes, plain javax.crypto. The vault keeps its own copy (vault/Crypto.kt): neither reaches
// into the other, and both are held to the same known answers (CloudCryptoTest, CryptoTest).

/** AES-256-GCM with a random 96-bit nonce for the key wrappers: `nonce || ciphertext || tag`. */
@SealedBucketInternal
object Gcm {
    private const val NONCE = 12
    private const val TAG_BITS = 128

    fun seal(key: ByteArray, plain: ByteArray, ad: ByteArray, random: SecureRandom = Rng.secure): ByteArray {
        val nonce = ByteArray(NONCE).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(ad)
        return nonce + cipher.doFinal(plain)
    }

    /** Throws [GeneralSecurityException] for a wrong key, a changed byte or the wrong [ad]. */
    fun open(key: ByteArray, sealed: ByteArray, ad: ByteArray): ByteArray {
        if (sealed.size < NONCE + TAG_BITS / 8) throw GeneralSecurityException("too short")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, sealed, 0, NONCE))
        cipher.updateAAD(ad)
        return cipher.doFinal(sealed, NONCE, sealed.size - NONCE)
    }
}

/** HKDF-SHA256 (RFC 5869). */
@SealedBucketInternal
fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
    require(length in 1..255 * 32)
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(if (salt.isEmpty()) ByteArray(32) else salt, "HmacSHA256"))
    val prk = mac.doFinal(ikm)
    mac.init(SecretKeySpec(prk, "HmacSHA256"))
    val out = ByteArray(length)
    var block = ByteArray(0)
    var done = 0
    var counter = 1
    while (done < length) {
        mac.update(block)
        mac.update(info)
        mac.update(counter.toByte())
        block = mac.doFinal()
        val n = minOf(block.size, length - done)
        System.arraycopy(block, 0, out, done, n)
        done += n
        counter++
    }
    prk.fill(0)
    return out
}

internal object Rng {
    val secure: SecureRandom by lazy { SecureRandom() }

    fun bytes(n: Int): ByteArray = ByteArray(n).also(secure::nextBytes)
}

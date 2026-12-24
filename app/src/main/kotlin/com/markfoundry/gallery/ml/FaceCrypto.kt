package com.markfoundry.gallery.ml

import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Wraps the face data key with a key that stays inside the Android Keystore ([KeystoreKeyWrapper]).
 * Tests use an in-memory fake. Only the 32-byte data key goes through it, once per process, because a
 * Keystore operation is an IPC call: far too slow for one call per face.
 */
interface KeyWrapper {
    /** Encrypts [plain]; the result carries its own IV. */
    fun wrap(plain: ByteArray): ByteArray

    fun unwrap(wrapped: ByteArray): ByteArray

    /** Deletes the wrapping key: anything wrapped with it can never be read again. */
    fun destroy()
}

/**
 * AES-256-GCM for small rows (an embedding, a name): a random 12-byte IV per blob, a 16-byte tag, and
 * associated data naming the row, so a blob copied onto another row fails to open.
 */
class FaceCipher(key: ByteArray) {
    private val spec: SecretKeySpec

    init {
        require(key.size == KEY_BYTES) { "FaceCipher: key must be $KEY_BYTES bytes" }
        spec = SecretKeySpec(key.copyOf(), "AES")
    }

    fun seal(plain: ByteArray, aad: String): ByteArray {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.ENCRYPT_MODE, spec, GCMParameterSpec(TAG_BITS, iv))
        c.updateAAD(aad.toByteArray(Charsets.UTF_8))
        return iv + c.doFinal(plain)
    }

    /** Throws a GeneralSecurityException when the blob was changed or belongs to another row. */
    fun open(sealed: ByteArray, aad: String): ByteArray {
        require(sealed.size >= OVERHEAD) { "FaceCipher: blob too short" }
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, spec, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
        c.updateAAD(aad.toByteArray(Charsets.UTF_8))
        return c.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
    }

    companion object {
        const val KEY_BYTES = 32
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        /** Bytes a sealed blob adds: IV + tag. */
        const val OVERHEAD = IV_BYTES + TAG_BITS / 8
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private val random = SecureRandom()
    }
}

/**
 * AES-GCM with the IV the cipher picked stored in front (12-byte IV, ciphertext, 16-byte tag): the layout of a wrapped
 * data key. [KeystoreKeyWrapper] runs it with its Keystore key (which picks its own IV), tests with a software key.
 */
object IvPrefixedGcm {
    const val IV_BYTES = 12
    const val TAG_BITS = 128
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    fun seal(key: SecretKey, plain: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.ENCRYPT_MODE, key)
        val iv: ByteArray? = c.iv
        if (iv == null || iv.size != IV_BYTES) throw GeneralSecurityException("IvPrefixedGcm: unexpected IV size ${iv?.size}")
        return iv + c.doFinal(plain)
    }

    /** Throws a GeneralSecurityException for a blob that is too short, changed, or sealed with another key. */
    fun open(key: SecretKey, wrapped: ByteArray): ByteArray {
        if (wrapped.size < IV_BYTES + TAG_BITS / 8) throw GeneralSecurityException("IvPrefixedGcm: blob too short")
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, wrapped, 0, IV_BYTES))
        return c.doFinal(wrapped, IV_BYTES, wrapped.size - IV_BYTES)
    }
}

/** The random data key, stored only wrapped, in one small file beside the database. */
class DataKeyFile(private val file: File, private val wrapper: KeyWrapper) {
    fun exists(): Boolean = file.isFile

    /** The data key; made (and stored wrapped) on first use. Throws when the stored key cannot be unwrapped. */
    @Synchronized
    fun loadOrCreate(): ByteArray {
        if (file.isFile) return wrapper.unwrap(file.readBytes())
        val key = ByteArray(FaceCipher.KEY_BYTES).also(SecureRandom()::nextBytes)
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeBytes(wrapper.wrap(key))
        if (!tmp.renameTo(file)) throw IOException("DataKeyFile: could not store the key")
        return key
    }

    /** Deletes the wrapped key and the wrapping key. */
    @Synchronized
    fun destroy() {
        file.delete()
        File(file.parentFile, "${file.name}.tmp").delete()
        wrapper.destroy()
    }
}

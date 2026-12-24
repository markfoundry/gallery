package com.markfoundry.gallery.vault

import com.google.crypto.tink.Aead
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Associated data for every ciphertext in the vault. Each label says what the bytes are and which item
 * or vault they belong to, so a file cannot be swapped for another item's file, a thumbnail cannot pass
 * for a photo, and a wrapper from one vault cannot unlock another.
 */
internal object Labels {
    fun media(uuid: String) = "pv1/media/$uuid".toByteArray()
    fun thumb(uuid: String) = "pv1/thumb/$uuid".toByteArray()
    fun meta(uuid: String) = "pv1/meta/$uuid".toByteArray()
    fun index(vaultId: String) = "pv1/index/$vaultId".toByteArray()
    fun journal(vaultId: String) = "pv1/journal/$vaultId".toByteArray()
    fun pinWrap(vaultId: String) = "pv1/wrap/pin/$vaultId".toByteArray()
    fun deviceWrap(vaultId: String) = "pv1/wrap/device/$vaultId".toByteArray()
    fun biometricWrap(vaultId: String) = "pv1/wrap/biometric/$vaultId".toByteArray()
    fun recoveryWrap(vaultId: String) = "pv1/wrap/recovery/$vaultId".toByteArray()
    fun recoveryKek() = "pv1/kek/recovery".toByteArray()
    fun exportKey(exportId: String) = "pv1/export/key/$exportId".toByteArray()
    fun exportPassphrase(exportId: String) = "pv1/export/passphrase/$exportId".toByteArray()
}

internal object TinkSetup {
    private val registered by lazy {
        AeadConfig.register()
        StreamingAeadConfig.register()
    }

    fun ensure() = registered
}

/**
 * The vault's data keys: one random keyset per job. [media] (streaming AES-256-GCM-HKDF, 1 MiB segments)
 * encrypts photo and video files; [meta] (AES-256-GCM) encrypts the index, per-item metadata, thumbnails
 * and the import journal. Both are wrapped together, three ways, by [KeyHierarchy].
 */
class VaultKeys private constructor(
    private val mediaKeyset: KeysetHandle,
    private val metaKeyset: KeysetHandle,
) {
    internal val media: StreamingAead = mediaKeyset.getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
    internal val meta: Aead = metaKeyset.getPrimitive(RegistryConfiguration.get(), Aead::class.java)

    /** Secret bytes of both keysets, for wrapping. The caller wipes the array when done. */
    internal fun toBytes(): ByteArray {
        val a = TinkProtoKeysetFormat.serializeKeyset(mediaKeyset, InsecureSecretKeyAccess.get())
        val b = TinkProtoKeysetFormat.serializeKeyset(metaKeyset, InsecureSecretKeyAccess.get())
        val out = ByteBuffer.allocate(1 + 4 + a.size + 4 + b.size)
            .put(FORMAT).putInt(a.size).put(a).putInt(b.size).put(b).array()
        a.fill(0)
        b.fill(0)
        return out
    }

    companion object {
        private const val FORMAT: Byte = 1

        fun generate(): VaultKeys {
            TinkSetup.ensure()
            return VaultKeys(
                KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB),
                KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM),
            )
        }

        internal fun fromBytes(bytes: ByteArray): VaultKeys {
            TinkSetup.ensure()
            try {
                val buf = ByteBuffer.wrap(bytes)
                if (buf.get() != FORMAT) throw GeneralSecurityException("unknown key format")
                val a = ByteArray(buf.int).also { buf.get(it) }
                val b = ByteArray(buf.int).also { buf.get(it) }
                if (buf.hasRemaining()) throw GeneralSecurityException("trailing key bytes")
                val keys = VaultKeys(
                    TinkProtoKeysetFormat.parseKeyset(a, InsecureSecretKeyAccess.get()),
                    TinkProtoKeysetFormat.parseKeyset(b, InsecureSecretKeyAccess.get()),
                )
                a.fill(0)
                b.fill(0)
                return keys
            } catch (e: RuntimeException) { // BufferUnderflow, NegativeArraySize, IllegalArgument
                throw GeneralSecurityException("damaged key bytes", e)
            }
        }
    }
}

/** A fresh streaming keyset for one export file, independent of the vault's own keys. */
internal class ExportKey private constructor(private val handle: KeysetHandle) {
    val streaming: StreamingAead = handle.getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)

    fun toBytes(): ByteArray = TinkProtoKeysetFormat.serializeKeyset(handle, InsecureSecretKeyAccess.get())

    companion object {
        fun generate(): ExportKey {
            TinkSetup.ensure()
            return ExportKey(KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB))
        }

        fun fromBytes(bytes: ByteArray): ExportKey {
            TinkSetup.ensure()
            return ExportKey(TinkProtoKeysetFormat.parseKeyset(bytes, InsecureSecretKeyAccess.get()))
        }
    }
}

/** AES-256-GCM with a random 96-bit nonce for the key wrappers: `nonce || ciphertext || tag`. */
internal object Gcm {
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
internal fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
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

internal object B64 {
    fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    fun decode(text: String): ByteArray = Base64.getDecoder().decode(text)
}

internal fun ByteArray.toHex(): String {
    val chars = CharArray(size * 2)
    forEachIndexed { i, b ->
        chars[i * 2] = HEX[(b.toInt() shr 4) and 0xF]
        chars[i * 2 + 1] = HEX[b.toInt() and 0xF]
    }
    return String(chars)
}

private const val HEX = "0123456789abcdef"

internal fun sha256(): MessageDigest = MessageDigest.getInstance("SHA-256")

/** Reads [input] to the end and returns its SHA-256 in hex. [onBytes] gets each chunk's size. */
internal fun sha256Hex(input: InputStream, onBytes: (Int) -> Unit = {}): String {
    val md = sha256()
    val buf = ByteArray(COPY_BUFFER)
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        md.update(buf, 0, n)
        onBytes(n)
    }
    return md.digest().toHex()
}

internal const val COPY_BUFFER = 256 * 1024

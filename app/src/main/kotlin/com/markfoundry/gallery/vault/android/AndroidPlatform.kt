package com.markfoundry.gallery.vault.android

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.markfoundry.gallery.vault.BiometricCipher
import com.markfoundry.gallery.vault.BiometricKeys
import com.markfoundry.gallery.vault.DeviceKey
import com.markfoundry.gallery.vault.DeviceKeyChoice
import com.markfoundry.gallery.vault.Durability
import com.markfoundry.gallery.vault.KeyUnavailableException
import com.markfoundry.gallery.vault.VaultClock
import java.io.File
import java.io.FileOutputStream
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val KEYSTORE = "AndroidKeyStore"
private const val GCM = "AES/GCM/NoPadding"
private const val NONCE = 12
private val SEAL_LOCK = Any()

private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

private fun aesSpec(alias: String): KeyGenParameterSpec.Builder =
    KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)

private fun generate(spec: KeyGenParameterSpec): SecretKey =
    KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()

/** AES-256-GCM in the Android Keystore (TEE), usable without authentication, never leaving the hardware. */
internal class KeystoreDeviceKey(private val alias: String = "photos_vault_device") : DeviceKey {
    override fun seal(plain: ByteArray, ad: ByteArray): ByteArray {
        // One check-and-make at a time: two first seals must not each make a key, the second would orphan what the first sealed (DeviceKeyChoice).
        val key = synchronized(SEAL_LOCK) {
            val store = keyStore()
            DeviceKeyChoice.forSealing(
                hasAlias = { store.containsAlias(alias) },
                read = { store.getKey(alias, null) as? SecretKey },
                make = { generate(aesSpec(alias).build()) },
            )
        }
        val cipher = Cipher.getInstance(GCM)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(ad)
        return cipher.iv + cipher.doFinal(plain)
    }

    override fun open(sealed: ByteArray, ad: ByteArray): ByteArray {
        val key = try {
            keyStore().getKey(alias, null) as? SecretKey
        } catch (e: GeneralSecurityException) {
            throw KeyUnavailableException("keystore unreadable", e)
        } ?: throw KeyUnavailableException("device key missing")
        try {
            val cipher = Cipher.getInstance(GCM)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, NONCE))
            cipher.updateAAD(ad)
            return cipher.doFinal(sealed, NONCE, sealed.size - NONCE)
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw KeyUnavailableException("device key invalidated", e)
        } catch (e: ProviderException) { // keystore daemon trouble
            throw KeyUnavailableException("keystore error", e)
        }
    }

    override fun delete() = keyStore().deleteEntry(alias)
}

/**
 * The biometric key: BIOMETRIC_STRONG only (no device credential, so the phone's own PIN never opens the
 * vault), authentication for every use, invalidated when biometrics are enrolled.
 */
internal class KeystoreBiometricKeys(private val context: Context, private val alias: String = "photos_vault_biometric") : BiometricKeys {
    override fun isAvailable(): Boolean =
        context.getSystemService(BiometricManager::class.java)
            ?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    override fun newEncryptCipher(): Cipher {
        delete()
        val key = generate(
            aesSpec(alias)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                .setInvalidatedByBiometricEnrollment(true)
                .build(),
        )
        return Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, key) }
    }

    override fun decryptCipher(iv: ByteArray): BiometricCipher {
        val key = try {
            keyStore().getKey(alias, null) as? SecretKey
        } catch (_: UnrecoverableKeyException) {
            // How older Android reports a key that new biometrics made unusable.
            return BiometricCipher.Invalidated
        } catch (_: Exception) {
            return BiometricCipher.Unavailable
        } ?: return BiometricCipher.Missing
        return try {
            BiometricCipher.Ready(Cipher.getInstance(GCM).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv)) })
        } catch (_: KeyPermanentlyInvalidatedException) {
            BiometricCipher.Invalidated
        } catch (_: GeneralSecurityException) {
            BiometricCipher.Unavailable
        } catch (_: ProviderException) { // keystore daemon trouble
            BiometricCipher.Unavailable
        }
    }

    override fun delete() {
        runCatching { keyStore().deleteEntry(alias) }
    }
}

internal object AndroidClock : VaultClock {
    override fun wallMs() = System.currentTimeMillis()
    override fun elapsedMs() = SystemClock.elapsedRealtime()
}

internal object AndroidDurability : Durability {
    override fun syncFile(out: FileOutputStream) = out.fd.sync()

    override fun syncDir(dir: File) {
        try {
            val fd = Os.open(dir.path, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(fd)
            } finally {
                Os.close(fd)
            }
        } catch (_: ErrnoException) {
        }
    }
}

package com.markfoundry.gallery.vault

import com.markfoundry.sealedbucket.backup.cloud.SecretWrap
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.GeneralSecurityException
import javax.crypto.Cipher

/**
 * Everything the vault needs from Android, behind small interfaces so the engine runs (and is tested) on
 * the JVM. Android implementations live in `vault/android`; in-memory fakes live in the tests.
 */
class VaultPlatform(
    val deviceKey: DeviceKey,
    /** Null when the phone has no strong biometric hardware. */
    val biometric: BiometricKeys?,
    val kdf: PasswordKdf = Argon2id,
    val pinParams: Argon2Params = Argon2Params.DEFAULT,
    val clock: VaultClock = VaultClock.System,
    val durability: Durability = Durability.Jvm,
)

/**
 * A Keystore AES key that needs no user authentication. It wraps the PIN-derived blob, so guessing the
 * PIN offline (with the files copied off the phone) also needs this phone's secure hardware.
 */
interface DeviceKey : SecretWrap {
    /** Throws [KeyUnavailableException] when the key is gone; another [GeneralSecurityException] when the blob changed. */
    override fun open(sealed: ByteArray, ad: ByteArray): ByteArray

    fun delete()
}

/**
 * The biometric-bound Keystore key: BIOMETRIC_STRONG only, authentication for every use (a CryptoObject
 * prompt), invalidated when a new fingerprint or face is enrolled. Never the only way in.
 */
interface BiometricKeys {
    /** A strong biometric is enrolled and usable right now. */
    fun isAvailable(): Boolean

    /** Makes a new key (replacing any old one) and returns a cipher to encrypt with once the user authenticates. */
    fun newEncryptCipher(): Cipher

    /** A cipher to decrypt the blob that used [iv], once the user authenticates. */
    fun decryptCipher(iv: ByteArray): BiometricCipher

    fun delete()
}

sealed interface BiometricCipher {
    data class Ready(val cipher: Cipher) : BiometricCipher

    /** New biometrics were enrolled on the phone, so the key no longer works. */
    data object Invalidated : BiometricCipher

    data object Missing : BiometricCipher

    /** The keystore could not make it this time (a passing error): the key and what it unlocks are kept, and the PIN is the way in. */
    data object Unavailable : BiometricCipher
}

class KeyUnavailableException(message: String, cause: Throwable? = null) : GeneralSecurityException(message, cause)

interface VaultClock {
    fun wallMs(): Long

    /** Monotonic, counts deep sleep (SystemClock.elapsedRealtime on Android). */
    fun elapsedMs(): Long

    object System : VaultClock {
        override fun wallMs() = java.lang.System.currentTimeMillis()
        override fun elapsedMs() = java.lang.System.nanoTime() / 1_000_000
    }
}

/** fsync for files and directories. */
interface Durability {
    fun syncFile(out: FileOutputStream)
    fun syncDir(dir: File)

    /** Deletes [file]; false when it could not be. Needs no free space, so it works when a write does not. */
    fun remove(file: File): Boolean = file.delete()

    object Jvm : Durability {
        override fun syncFile(out: FileOutputStream) = out.fd.sync()

        override fun syncDir(dir: File) {
            // Linux and Android allow fsync on a directory; some desktop systems refuse to open one.
            try {
                FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
            } catch (_: IOException) {
            }
        }
    }
}

/** Write to a temporary file, fsync, rename over the target, fsync the folder: readers see old or new, never half. */
internal fun Durability.writeAtomically(target: File, bytes: ByteArray) {
    val tmp = File(target.parentFile, target.name + ".tmp")
    FileOutputStream(tmp).use {
        it.write(bytes)
        syncFile(it)
    }
    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    syncDir(target.parentFile!!)
}

internal fun Durability.renameAtomically(from: File, to: File) {
    Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    syncDir(to.parentFile!!)
}

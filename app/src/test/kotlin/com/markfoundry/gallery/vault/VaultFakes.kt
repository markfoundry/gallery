package com.markfoundry.gallery.vault

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Cheap Argon2id cost so tests stay fast; one test pins the production cost separately. */
val TEST_KDF_PARAMS = Argon2Params(memoryKiB = 64, iterations = 1)

/** Stands in for the non-auth Keystore key. [lose] simulates a keystore reset. */
class FakeDeviceKey : DeviceKey {
    private var key: ByteArray? = null

    override fun seal(plain: ByteArray, ad: ByteArray): ByteArray {
        val k = key ?: Rng.bytes(32).also { key = it }
        return Gcm.seal(k, plain, ad)
    }

    override fun open(sealed: ByteArray, ad: ByteArray): ByteArray {
        val k = key ?: throw KeyUnavailableException("gone")
        return Gcm.open(k, sealed, ad)
    }

    override fun delete() {
        key = null
    }

    fun lose() = delete()
}

/** Stands in for the auth-per-use Keystore key: same cipher flow, no prompt. */
class FakeBiometricKeys(var enrolled: Boolean = true) : BiometricKeys {
    private var key: SecretKey? = null
    var invalidated = false

    /** The keystore throws this when asked for the cipher (a daemon error, a key it will not load). */
    var cipherFails: Exception? = null

    override fun isAvailable() = enrolled

    override fun newEncryptCipher(): Cipher {
        val k = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        key = k
        invalidated = false
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k) }
    }

    override fun decryptCipher(iv: ByteArray): BiometricCipher {
        cipherFails?.let { throw it }
        if (invalidated) return BiometricCipher.Invalidated
        val k = key ?: return BiometricCipher.Missing
        return BiometricCipher.Ready(Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, iv)) })
    }

    override fun delete() {
        key = null
    }
}

class FakeClock(var wall: Long = 1_800_000_000_000L, var elapsed: Long = 5_000L) : VaultClock {
    override fun wallMs() = wall
    override fun elapsedMs() = elapsed

    fun advance(ms: Long) {
        wall += ms
        elapsed += ms
    }

    /** The phone is off for [downMs] and has been up [uptimeMs] since: the monotonic clock starts again from boot. */
    fun reboot(downMs: Long, uptimeMs: Long) {
        wall += downMs + uptimeMs
        elapsed = uptimeMs
    }
}

/** fsync that can be told to fail, to test what a failed write leaves behind. */
class FaultyDurability : Durability {
    var failSync: ((FileOutputStream) -> Boolean)? = null

    /** What the failed write says: Android words a full disk as ENOSPC, "No space left on device". */
    var failMessage = "fsync failed"

    /** Deleting fails too (a file system that is read-only or broken, not just full). */
    var failRemove = false

    override fun remove(file: File): Boolean = if (failRemove) false else file.delete()

    override fun syncFile(out: FileOutputStream) {
        if (failSync?.invoke(out) == true) throw IOException(failMessage)
        out.fd.sync()
    }

    override fun syncDir(dir: File) = Unit
}

class TestEnv(
    val dir: File = Files.createTempDirectory("vault-test").toFile(),
    val device: FakeDeviceKey = FakeDeviceKey(),
    val bio: FakeBiometricKeys? = FakeBiometricKeys(),
    val clock: FakeClock = FakeClock(),
    val durability: FaultyDurability = FaultyDurability(),
) {
    val platform = VaultPlatform(device, bio, Argon2id, TEST_KDF_PARAMS, clock, durability)

    fun cleanup() {
        dir.deleteRecursively()
    }
}

fun bytesOf(size: Int, seed: Int): ByteArray = ByteArray(size) { ((it * 31 + seed * 7) xor (it shr 9)).toByte() }

/**
 * Flips the bits of [mask] in the byte at [position], in place. Reads, seeks back, then writes: a plain
 * `seek; write(read() xor m)` writes one byte later (read moves the pointer) and leaves the file unchanged
 * whenever that next byte already equals the flipped value, 1 run in 256 with random ciphertext.
 */
fun File.flipByte(position: Long, mask: Int) {
    require(mask and 0xFF != 0) { "a zero mask changes nothing" }
    java.io.RandomAccessFile(this, "rw").use { f ->
        f.seek(position)
        val b = f.read()
        check(b >= 0) { "position $position is past the end" }
        f.seek(position)
        f.write(b xor mask)
    }
}

fun File.containsBytes(needle: ByteArray): Boolean {
    val hay = readBytes()
    if (needle.isEmpty() || hay.size < needle.size) return false
    outer@ for (i in 0..hay.size - needle.size) {
        for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
        return true
    }
    return false
}

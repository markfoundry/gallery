package com.markfoundry.gallery.vault

import com.markfoundry.sealedbucket.vault.RecoveryCode
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.UUID
import javax.crypto.Cipher
import org.json.JSONObject

/** The PIN, code or biometric was checked and is wrong (as opposed to a missing or damaged key). */
class WrongSecretException : GeneralSecurityException("wrong secret")

/**
 * `keys.json` cannot be read or makes no sense. It holds every wrapper of the vault's keys (PIN, recovery code,
 * biometric), so nothing on this phone can open the vault's items any more.
 */
class VaultDamagedException(cause: Throwable) : IOException("vault key file damaged", cause)

/**
 * One random set of [VaultKeys], wrapped three ways in `keys.json`:
 * - **PIN**: Argon2id(PIN, 16-byte salt) -> AES-256-GCM, then sealed again by the phone's [DeviceKey].
 * - **Recovery code**: HKDF-SHA256(128-bit code, salt) -> AES-256-GCM. Not tied to this phone.
 * - **Biometric** (optional): AES-256-GCM under the auth-per-use Keystore key.
 *
 * Every wrapper's associated data names the vault, so wrappers cannot be moved between vaults. The file
 * is replaced atomically, so a crash during a PIN change leaves the old or the new PIN working.
 */
internal class KeyHierarchy(private val file: File, private val platform: VaultPlatform) {
    data class PinWrap(val params: Argon2Params, val salt: ByteArray, val blob: ByteArray)
    data class BiometricWrap(val iv: ByteArray, val blob: ByteArray)
    data class RecoveryWrap(val salt: ByteArray, val blob: ByteArray) {
        fun toJson(): JSONObject = JSONObject().put("salt", B64.encode(salt)).put("blob", B64.encode(blob))

        companion object {
            fun fromJson(o: JSONObject) = RecoveryWrap(B64.decode(o.getString("salt")), B64.decode(o.getString("blob")))
        }
    }

    data class Wrappers(
        val vaultId: String,
        val createdMs: Long,
        val pin: PinWrap,
        val biometric: BiometricWrap?,
        val recovery: RecoveryWrap,
    ) {
        fun toJson(): String = JSONObject()
            .put("format", FORMAT)
            .put("vaultId", vaultId)
            .put("createdMs", createdMs)
            .put(
                "pin",
                JSONObject()
                    .put("kdf", "argon2id-v19")
                    .put("m", pin.params.memoryKiB).put("t", pin.params.iterations).put("p", pin.params.parallelism)
                    .put("salt", B64.encode(pin.salt)).put("blob", B64.encode(pin.blob)),
            )
            .put("biometric", biometric?.let { JSONObject().put("iv", B64.encode(it.iv)).put("blob", B64.encode(it.blob)) } ?: JSONObject.NULL)
            .put("recovery", recovery.toJson())
            .toString()

        companion object {
            fun fromJson(text: String): Wrappers {
                val o = JSONObject(text)
                require(o.getInt("format") == FORMAT) { "unknown keys format" }
                val p = o.getJSONObject("pin")
                require(p.getString("kdf") == "argon2id-v19")
                val bio = o.optJSONObject("biometric")
                return Wrappers(
                    vaultId = o.getString("vaultId"),
                    createdMs = o.getLong("createdMs"),
                    pin = PinWrap(
                        requireNotNull(Argon2Params.bounded(p.getInt("m"), p.getInt("t"), p.getInt("p"))) { "PIN cost out of range" },
                        B64.decode(p.getString("salt")),
                        B64.decode(p.getString("blob")),
                    ),
                    biometric = bio?.let { BiometricWrap(B64.decode(it.getString("iv")), B64.decode(it.getString("blob"))) },
                    recovery = RecoveryWrap.fromJson(o.getJSONObject("recovery")),
                )
            }
        }
    }

    fun exists(): Boolean = file.isFile

    /** Throws [VaultDamagedException] when the file cannot be read or parsed. */
    fun read(): Wrappers = try {
        Wrappers.fromJson(file.readText())
    } catch (e: Exception) { // IOException, JSONException, IllegalArgumentException (bad base64, format or cost)
        throw VaultDamagedException(e)
    }

    /** The file exists but [read] fails. */
    fun isDamaged(): Boolean = exists() && try {
        read()
        false
    } catch (_: VaultDamagedException) {
        true
    }

    /** Writes the wrappers for new [keys]. Nothing exists on disk before this call. */
    fun create(keys: VaultKeys, pin: String, code: RecoveryCode): Wrappers {
        val vaultId = UUID.randomUUID().toString()
        return withBundle(keys) { bundle ->
            Wrappers(vaultId, platform.clock.wallMs(), pinWrap(vaultId, bundle, pin), null, recoveryWrap(vaultId, bundle, code))
        }.also(::write)
    }

    /**
     * Throws [WrongSecretException] for a wrong PIN, [KeyUnavailableException] when the phone's device key is
     * gone or the PIN wrapper was changed (the recovery code still works then).
     */
    fun openWithPin(pin: String): VaultKeys {
        val w = read()
        val inner = try {
            platform.deviceKey.open(w.pin.blob, Labels.deviceWrap(w.vaultId))
        } catch (e: KeyUnavailableException) {
            throw e
        } catch (e: GeneralSecurityException) {
            throw KeyUnavailableException("PIN wrapper damaged", e)
        }
        val kek = derivePin(pin, w.pin.salt, w.pin.params)
        val bundle = try {
            Gcm.open(kek, inner, Labels.pinWrap(w.vaultId))
        } catch (_: GeneralSecurityException) {
            throw WrongSecretException()
        } finally {
            kek.fill(0)
        }
        return keysFrom(bundle)
    }

    fun openWithRecovery(code: RecoveryCode): VaultKeys {
        val w = read()
        return unwrapRecovery(w.vaultId, w.recovery, code)
    }

    /** Null when biometric unlock is off, and when the file is damaged (nothing can be unwrapped then anyway). */
    fun biometricIv(): ByteArray? = try {
        if (exists()) read().biometric?.iv else null
    } catch (_: VaultDamagedException) {
        null
    }

    /** [cipher] came back authenticated from the biometric prompt (decrypt mode, IV from [biometricIv]). */
    fun openWithBiometric(cipher: Cipher): VaultKeys {
        val w = read()
        val wrap = w.biometric ?: throw KeyUnavailableException("biometric unlock is off")
        cipher.updateAAD(Labels.biometricWrap(w.vaultId))
        return keysFrom(cipher.doFinal(wrap.blob))
    }

    fun changePin(keys: VaultKeys, newPin: String) {
        val w = read()
        write(w.copy(pin = withBundle(keys) { pinWrap(w.vaultId, it, newPin) }))
    }

    /** [cipher] came back authenticated from the biometric prompt (encrypt mode, a new key). */
    fun setBiometric(keys: VaultKeys, cipher: Cipher) {
        val w = read()
        cipher.updateAAD(Labels.biometricWrap(w.vaultId))
        val blob = withBundle(keys) { cipher.doFinal(it) }
        write(w.copy(biometric = BiometricWrap(cipher.iv, blob)))
    }

    fun removeBiometric() {
        if (exists() && !isDamaged()) {
            val w = read()
            if (w.biometric != null) write(w.copy(biometric = null))
        }
        platform.biometric?.delete()
    }

    /** A recovery code made in memory with its wrapper: the file does not know it until [commitRecovery]. */
    class PendingRecovery internal constructor(val vaultId: String, val wrap: RecoveryWrap, val code: RecoveryCode) {
        /** Never prints the code or the wrapper. */
        override fun toString() = "PendingRecovery(hidden)"
    }

    /** Makes a new recovery code and its wrapper for [keys] without writing anything: the old code keeps working. */
    fun prepareRecovery(keys: VaultKeys): PendingRecovery {
        val w = read()
        val code = RecoveryCode.generate()
        return PendingRecovery(w.vaultId, withBundle(keys) { recoveryWrap(w.vaultId, it, code) }, code)
    }

    /**
     * Makes [pending] the recovery wrapper, in the same atomic file replace as every other change: a crash or a failed
     * write leaves the old wrapper. The other wrappers are read again here, so a PIN or fingerprint change since
     * [prepareRecovery] is kept. Export files made before keep opening with the old code.
     */
    fun commitRecovery(pending: PendingRecovery) {
        val w = read()
        if (w.vaultId != pending.vaultId) throw IOException("the new recovery code was made for another vault")
        write(w.copy(recovery = pending.wrap))
    }

    /** Overwrites and deletes the wrappers, then the device and biometric keys: the data keys are gone for good. */
    fun destroy() {
        if (file.isFile) {
            runCatching { file.writeBytes(Rng.bytes(file.length().toInt().coerceAtLeast(64))) }
            file.delete()
        }
        runCatching { platform.deviceKey.delete() }
        runCatching { platform.biometric?.delete() }
    }

    private fun pinWrap(vaultId: String, bundle: ByteArray, pin: String): PinWrap {
        val salt = Rng.bytes(16)
        val params = platform.pinParams
        val kek = derivePin(pin, salt, params)
        try {
            val inner = Gcm.seal(kek, bundle, Labels.pinWrap(vaultId))
            return PinWrap(params, salt, platform.deviceKey.seal(inner, Labels.deviceWrap(vaultId)))
        } finally {
            kek.fill(0)
        }
    }

    private fun derivePin(pin: String, salt: ByteArray, params: Argon2Params): ByteArray {
        val bytes = pin.toByteArray()
        try {
            return platform.kdf.derive(bytes, salt, params)
        } finally {
            bytes.fill(0)
        }
    }

    private fun write(w: Wrappers) {
        file.parentFile?.mkdirs()
        platform.durability.writeAtomically(file, w.toJson().toByteArray())
    }

    companion object {
        private const val FORMAT = 1

        fun recoveryWrap(vaultId: String, bundle: ByteArray, code: RecoveryCode): RecoveryWrap {
            val salt = Rng.bytes(16)
            val kek = code.deriveKey(salt, Labels.recoveryKek(), 32)
            try {
                return RecoveryWrap(salt, Gcm.seal(kek, bundle, Labels.recoveryWrap(vaultId)))
            } finally {
                kek.fill(0)
            }
        }

        /** Also used for export files, which carry the exporting vault's recovery wrapper. */
        fun unwrapRecovery(vaultId: String, wrap: RecoveryWrap, code: RecoveryCode): VaultKeys {
            val kek = code.deriveKey(wrap.salt, Labels.recoveryKek(), 32)
            val bundle = try {
                Gcm.open(kek, wrap.blob, Labels.recoveryWrap(vaultId))
            } catch (_: GeneralSecurityException) {
                throw WrongSecretException()
            } finally {
                kek.fill(0)
            }
            return keysFrom(bundle)
        }

        private fun keysFrom(bundle: ByteArray): VaultKeys = try {
            VaultKeys.fromBytes(bundle)
        } finally {
            bundle.fill(0)
        }

        private inline fun <T> withBundle(keys: VaultKeys, block: (ByteArray) -> T): T {
            val bundle = keys.toBytes()
            try {
                return block(bundle)
            } finally {
                bundle.fill(0)
            }
        }
    }
}

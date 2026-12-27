package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.vault.DeviceKey
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.util.Base64
import org.json.JSONException
import org.json.JSONObject

/**
 * The secrets of a cloud destination, in one file in the no-backup folder (`no_backup/cloud-secrets.bin`) sealed by an Android
 * Keystore key ([DeviceKey]; no user authentication, so a background run can open it): the key id, the application key, the
 * recovery code (so "show the code again" works) and the master key. Never logged, never in a notification, never in a backup
 * of the phone (the folder is outside every backup domain). [Saved.toString] hides everything.
 */
class CloudSecrets(private val file: File, private val deviceKey: DeviceKey) {
    /**
     * [targetId] is the destination these secrets are for ([com.markfoundry.gallery.backup.BackupTargetIds.cloud]: host, bucket and folder), kept **inside** the
     * sealed file: the choices in `files/cloud.json` and `files/backup.json` are written later and by other code, and a process death between them must not
     * pair the old destination with the new key. Empty for a file that has none (made by an earlier build), which is refused like a mismatch.
     */
    class Saved(val keyId: String, val secret: String, val code: CloudCode, val master: ByteArray, val targetId: String = "") {
        override fun toString(): String = "CloudSecrets.Saved(hidden)"
    }

    fun exists(): Boolean = file.isFile

    @Throws(IOException::class)
    fun save(keyId: String, secret: String, code: CloudCode, master: ByteArray, targetId: String) {
        val json = JSONObject()
            .put("k", keyId)
            .put("s", secret)
            .put("c", code.text)
            .put("m", Base64.getEncoder().encodeToString(master))
            .put("t", targetId)
            .toString().toByteArray(Charsets.UTF_8)
        val sealed = try {
            deviceKey.seal(json, AD)
        } catch (e: GeneralSecurityException) {
            throw IOException("could not seal the secrets", e)
        } catch (e: ProviderException) {
            // The Keystore itself failed (a key that could not be made, a locked or broken store): the caller ends in words, never in a crash.
            throw IOException("could not seal the secrets", e)
        } finally {
            json.fill(0)
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(tmp).use {
            it.write(sealed)
            it.fd.sync()
        }
        if (!tmp.renameTo(file)) throw IOException("could not save the secrets")
    }

    /** The secrets, or null when none are saved or the phone's key cannot open them (a restored or reset phone). */
    fun load(): Saved? {
        if (!file.isFile) return null
        return try {
            val plain = deviceKey.open(file.readBytes(), AD)
            try {
                val o = JSONObject(String(plain, Charsets.UTF_8))
                val code = (CloudCode.parse(o.getString("c")) as? CloudCode.Parsed.Ok)?.code ?: return null
                Saved(o.getString("k"), o.getString("s"), code, Base64.getDecoder().decode(o.getString("m")), o.optString("t"))
            } finally {
                plain.fill(0)
            }
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: JSONException) {
            null
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: ProviderException) {
            null
        }
    }

    /** Forgets the secrets (and the phone's key stays: the vault's is separate). */
    fun clear() {
        file.delete()
        File(file.parentFile, file.name + ".tmp").delete()
    }

    private companion object {
        val AD = "gcb1/secrets".toByteArray()
    }
}

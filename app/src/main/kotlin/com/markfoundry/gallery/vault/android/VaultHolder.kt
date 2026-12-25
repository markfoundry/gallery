package com.markfoundry.gallery.vault.android

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import com.markfoundry.gallery.log.Log
import coil3.SingletonImageLoader
import com.markfoundry.gallery.vault.Argon2Params
import com.markfoundry.gallery.vault.Argon2id
import com.markfoundry.gallery.vault.PasswordKdf
import com.markfoundry.gallery.vault.Vault
import com.markfoundry.gallery.vault.VaultPlatform
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** The one [Vault] of this process, in `noBackupFilesDir/vault` (never part of any Android backup). */
object VaultHolder {
    @Volatile
    private var vault: Vault? = null

    fun get(context: Context): Vault = vault ?: synchronized(this) {
        vault ?: create(context.applicationContext as Application).also { vault = it }
    }

    private fun create(app: Application): Vault {
        val platform = VaultPlatform(
            deviceKey = KeystoreDeviceKey(),
            biometric = KeystoreBiometricKeys(app),
            kdf = if ((app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) TimedKdf else Argon2id,
            pinParams = Argon2Params.forHeap(Runtime.getRuntime().maxMemory()),
            clock = AndroidClock,
            durability = AndroidDurability,
        )
        val v = Vault(File(app.noBackupFilesDir, "vault"), platform, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
        v.addLockListener { VaultImages.purge(SingletonImageLoader.get(app)) }
        return v
    }

    /** Debug builds log how long each key derivation takes (cost only, never inputs or outputs). */
    private object TimedKdf : PasswordKdf {
        override fun derive(password: ByteArray, salt: ByteArray, params: Argon2Params): ByteArray {
            val start = System.nanoTime()
            return Argon2id.derive(password, salt, params).also {
                Log.d("VaultKdf", "derive: m=${params.memoryKiB}KiB t=${params.iterations} p=${params.parallelism} took ${(System.nanoTime() - start) / 1_000_000} ms")
            }
        }
    }
}

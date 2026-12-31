package com.markfoundry.gallery.vault.android

import android.app.Activity
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.markfoundry.gallery.vault.SecureFlagCounter
import com.markfoundry.gallery.vault.Vault
import java.util.WeakHashMap
import javax.crypto.Cipher

private val secureCounters = WeakHashMap<Activity, SecureFlagCounter>()

/**
 * Put this in every vault screen: FLAG_SECURE (blank screenshots, screen recording and the recents
 * thumbnail) while any vault screen is shown. Reference-counted, so overlapping screens are fine.
 */
@Composable
fun VaultSecureWindow() {
    val activity = LocalActivity.current ?: return
    DisposableEffect(activity) {
        val counter = secureCounters.getOrPut(activity) {
            SecureFlagCounter { on ->
                if (on) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) activity.setRecentsScreenshotEnabled(!on)
            }
        }
        counter.acquire()
        onDispose { counter.release() }
    }
}

/** FLAG_KEEP_SCREEN_ON while [on] (a long vault task runs); only the screen timeout changes, never the auto-lock. */
@Composable
fun VaultKeepScreenOn(on: Boolean) {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window, on) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { if (on) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}

/**
 * Feeds the ACTIVITY's start/stop (not a navigation entry's) into the vault's auto-lock. Install once
 * where the vault routes live; installing it twice is harmless.
 */
@Composable
fun VaultLifecycleEffect(vault: Vault) {
    val owner = LocalActivity.current as? LifecycleOwner ?: return
    DisposableEffect(owner, vault) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> vault.onAppBackground()
                Lifecycle.Event.ON_START -> vault.onAppForeground()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}

/**
 * A strong fingerprint or face is enrolled and usable now (setup shows its fingerprint switch only then). False,
 * not a crash, while the app does not hold USE_BIOMETRIC.
 */
fun strongBiometricReady(context: Context): Boolean = try {
    context.getSystemService(BiometricManager::class.java)?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
} catch (_: SecurityException) {
    false
}

sealed interface BiometricOutcome {
    /** Pass [cipher] to the vault (unlockWithBiometric or enableBiometric). */
    data class Success(val cipher: Cipher) : BiometricOutcome

    /** The user chose "Use PIN" or dismissed the prompt. */
    data object UsePin : BiometricOutcome

    data class Error(val code: Int, val message: String) : BiometricOutcome
}

/**
 * The system biometric prompt, strong biometrics only, bound to [cipher] through a CryptoObject. There is
 * no "use screen lock" option: the phone's own PIN never opens the vault.
 */
fun showVaultBiometricPrompt(
    activity: Activity,
    cipher: Cipher,
    title: String,
    negative: String,
    onResult: (BiometricOutcome) -> Unit,
): CancellationSignal {
    val executor = activity.mainExecutor
    val cancel = CancellationSignal()
    // Without USE_BIOMETRIC the system refuses; that reads as an error, and the PIN stays the way in.
    val callback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
            val c = result.cryptoObject?.cipher
            onResult(if (c != null) BiometricOutcome.Success(c) else BiometricOutcome.Error(-1, PROMPT_FAILED))
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
            val dismissed = errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED || errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED
            onResult(if (dismissed) BiometricOutcome.UsePin else BiometricOutcome.Error(errorCode, errString.toString()))
        }
    }
    try {
        BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setConfirmationRequired(false)
            .setNegativeButton(negative, executor) { _, _ -> onResult(BiometricOutcome.UsePin) }
            .build()
            .authenticate(BiometricPrompt.CryptoObject(cipher), cancel, executor, callback)
    } catch (_: RuntimeException) {
        // Not allowed, a screen that is going away, a biometric service that refuses: said in plain words, never a crash.
        onResult(BiometricOutcome.Error(-1, PROMPT_FAILED))
    }
    return cancel
}

/** Shown when the prompt could not open or gave nothing back. */
private const val PROMPT_FAILED = "Fingerprint unlock is not available right now. Enter your PIN."

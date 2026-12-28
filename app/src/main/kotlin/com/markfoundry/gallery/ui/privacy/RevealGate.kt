package com.markfoundry.gallery.ui.privacy

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.gallery.vault.BiometricStart
import com.markfoundry.gallery.vault.VaultState
import com.markfoundry.gallery.vault.android.BiometricOutcome
import com.markfoundry.gallery.vault.android.VaultHolder
import com.markfoundry.gallery.vault.android.showVaultBiometricPrompt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What it takes to show the blurred folders for this session. */
enum class RevealPath {
    /** Nothing: there is no Vault to lean on, or it is open already. Blur is not security. */
    FREE,

    /** The Vault's own fingerprint or face prompt. */
    BIOMETRIC,

    /** The Vault has only a PIN: it must be unlocked (its own screen) first. */
    UNLOCK_VAULT,
}

/**
 * "Show blurred folders" leans on the Vault's lock when there is one (docs/PRIVATE-BLUR.md): the same fingerprint or
 * face prompt, never a new PIN or a new prompt of its own. Without a Vault there is nothing to ask.
 */
object RevealPolicy {
    /** [state] is the Vault's state now (null when it could not be read: then the check is not skipped). */
    fun pathFor(state: VaultState?, vaultOpen: Boolean = false): RevealPath = when {
        vaultOpen || state is VaultState.Open -> RevealPath.FREE
        state == null -> RevealPath.UNLOCK_VAULT
        state is VaultState.NotSetUp || state is VaultState.Damaged -> RevealPath.FREE
        state is VaultState.Locked && state.biometricOn -> RevealPath.BIOMETRIC
        else -> RevealPath.UNLOCK_VAULT
    }

    /**
     * Lifting the blur of [folderKey] is "show it for good", so it asks what showing it for now asks. A folder that is
     * not blurred now (shown already, which passed the lock, or not blurred at all) needs no new proof.
     */
    fun unblurNeedsGate(folders: PrivateFolders, folderKey: String): Boolean = folders.isBlurred(folderKey)
}

/** The words of the lock's prompt and of its "unlock first" message: what the tap shows. */
data class RevealWords(val title: String, val unlockFirst: String) {
    companion object {
        /** "Show blurred folders": every blurred folder, for this session. */
        val FOLDERS = RevealWords("Show blurred folders", "Unlock the Vault first to show blurred folders")

        /** One covered page, the photo or video of a page: only it is shown. */
        fun one(isVideo: Boolean): RevealWords {
            val what = if (isVideo) "this video" else "this photo"
            return RevealWords("Show $what", "Unlock the Vault first to show $what")
        }
    }
}

/** Asks the Vault's lock, then runs what the user wanted. */
@Stable
class RevealGate internal constructor(private val ask: (words: RevealWords, onGranted: () -> Unit) -> Unit) {
    fun request(onGranted: () -> Unit) = ask(RevealWords.FOLDERS, onGranted)

    /** The same lock, in the words of what the tap shows ([RevealWords.one] for a single page). */
    fun request(words: RevealWords, onGranted: () -> Unit) = ask(words, onGranted)
}

/**
 * Unblurs [folderKey] behind the same lock as "Show blurred folders" ([RevealPolicy.unblurNeedsGate]). Use a gate that
 * outlives the sheet or dialog the tap came from: closing it must not cancel a prompt that is still up.
 */
fun RevealGate.unblur(folderKey: String, blur: PrivateBlur = PrivateBlur.global) {
    if (RevealPolicy.unblurNeedsGate(blur.current, folderKey)) request { blur.setBlurred(folderKey, false) } else blur.setBlurred(folderKey, false)
}

/**
 * [onOpenVault] opens the Vault's own lock screen (null when the caller cannot); [say] shows a short message. The
 * Vault is not unlocked by this: the prompt only proves who is holding the phone.
 */
@Composable
fun rememberRevealGate(onOpenVault: (() -> Unit)?, say: (String) -> Unit): RevealGate {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val open by rememberUpdatedState(onOpenVault)
    val message by rememberUpdatedState(say)
    return remember(context, activity) {
        RevealGate { words, onGranted ->
            scope.launch {
                val vault = withContext(Dispatchers.IO) { VaultHolder.get(context) }
                fun unlockFirst() {
                    message(words.unlockFirst)
                    open?.invoke()
                }
                when (RevealPolicy.pathFor(vault.state.value)) {
                    RevealPath.FREE -> onGranted()
                    RevealPath.UNLOCK_VAULT -> unlockFirst()
                    RevealPath.BIOMETRIC -> when (val start = vault.biometricStart()) {
                        is BiometricStart.Prompt -> if (activity == null) {
                            unlockFirst()
                        } else {
                            showVaultBiometricPrompt(activity, start.cipher, words.title, PROMPT_NEGATIVE) { out ->
                                when (out) {
                                    is BiometricOutcome.Success -> onGranted()
                                    BiometricOutcome.UsePin -> Unit
                                    is BiometricOutcome.Error -> message(out.message)
                                }
                            }
                        }
                        // The fingerprint is not usable now (new enrolment, no sensor): the Vault's own screen explains.
                        else -> unlockFirst()
                    }
                }
            }
        }
    }
}

private const val PROMPT_NEGATIVE = "Cancel"

package com.markfoundry.gallery.ui.vault

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.SettingsStore
import com.markfoundry.gallery.ui.components.dot.OnBlack
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionTokens
import com.markfoundry.gallery.vault.Vault
import com.markfoundry.gallery.vault.VaultController
import com.markfoundry.gallery.vault.VaultInbox
import com.markfoundry.gallery.vault.VaultState
import com.markfoundry.gallery.vault.android.BiometricOutcome
import com.markfoundry.gallery.vault.android.VaultHolder
import com.markfoundry.gallery.vault.android.VaultLifecycleEffect
import com.markfoundry.gallery.vault.android.VaultSecureWindow
import com.markfoundry.gallery.vault.android.showVaultBiometricPrompt

/**
 * Entry to the vault for the app shell (design 5.28 to 5.33): setup, unlock, the grid and everything inside it, with
 * its own small back stack. Every vault screen is `FLAG_SECURE` (blank in screenshots and the recents preview).
 *
 * [library] is what "Add" can pick from (the shell passes `LibraryViewModel.confirmedItems`: the vault forgets places by it). [settings] are the app's
 * settings for the grid (sort, grouping, drag select); without them the saved settings are read once. [onOpenTrash]
 * adds "Open Trash" to the import summary. The vault locks when this leaves the screen, when the app goes to the
 * background (after the vault's lock delay), and on "Lock now". Items handed over by `MediaActions.moveToVault` are
 * imported right after the PIN.
 */
@Composable
fun VaultEntry(
    library: List<MediaItem>,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    settings: AppSettings? = null,
    onOpenTrash: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember { VaultController(VaultHolder.get(context), scope) }
    val saved = remember(settings == null) { settings ?: SettingsStore(context.applicationContext).flow.value }
    VaultScreens(controller, library, onClose, modifier, settings ?: saved, onOpenTrash)
}

/** What is on screen: one of these, each with its own transition (design 5.30, 5.31). */
private enum class Kind { SETUP, DAMAGED, LOCKED, NEW_PIN, OPEN }

private fun VaultState.kind(): Kind = when (this) {
    VaultState.NotSetUp -> Kind.SETUP
    VaultState.Damaged -> Kind.DAMAGED
    is VaultState.Locked -> Kind.LOCKED
    is VaultState.Open -> if (mustChangePin) Kind.NEW_PIN else Kind.OPEN
}

@Composable
fun VaultScreens(
    controller: VaultController,
    library: List<MediaItem>,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    settings: AppSettings = AppSettings(),
    onOpenTrash: (() -> Unit)? = null,
) {
    VaultSecureWindow()
    VaultLifecycleEffect(controller.vault)
    DisposableEffect(controller) {
        onDispose {
            controller.lock()
            VaultInbox.shared.clear()
        }
    }
    BackHandler(onBack = onClose)
    val state by controller.state.collectAsStateWithLifecycle()
    val session = remember { VaultSession() }
    val motion = LocalMotion.current
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize()) {
            AnimatedContent(
                targetState = state,
                contentKey = { it.kind() },
                transitionSpec = { motion.between(initialState.kind(), targetState.kind()) },
                label = "vaultState",
            ) { s ->
                when (s) {
                    VaultState.NotSetUp -> VaultSetup(controller, session, onClose)
                    VaultState.Damaged -> VaultDamaged(controller, onClose)
                    is VaultState.Locked -> VaultUnlock(controller, s, session, onClose)
                    is VaultState.Open -> if (s.mustChangePin) {
                        NewPinFlow(controller, onClose)
                    } else {
                        VaultHome(controller, s, library, settings, session, onClose, onOpenTrash)
                    }
                }
            }
            // Over the black viewer, Dot messages take the dark scheme (one call site, so a shown message stays put).
            OnBlack(active = session.overBlack) {
                SnackbarHost(
                    session.snackbars,
                    Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(bottom = session.snackbarLift),
                )
            }
        }
    }
}

/**
 * Unlocking: the lock page grows a little and fades as the grid comes in (250 ms). Lock now: a 150 ms fade to the
 * lock page. Anything else: the pushed-page fade.
 */
private fun MotionTokens.between(from: Kind, to: Kind): ContentTransform = when {
    from == Kind.LOCKED && (to == Kind.OPEN || to == Kind.NEW_PIN) && !reduced ->
        fadeIn(tween(UNLOCK_MS, delayMillis = UNLOCK_MS / 4)) togetherWith (fadeOut(tween(UNLOCK_MS)) + scaleOut(tween(UNLOCK_MS), targetScale = UNLOCK_SCALE))
    to == Kind.LOCKED -> fadeIn(effects()) togetherWith fadeOut(effects())
    else -> pushPage()
}

private const val UNLOCK_MS = 250
private const val UNLOCK_SCALE = 1.08f

/**
 * Shows the system prompt that turns fingerprint unlock on for the open [vault]; [onDone] says whether it is on now.
 * Nothing happens without a strong fingerprint or face enrolled.
 */
internal fun turnOnBiometric(activity: Activity?, vault: Vault, negative: String, onDone: (Boolean) -> Unit) {
    val cipher = runCatching { vault.biometricEnrollCipher() }.getOrNull()
    if (activity == null || cipher == null) {
        onDone(false)
        return
    }
    showVaultBiometricPrompt(activity, cipher, VaultCopy.ENROLL_TITLE, negative) { out ->
        onDone(out is BiometricOutcome.Success && runCatching { vault.enableBiometric(out.cipher) }.isSuccess)
    }
}

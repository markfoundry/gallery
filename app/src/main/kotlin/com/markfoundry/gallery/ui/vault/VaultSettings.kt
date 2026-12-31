package com.markfoundry.gallery.ui.vault

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.LockClock
import androidx.compose.material.icons.outlined.LockReset
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.PhonelinkErase
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.markfoundry.gallery.R
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.SegmentedList
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.RadioButton
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.vault.AutoLock
import com.markfoundry.gallery.vault.PinRules
import com.markfoundry.gallery.vault.RecoveryDraft
import com.markfoundry.gallery.vault.UnlockResult
import com.markfoundry.gallery.vault.Vault
import com.markfoundry.gallery.vault.VaultConfig
import com.markfoundry.gallery.vault.VaultController
import com.markfoundry.gallery.vault.android.strongBiometricReady
import kotlinx.coroutines.launch

/** Where Vault settings is: the list, or one of the flows that need the PIN. */
private sealed interface SettingsPage {
    data object Main : SettingsPage

    data class ChangePin(val step: Int = 0, val current: String = "", val next: String = "", val mismatch: Boolean = false) : SettingsPage {
        /** Never prints the PINs it holds. */
        override fun toString() = "ChangePin(step=$step)"
    }

    data object NewCodePin : SettingsPage

    /** The new code is in memory only: the old one works until [Vault.confirmRecoveryCode] writes it. */
    class NewCode(val draft: RecoveryDraft) : SettingsPage

    data object DeletePin : SettingsPage
}

/**
 * Vault settings (design 5.31 "Vault settings"): change PIN, fingerprint unlock, when to lock, a new recovery code,
 * erase after wrong PINs, and Delete Vault. Anything that changes a secret or deletes asks for the current PIN, with
 * the same throttle as unlocking.
 */
@Composable
internal fun VaultSettingsPage(controller: VaultController, config: VaultConfig, session: VaultSession, onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val appName = stringResource(R.string.app_name)
    val vault = controller.vault
    var page by remember { mutableStateOf<SettingsPage>(SettingsPage.Main) }
    var biometricOn by remember { mutableStateOf(vault.biometricOn) }
    var choose by remember { mutableStateOf<Choice?>(null) }
    var leaveNewCode by remember { mutableStateOf(false) }
    val savingCode = remember { OneAtATime() }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    val biometricReady = remember { vault.hasBiometricHardware && strongBiometricReady(context) }

    fun say(message: String) {
        scope.launch { session.say(message) }
    }

    /** A refused PIN: the reason, and when wrong PINs erased the vault, a note for the setup page that follows. */
    fun denied(reason: UnlockResult): PinVerdict {
        val message = VaultCopy.unlockMessage(reason) ?: "Wrong PIN"
        if (reason == UnlockResult.Wiped) session.notice = message
        return PinVerdict.Rejected(message)
    }

    fun back() {
        when (val p = page) {
            SettingsPage.Main -> onBack()
            is SettingsPage.NewCode -> if (!savingCode.busy) leaveNewCode = true // not while the new code is being written
            is SettingsPage.ChangePin -> page = if (p.step == 0) SettingsPage.Main else p.copy(step = p.step - 1)
            else -> page = SettingsPage.Main
        }
    }
    BackHandler(onBack = ::back)
    SideEffect { session.snackbarLift = Spacing.m }

    Column(Modifier.fillMaxSize()) {
        val title = when (page) {
            SettingsPage.Main -> VaultCopy.SETTINGS_TITLE
            is SettingsPage.ChangePin -> VaultCopy.CHANGE_PIN
            SettingsPage.NewCodePin, is SettingsPage.NewCode -> VaultCopy.NEW_CODE_ROW
            SettingsPage.DeletePin -> VaultCopy.DELETE_VAULT
        }
        val counter = (page as? SettingsPage.ChangePin)?.let { VaultCopy.step(it.step + 1, 3) }
        // The Delete Vault page says it once, in its heading; every other page has its name in the bar.
        VaultTopRow(ToolbarAction("Back", Icons.AutoMirrored.Outlined.ArrowBack, ::back), counter = counter, motion = motion, title = title.takeUnless { page == SettingsPage.DeletePin })
        val slide = with(LocalDensity.current) { VaultSizes.stepSlide.roundToPx() }
        AnimatedContent(
            page,
            transitionSpec = { motion.stepSlide(depth(targetState) >= depth(initialState), slide) },
            contentKey = { p -> if (p is SettingsPage.ChangePin) "pin${p.step}" else p::class },
            label = "settingsPage",
            modifier = Modifier.weight(1f),
        ) { p ->
            when (p) {
                SettingsPage.Main -> Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(horizontal = Spacing.screenMargin, vertical = Spacing.s),
                    verticalArrangement = Arrangement.spacedBy(Spacing.groupGap),
                ) {
                    SegmentedList {
                        item(VaultCopy.CHANGE_PIN, icon = Icons.Outlined.Password, onClick = { page = SettingsPage.ChangePin() })
                        custom { shape ->
                            SwitchRow(
                                VaultCopy.BIOMETRIC_ROW,
                                if (biometricReady) VaultCopy.BIOMETRIC_ROW_BODY else VaultCopy.NO_BIOMETRIC,
                                biometricOn,
                                enabled = biometricReady,
                                shape = shape,
                                icon = Icons.Outlined.Fingerprint,
                            ) { on ->
                                if (on) {
                                    turnOnBiometric(activity, vault, "Cancel") { ok ->
                                        biometricOn = vault.biometricOn
                                        if (ok) say("Fingerprint unlock is on")
                                    }
                                } else {
                                    vault.disableBiometric()
                                    biometricOn = false
                                }
                            }
                        }
                        item(VaultCopy.LOCK_ROW, VaultCopy.lockLabel(config.lockAfterSec), Icons.Outlined.LockClock, onClick = { choose = Choice.LOCK })
                    }
                    SegmentedList {
                        item(VaultCopy.NEW_CODE_ROW, VaultCopy.NEW_CODE_ROW_BODY, Icons.Outlined.Key, onClick = { page = SettingsPage.NewCodePin })
                        item(VaultCopy.WIPE_ROW, VaultCopy.wipeLabel(config.wipeAfterFailures), Icons.Outlined.PhonelinkErase, onClick = { choose = Choice.WIPE })
                    }
                    SegmentedList {
                        item(VaultCopy.DELETE_VAULT, VaultCopy.DELETE_VAULT_ROW_BODY, Icons.Outlined.DeleteForever, onClick = { page = SettingsPage.DeletePin }, destructive = true)
                    }
                }
                is SettingsPage.ChangePin -> when (p.step) {
                    0 -> PinPrompt(
                        onPin = { pin ->
                            when (val r = controller.confirmPin(pin)) {
                                is Vault.PinGated.Done -> {
                                    page = p.copy(step = 1, current = pin)
                                    PinVerdict.Accepted
                                }
                                is Vault.PinGated.Denied -> denied(r.reason)
                            }
                        },
                        header = { VaultHeadline(Icons.Outlined.Password, VaultCopy.CURRENT_PIN) },
                    )
                    1 -> PinPrompt(
                        onPin = { pin ->
                            val problem = PinRules.check(pin)
                            if (problem != null) {
                                PinVerdict.Rejected(VaultCopy.pinProblem(problem))
                            } else {
                                page = p.copy(step = 2, next = pin, mismatch = false)
                                PinVerdict.Accepted
                            }
                        },
                        header = { VaultHeadline(Icons.Outlined.LockReset, VaultCopy.NEW_PIN_TITLE) },
                        helper = VaultCopy.SEPARATE_PIN,
                        startError = if (p.mismatch) VaultCopy.PIN_MISMATCH else null,
                    )
                    else -> PinPrompt(
                        onPin = { pin ->
                            when (val r = controller.changePin(p.current, p.next, pin)) {
                                Vault.PinChange.Changed -> {
                                    haptics.perform(HapticFeedbackType.Confirm)
                                    page = SettingsPage.Main
                                    say(VaultCopy.PIN_CHANGED)
                                    PinVerdict.Accepted
                                }
                                Vault.PinChange.Mismatch -> {
                                    page = p.copy(step = 1, next = "", mismatch = true)
                                    PinVerdict.Accepted
                                }
                                is Vault.PinChange.Refused -> PinVerdict.Rejected(VaultCopy.pinProblem(r.problem))
                                is Vault.PinChange.Denied -> denied(r.reason)
                                is Vault.PinChange.NotSaved -> PinVerdict.Rejected(VaultCopy.pinNotSaved(r.outOfSpace))
                            }
                        },
                        header = { VaultHeadline(Icons.Outlined.LockReset, VaultCopy.NEW_PIN_AGAIN) },
                    )
                }
                SettingsPage.NewCodePin -> PinPrompt(
                    onPin = { pin ->
                        when (val r = controller.newRecoveryCode(pin)) {
                            is Vault.PinGated.Done -> {
                                page = SettingsPage.NewCode(r.value)
                                PinVerdict.Accepted
                            }
                            is Vault.PinGated.Denied -> denied(r.reason)
                        }
                    },
                    header = { VaultHeadline(Icons.Outlined.Key, VaultCopy.NEW_CODE_ROW, body = VaultCopy.NEW_CODE_ROW_BODY) },
                    label = VaultCopy.CURRENT_PIN,
                )
                is SettingsPage.NewCode -> RecoveryCodePage(
                    code = p.draft.code,
                    vault = vault,
                    session = session,
                    confirmLabel = "Done",
                    busy = savingCode.busy,
                    onConfirm = { lastFour ->
                        // The new code is written only now. A second tap while the first is writing is ignored.
                        scope.launch {
                            val r = savingCode.run { controller.confirmRecoveryCode(p.draft, lastFour) } ?: return@launch
                            if (r.getOrDefault(false)) {
                                haptics.perform(HapticFeedbackType.Confirm)
                                page = SettingsPage.Main
                                // Told only if the message was seen: a lock, or the app left while it showed, keeps the note for the next unlock.
                                session.say(VaultCopy.NEW_CODE_SAVED)
                                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) controller.clearCodeNote(Vault.CodeNote.Saved)
                            } else {
                                say(VaultCopy.NEW_CODE_NOT_SAVED)
                            }
                        }
                    },
                )
                SettingsPage.DeletePin -> PinPrompt(
                    onPin = { pin ->
                        when (val r = controller.confirmPin(pin)) {
                            is Vault.PinGated.Done -> {
                                confirmDelete = pin
                                PinVerdict.Accepted
                            }
                            is Vault.PinGated.Denied -> denied(r.reason)
                        }
                    },
                    header = {
                        VaultHeadline(Icons.Outlined.DeleteForever, VaultCopy.DELETE_VAULT, body = VaultCopy.DELETE_VAULT_ROW_BODY)
                        WarningCard(VaultCopy.exportWarning(appName), Modifier.padding(top = Spacing.l))
                    },
                    label = VaultCopy.DELETE_PIN,
                )
            }
        }
    }

    choose?.let { c ->
        ChoiceDialog(
            title = if (c == Choice.LOCK) VaultCopy.LOCK_ROW else VaultCopy.WIPE_ROW,
            body = if (c == Choice.WIPE) VaultCopy.WIPE_BODY else null,
            options = if (c == Choice.LOCK) AutoLock.CHOICES_SEC.map { VaultCopy.lockLabel(it) } else VaultConfig.WIPE_CHOICES.map(VaultCopy::wipeLabel),
            selected = if (c == Choice.LOCK) AutoLock.CHOICES_SEC.indexOf(config.lockAfterSec) else VaultConfig.WIPE_CHOICES.indexOf(config.wipeAfterFailures),
            onDismiss = { choose = null },
            onPick = { i ->
                choose = null
                if (c == Choice.LOCK) {
                    vault.updateConfig { it.copy(lockAfterSec = AutoLock.CHOICES_SEC[i]) }
                } else {
                    vault.updateConfig { it.copy(wipeAfterFailures = VaultConfig.WIPE_CHOICES[i]) }
                }
            },
        )
    }

    if (leaveNewCode) {
        AlertDialog(
            onDismissRequest = { leaveNewCode = false },
            title = { Text(VaultCopy.NEW_CODE_LEAVE) },
            text = { Text(VaultCopy.NEW_CODE_LEAVE_BODY) },
            confirmButton = {
                FilledTonalButton(onClick = {
                    leaveNewCode = false
                    vault.dropRecoveryDraft() // left on purpose: no "was not saved" note after the next unlock
                    page = SettingsPage.Main
                }) { Text("Leave") }
            },
            dismissButton = { TextButton(onClick = { leaveNewCode = false }) { Text("Stay") } },
        )
    }

    confirmDelete?.let { pin ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(VaultCopy.DELETE_VAULT_TITLE) },
            text = { Text(VaultCopy.DELETE_VAULT_BODY) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = null
                        scope.launch {
                            when (val r = controller.deleteVault(pin)) {
                                is Vault.PinGated.Done -> session.notice = "The Vault was deleted"
                                is Vault.PinGated.Denied -> {
                                    page = SettingsPage.Main
                                    say(VaultCopy.unlockMessage(r.reason) ?: "Wrong PIN")
                                }
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                ) { Text(VaultCopy.DELETE_VAULT) }
            },
            dismissButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    page = SettingsPage.Main
                }) { Text("Cancel") }
            },
        )
    }
}

private enum class Choice { LOCK, WIPE }

/** How deep a settings page is, so a step forward slides in from the end and a step back from the start. */
private fun depth(p: SettingsPage): Int = when (p) {
    SettingsPage.Main -> 0
    is SettingsPage.ChangePin -> 1 + p.step
    SettingsPage.NewCodePin, SettingsPage.DeletePin -> 1
    is SettingsPage.NewCode -> 2
}

@Composable
private fun ChoiceDialog(title: String, body: String?, options: List<String>, selected: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                if (body != null) Text(body, style = MaterialTheme.typography.bodyMedium)
                Column(Modifier.selectableGroup()) {
                    options.forEachIndexed { i, label ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = Spacing.touchTarget)
                                .selectable(selected = i == selected, role = Role.RadioButton) { onPick(i) },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        ) {
                            RadioButton(selected = i == selected, onClick = null)
                            Text(label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

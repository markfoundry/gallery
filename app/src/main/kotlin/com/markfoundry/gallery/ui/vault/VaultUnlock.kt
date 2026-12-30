package com.markfoundry.gallery.ui.vault

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.vault.BiometricStart
import com.markfoundry.gallery.vault.UnlockResult
import com.markfoundry.gallery.vault.VaultController
import com.markfoundry.gallery.vault.VaultState
import com.markfoundry.gallery.vault.android.BiometricOutcome
import com.markfoundry.gallery.vault.android.showVaultBiometricPrompt
import com.markfoundry.sealedbucket.vault.RecoveryCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The lock screen (design 5.30): PIN keypad with the fingerprint key, which also opens on its own when fingerprint
 * unlock is on; "Use recovery code"; a lockout after 5 wrong PINs that survives restarts (the engine keeps the
 * count). Close and back return to the screen it was opened from with the vault still locked.
 */
@Composable
internal fun VaultUnlock(controller: VaultController, initial: VaultState.Locked, session: VaultSession, onClose: () -> Unit) {
    val live by controller.state.collectAsStateWithLifecycle()
    val state = live as? VaultState.Locked ?: initial
    val activity = LocalActivity.current
    val haptics = LocalHaptics.current
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    var useCode by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf(session.notice ?: if (state.biometricInvalidated) VaultCopy.BIOMETRIC_CHANGED else null) }
    var waitMs by remember { mutableLongStateOf(controller.vault.waitMs()) }
    var waitStart by remember { mutableLongStateOf(waitMs) }
    var tries by remember { mutableIntStateOf(0) }
    SideEffect { session.snackbarLift = Spacing.m }

    // After every try (and on entry) the countdown polls the throttle once a second until the wait is over.
    LaunchedEffect(tries) {
        while (true) {
            val w = controller.vault.waitMs()
            if (w > 0 && waitMs == 0L) waitStart = w
            waitMs = w
            if (w <= 0) break
            delay(COUNTDOWN_TICK_MS)
        }
    }

    fun opened() {
        session.notice = null
        haptics.perform(HapticFeedbackType.Confirm)
    }

    fun biometric() {
        val act = activity ?: return
        when (val start = controller.vault.biometricStart()) {
            is BiometricStart.Prompt -> showVaultBiometricPrompt(act, start.cipher, VaultCopy.PROMPT_TITLE, VaultCopy.PROMPT_NEGATIVE) { out ->
                when (out) {
                    is BiometricOutcome.Success -> scope.launch {
                        val r = withContext(Dispatchers.Default) { controller.vault.unlockWithBiometric(out.cipher) }
                        if (r == UnlockResult.Opened) opened() else note = VaultCopy.unlockMessage(r)
                    }
                    is BiometricOutcome.Error -> note = out.message
                    BiometricOutcome.UsePin -> Unit
                }
            }
            BiometricStart.Invalidated -> note = VaultCopy.BIOMETRIC_CHANGED
            BiometricStart.Off, BiometricStart.Unavailable -> Unit
        }
    }
    LaunchedEffect(Unit) { if (state.biometricOn) biometric() }

    BackHandler { if (useCode) useCode = false else onClose() }

    Column(Modifier.fillMaxSize()) {
        VaultTopRow(ToolbarAction("Close", Icons.Outlined.Close, onClose), motion = motion)
        AnimatedContent(useCode, transitionSpec = { motion.pushPage() }, label = "unlockMode", modifier = Modifier.weight(1f)) { code ->
            if (code) {
                RecoveryEntry(
                    onSubmit = { text ->
                        when (val r = controller.unlockWithRecoveryCode(text)) {
                            UnlockResult.Opened -> {
                                opened()
                                null
                            }
                            else -> VaultCopy.unlockMessage(r)
                        }
                    },
                    onUsePin = { useCode = false },
                )
            } else {
                val locked = waitMs > 0
                PinPrompt(
                    onPin = { pin ->
                        val r = controller.unlockWithPin(pin)
                        tries++
                        when (r) {
                            UnlockResult.Opened -> {
                                opened()
                                PinVerdict.Accepted
                            }
                            UnlockResult.PinUnavailable -> {
                                note = VaultCopy.unlockMessage(r)
                                useCode = true
                                PinVerdict.Accepted
                            }
                            UnlockResult.Wiped -> {
                                session.notice = VaultCopy.unlockMessage(r)
                                PinVerdict.Accepted
                            }
                            is UnlockResult.WrongPin -> PinVerdict.Rejected("Wrong PIN")
                            else -> PinVerdict.Rejected(VaultCopy.unlockMessage(r) ?: "Wrong PIN")
                        }
                    },
                    header = {
                        VaultHeadline(Icons.Outlined.Lock, VaultCopy.UNLOCK_TITLE, body = VaultCopy.UNLOCK_BODY, centered = true)
                    },
                    // Dot shows the time left as a counter, so the sentence under it gives the reason instead of counting a second time.
                    status = if (locked) (if (LocalUiStyle.current.isDot) VaultCopy.LOCKOUT_REASON else VaultCopy.waitText(waitMs)) else note,
                    statusIsError = locked,
                    statusSpeech = if (locked) VaultLogic.lockoutSpeech(waitMs, waitStart) else null,
                    statusCountdown = if (locked) VaultCopy.countdown(waitMs) else null,
                    locked = locked,
                    leading = if (state.biometricOn) {
                        KeypadKey(Icons.Outlined.Fingerprint, "Unlock with fingerprint or face", ::biometric, KeyTint.PRIMARY)
                    } else {
                        null
                    },
                    footer = {
                        TextButton(
                            onClick = {
                                note = null
                                useCode = true
                            },
                            modifier = Modifier
                                .windowInsetsPadding(WindowInsets.navigationBars)
                                .padding(top = Spacing.m, bottom = Spacing.s),
                        ) { Text(dotCase(VaultCopy.USE_RECOVERY)) }
                    },
                )
            }
        }
    }
}

/**
 * Typing the recovery code (design 5.30): 32 characters, dashes added while typing, look-alike letters accepted.
 * [onSubmit] returns null when it opened, else the message to show under the field.
 */
@Composable
private fun RecoveryEntry(onSubmit: suspend (String) -> String?, onUsePin: () -> Unit) {
    val scope = rememberCoroutineScope()
    var field by remember { mutableStateOf(TextFieldValue()) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val complete = RecoveryCode.normalize(field.text).length == RecoveryCode.LENGTH

    fun submit() {
        if (!complete || busy) return
        busy = true
        scope.launch {
            error = onSubmit(field.text)
            busy = false
        }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Spacing.screenMargin),
            verticalArrangement = Arrangement.spacedBy(Spacing.l),
        ) {
            VaultHeadline(Icons.Outlined.Key, VaultCopy.RECOVERY_ENTRY_TITLE, body = VaultCopy.RECOVERY_ENTRY_BODY)
            OutlinedTextField(
                value = field,
                onValueChange = { v ->
                    val formatted = RecoveryCode.formatPartial(v.text)
                    field = TextFieldValue(formatted, TextRange(formatted.length))
                    error = null
                },
                label = { Text("Recovery code") },
                isError = error != null,
                supportingText = error?.let { { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) } },
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = Spacing.screenMargin, vertical = Spacing.m),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            VaultButton("Open Vault", onClick = ::submit, enabled = complete && !busy)
            TextButton(onClick = onUsePin, modifier = Modifier.padding(top = Spacing.s)) { Text(dotCase("Use PIN instead")) }
        }
    }
}

private const val COUNTDOWN_TICK_MS = 1_000L

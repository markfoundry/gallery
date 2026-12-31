package com.markfoundry.gallery.ui.vault

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockReset
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.markfoundry.gallery.R
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.dotSegmentOutline
import com.markfoundry.gallery.ui.components.forDot
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.Switch
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionTokens
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.vault.PinRules
import com.markfoundry.gallery.vault.SetupDraft
import com.markfoundry.gallery.vault.SetupStart
import com.markfoundry.gallery.vault.Vault
import com.markfoundry.gallery.vault.VaultController
import com.markfoundry.gallery.vault.android.strongBiometricReady
import kotlinx.coroutines.launch

private enum class SetupStep { CHOOSE, CONFIRM, CODE }

/**
 * Creating the vault (design 5.28, 5.29): (1) what it is, the uninstall warning and a PIN, (2) the PIN again and
 * the fingerprint offer, (3) the recovery code. Nothing is written until "Create Vault": closing early leaves no
 * vault behind. The PIN and the draft live in memory only.
 */
@Composable
internal fun VaultSetup(controller: VaultController, session: VaultSession, onClose: () -> Unit) {
    val context = LocalContext.current
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val appName = stringResource(R.string.app_name)
    var step by remember { mutableStateOf(SetupStep.CHOOSE) }
    var first by remember { mutableStateOf("") }
    var mismatch by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf<SetupDraft?>(null) }
    val creating = remember { OneAtATime() }
    var askStop by remember { mutableStateOf(false) }
    // The PIN typed on the first step, kept here so Close can tell whether there is anything to lose.
    val chooseEntry = remember { PinEntry() }
    val biometricReady = remember { controller.vault.hasBiometricHardware && strongBiometricReady(context) }
    var biometric by remember { mutableStateOf(true) }
    // Why the vault is gone (erased by wrong PINs, or deleted): the note can land just after this page appears.
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(session.notice) {
        session.notice?.let {
            notice = it
            session.notice = null
        }
    }

    fun leave() {
        if (VaultLogic.asksBeforeLeavingSetup(step == SetupStep.CHOOSE, chooseEntry.count)) askStop = true else onClose()
    }

    fun back() {
        when (step) {
            SetupStep.CHOOSE -> leave()
            SetupStep.CONFIRM -> {
                chooseEntry.clear()
                step = SetupStep.CHOOSE
            }
            SetupStep.CODE -> if (!creating.busy) { // while Create Vault writes, Back would drop the draft it is finishing
                draft = null
                step = SetupStep.CONFIRM
            }
        }
    }
    BackHandler(onBack = ::back)

    Column(Modifier.fillMaxSize()) {
        VaultTopRow(
            nav = if (step == SetupStep.CODE) {
                ToolbarAction("Back", Icons.AutoMirrored.Outlined.ArrowBack, ::back)
            } else {
                ToolbarAction("Close", Icons.Outlined.Close, ::leave)
            },
            counter = VaultCopy.step(step.ordinal + 1, SetupStep.entries.size),
            motion = motion,
        )
        val slide = with(LocalDensity.current) { VaultSizes.stepSlide.roundToPx() }
        AnimatedContent(
            targetState = step,
            transitionSpec = { motion.stepSlide(targetState > initialState, slide) },
            label = "setupStep",
            modifier = Modifier.weight(1f),
        ) { s ->
            when (s) {
                SetupStep.CHOOSE -> PinPrompt(
                    onPin = { pin ->
                        val problem = PinRules.check(pin)
                        if (problem != null) {
                            PinVerdict.Rejected(VaultCopy.pinProblem(problem))
                        } else {
                            first = pin
                            mismatch = false
                            step = SetupStep.CONFIRM
                            PinVerdict.Accepted
                        }
                    },
                    header = {
                        notice?.let { Banner(it, icon = Icons.Outlined.Info, tone = BannerTone.NEUTRAL, modifier = Modifier.padding(bottom = Spacing.l)) }
                        VaultHeadline(Icons.Outlined.Lock, VaultCopy.SETUP_TITLE, body = VaultCopy.SETUP_BODY)
                        WarningCard(VaultCopy.uninstallWarning(appName), Modifier.padding(top = Spacing.l))
                    },
                    // Large text: the explanation scrolls, so the warning that must not be missed comes first.
                    compactHeader = {
                        notice?.let { Banner(it, icon = Icons.Outlined.Info, tone = BannerTone.NEUTRAL, modifier = Modifier.padding(bottom = Spacing.l)) }
                        WarningCard(VaultCopy.uninstallWarning(appName))
                        VaultHeadline(Icons.Outlined.Lock, VaultCopy.SETUP_TITLE, Modifier.padding(top = Spacing.l), body = VaultCopy.SETUP_BODY)
                    },
                    label = VaultCopy.CHOOSE_PIN,
                    helper = VaultCopy.SEPARATE_PIN,
                    startError = if (mismatch) VaultCopy.PIN_MISMATCH else null,
                    entry = chooseEntry,
                )
                SetupStep.CONFIRM -> PinPrompt(
                    onPin = { pin ->
                        when (val r = controller.beginSetup(first, pin)) {
                            is SetupStart.Ready -> {
                                draft = r.draft
                                step = SetupStep.CODE
                                PinVerdict.Accepted
                            }
                            SetupStart.Mismatch -> {
                                first = ""
                                mismatch = true
                                chooseEntry.clear()
                                step = SetupStep.CHOOSE
                                PinVerdict.Accepted
                            }
                            is SetupStart.Refused -> PinVerdict.Rejected(VaultCopy.pinProblem(r.problem))
                        }
                    },
                    header = {
                        VaultHeadline(Icons.Outlined.Lock, VaultCopy.CONFIRM_TITLE)
                        if (biometricReady) {
                            SwitchRow(VaultCopy.BIOMETRIC_ROW, VaultCopy.BIOMETRIC_ROW_BODY, biometric, Modifier.padding(top = Spacing.l)) { biometric = it }
                        }
                    },
                )
                SetupStep.CODE -> {
                    val d = draft
                    if (d != null) {
                        RecoveryCodePage(
                            code = d.recoveryCode,
                            vault = controller.vault,
                            session = session,
                            confirmLabel = VaultCopy.CREATE,
                            busy = creating.busy,
                            onConfirm = { lastFour ->
                                // Deriving the keys takes a moment: a second tap while it runs is ignored. A write that fails (a
                                // full disk) keeps the draft, and the next tap finishes the setup.
                                scope.launch {
                                    val r = creating.run { controller.finishSetup(d, lastFour) } ?: return@launch
                                    if (r.isFailure) {
                                        session.say(VaultCopy.CREATE_FAILED)
                                    } else if (r.getOrThrow()) {
                                        session.justCreated = true
                                        session.enrollBiometric = biometricReady && biometric
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    if (askStop) {
        AlertDialog(
            onDismissRequest = { askStop = false },
            title = { Text(VaultCopy.STOP_SETUP) },
            text = { Text(VaultCopy.STOP_SETUP_BODY) },
            confirmButton = {
                FilledTonalButton(onClick = {
                    askStop = false
                    onClose()
                }) { Text("Stop") }
            },
            dismissButton = { TextButton(onClick = { askStop = false }) { Text("Keep going") } },
        )
    }
}

private enum class NewPinStep { CHOOSE, CONFIRM }

/**
 * After a recovery-code unlock the vault asks for a new PIN before anything else (design 5.30). Leaving locks it
 * again; the old PIN is the thing that was forgotten, so it is not asked for.
 */
@Composable
internal fun NewPinFlow(controller: VaultController, onClose: () -> Unit) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    var step by remember { mutableStateOf(NewPinStep.CHOOSE) }
    var first by remember { mutableStateOf("") }
    var mismatch by remember { mutableStateOf(false) }

    fun leave() {
        controller.lock()
        onClose()
    }
    BackHandler { if (step == NewPinStep.CONFIRM) step = NewPinStep.CHOOSE else leave() }

    Column(Modifier.fillMaxSize()) {
        VaultTopRow(ToolbarAction("Close", Icons.Outlined.Close, ::leave), counter = VaultCopy.step(step.ordinal + 1, 2), motion = motion)
        val slide = with(LocalDensity.current) { VaultSizes.stepSlide.roundToPx() }
        AnimatedContent(step, transitionSpec = { motion.stepSlide(targetState > initialState, slide) }, label = "newPin", modifier = Modifier.weight(1f)) { s ->
            when (s) {
                NewPinStep.CHOOSE -> PinPrompt(
                    onPin = { pin ->
                        val problem = PinRules.check(pin)
                        if (problem != null) {
                            PinVerdict.Rejected(VaultCopy.pinProblem(problem))
                        } else {
                            first = pin
                            mismatch = false
                            step = NewPinStep.CONFIRM
                            PinVerdict.Accepted
                        }
                    },
                    header = { VaultHeadline(Icons.Outlined.LockReset, VaultCopy.NEW_PIN_TITLE, body = VaultCopy.NEW_PIN_BODY) },
                    helper = VaultCopy.SEPARATE_PIN,
                    startError = if (mismatch) VaultCopy.PIN_MISMATCH else null,
                )
                NewPinStep.CONFIRM -> PinPrompt(
                    onPin = { pin ->
                        when (val r = controller.changePin(null, first, pin)) {
                            Vault.PinChange.Changed -> {
                                haptics.perform(HapticFeedbackType.Confirm)
                                PinVerdict.Accepted
                            }
                            Vault.PinChange.Mismatch -> {
                                mismatch = true
                                step = NewPinStep.CHOOSE
                                PinVerdict.Accepted
                            }
                            is Vault.PinChange.Refused -> PinVerdict.Rejected(VaultCopy.pinProblem(r.problem))
                            is Vault.PinChange.Denied -> PinVerdict.Rejected(VaultCopy.unlockMessage(r.reason) ?: VaultCopy.PIN_MISMATCH)
                            is Vault.PinChange.NotSaved -> PinVerdict.Rejected(VaultCopy.pinNotSaved(r.outOfSpace))
                        }
                    },
                    header = { VaultHeadline(Icons.Outlined.LockReset, VaultCopy.CONFIRM_TITLE) },
                )
            }
        }
    }
}

/** A setup step comes in from the side it moves towards: 24 dp and a fade (5.28); reduced motion fades only. */
internal fun MotionTokens.stepSlide(forward: Boolean, slidePx: Int): ContentTransform {
    if (reduced) return fadeIn(effects()) togetherWith fadeOut(effects())
    val dir = if (forward) 1 else -1
    return (slideInHorizontally(spatial()) { dir * slidePx } + fadeIn(effects())) togetherWith
        (slideOutHorizontally(spatial()) { -dir * slidePx } + fadeOut(effectsFast()))
}

/**
 * A tonal row with a switch: the whole row toggles, haptics on and off (7.9). Dot: no fill and the outline of its
 * [shape], which joins the dotted divider of a group when it is a segment of one. [icon] is the row's icon well: in a
 * group whose other rows have one, so every row of the group starts its text at the same place.
 */
@Composable
internal fun SwitchRow(
    title: String,
    body: String?,
    checked: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = GalleryShape.l,
    icon: ImageVector? = null,
    onChange: (Boolean) -> Unit,
) {
    val haptics = LocalHaptics.current
    val dot = LocalUiStyle.current.isDot
    Surface(
        color = containerFill(MaterialTheme.colorScheme.surfaceContainer),
        shape = if (dot) shape.forDot() else shape,
        modifier = modifier.fillMaxWidth().then(if (dot) Modifier.dotSegmentOutline(shape) else Modifier),
    ) {
        Row(
            Modifier
                .toggleable(checked, enabled = enabled, role = Role.Switch) {
                    haptics.perform(if (it) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                    onChange(it)
                }
                .heightIn(min = LocalLookTokens.current.listItemMinHeight)
                .padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            if (icon != null) IconWell(icon)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (body != null) Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        }
    }
}

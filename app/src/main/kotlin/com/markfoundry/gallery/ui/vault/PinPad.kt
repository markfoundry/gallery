package com.markfoundry.gallery.ui.vault

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.PRESS_SCALE_KEY
import com.markfoundry.gallery.ui.components.dot.DotCounter
import com.markfoundry.gallery.ui.components.dot.DotType
import com.markfoundry.gallery.ui.components.dot.mono
import com.markfoundry.gallery.ui.components.pressScale
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionTokens
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.theme.tabular
import kotlinx.coroutines.launch

/**
 * The wrong-PIN shake of the dot row: 3 cycles of 8 dp in 300 ms (design 5.28); none with reduced motion. Dot:
 * six hard steps over 240 ms (DESIGN-DOT 7.D12).
 */
@Stable
internal class PinShake {
    val progress = Animatable(1f)

    suspend fun run(motion: MotionTokens) {
        if (motion.reduced) return
        progress.snapTo(0f)
        progress.animateTo(1f, if (motion.stepped) motion.ratchet(VaultLogic.DOT_SHAKE_STEPS, VaultLogic.DOT_SHAKE_MS) else tween(VaultLogic.SHAKE_MS, easing = LinearEasing))
    }
}

/**
 * The six PIN dots: an outlined ring while empty, filled `primary` once typed, each popping 1 to 1.25 to 1 as it
 * fills. TalkBack hears only how many are entered ("PIN, 3 of 6 digits entered"), never which.
 */
@Composable
internal fun PinDots(count: Int, length: Int, shake: PinShake, modifier: Modifier = Modifier, dimmed: Boolean = false) {
    val motion = LocalMotion.current
    val shakePx = with(LocalDensity.current) { VaultSizes.shake.toPx() }
    val alpha by animateFloatAsState(if (dimmed) DIMMED else 1f, motion.effects(), label = "dotsDim")
    Row(
        modifier
            .graphicsLayer {
                val p = shake.progress.value
                translationX = (if (motion.stepped) VaultLogic.dotShake(p) else VaultLogic.shake(p)) * shakePx
                this.alpha = alpha
            }
            .clearAndSetSemantics {
                contentDescription = VaultCopy.pinDotsLabel(count, length)
                liveRegion = LiveRegionMode.Polite
            },
        horizontalArrangement = Arrangement.spacedBy(VaultSizes.dotGap),
    ) {
        for (i in 0 until length) key(i) { PinDot(filled = i < count, motion = motion) }
    }
}

@Composable
private fun PinDot(filled: Boolean, motion: MotionTokens) {
    val scheme = MaterialTheme.colorScheme
    val fill by animateColorAsState(if (filled) scheme.primary else Color.Transparent, motion.effectsFast(), label = "dotFill")
    val ring by animateColorAsState(if (filled) scheme.primary else scheme.outline, motion.effectsFast(), label = "dotRing")
    val pop = remember { Animatable(1f) }
    LaunchedEffect(filled) {
        if (filled && !motion.reduced) {
            pop.snapTo(0f)
            pop.animateTo(1f, tween(DOT_POP_MS, easing = LinearEasing))
        }
    }
    Box(
        Modifier
            .size(VaultSizes.dot)
            .graphicsLayer {
                val s = VaultLogic.dotPop(pop.value)
                scaleX = s
                scaleY = s
            }
            .drawBehind {
                val stroke = VaultSizes.dotRing.toPx()
                val r = size.minDimension / 2
                drawCircle(fill, r)
                drawCircle(ring, r - stroke / 2, Offset(size.width / 2, size.height / 2), style = Stroke(stroke))
            },
    )
}

/** A key that is not a digit: the biometric key (bottom start) or backspace (bottom end). */
@Immutable
internal data class KeypadKey(val icon: ImageVector, val label: String, val onClick: () -> Unit, val tint: KeyTint = KeyTint.VARIANT)

internal enum class KeyTint { PRIMARY, VARIANT }

/**
 * The PIN keypad (design 5.28, 6.4): 3 x 4 keys of [keySize] (76 dp unless the screen is short), digits on
 * `surfaceContainerHigh` circles, 28 sp (at most 32 sp with large text), pressed keys scale to 0.94 and tick
 * (`VirtualKey`). [leading] sits bottom start (the fingerprint key), backspace bottom end. During a lockout the
 * digits are off but the fingerprint key still works ([leadingEnabled]).
 */
@Composable
internal fun Keypad(
    keySize: Dp,
    enabled: Boolean,
    onDigit: (Char) -> Unit,
    onBackspace: () -> Unit,
    modifier: Modifier = Modifier,
    leading: KeypadKey? = null,
    leadingEnabled: Boolean = enabled,
) {
    val alpha by animateFloatAsState(if (enabled) 1f else DISABLED, LocalMotion.current.effects(), label = "keypad")
    val keys = Modifier.alpha(alpha)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(VaultSizes.keyRowGap)) {
        for (row in DIGIT_ROWS) {
            Row(horizontalArrangement = Arrangement.spacedBy(VaultSizes.keyColumnGap)) {
                for (d in row) DigitKey(d, keySize, enabled, keys) { onDigit(d) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(VaultSizes.keyColumnGap)) {
            if (leading != null) IconKey(leading, keySize, leadingEnabled) else Box(Modifier.size(keySize))
            DigitKey('0', keySize, enabled, keys) { onDigit('0') }
            IconKey(KeypadKey(Icons.AutoMirrored.Outlined.Backspace, "Delete last digit", onBackspace), keySize, enabled, keys)
        }
    }
}

@Composable
private fun DigitKey(digit: Char, size: Dp, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val haptics = LocalHaptics.current
    val interaction = remember { MutableInteractionSource() }
    val fontScale = LocalDensity.current.fontScale
    val base = MaterialTheme.typography.headlineMedium
    val dot = LocalUiStyle.current.isDot
    val style = remember(base, fontScale, dot) {
        base.copy(fontWeight = FontWeight.Normal, fontSize = minOf(base.fontSize.value, KEY_DIGIT_MAX_SP / fontScale).sp, textAlign = TextAlign.Center)
            .let { if (dot) it.mono() else it }
    }
    // Dot (DESIGN-DOT 5, "Keypad key"): an outlined circle with a mono digit, no fill.
    Surface(
        onClick = {
            haptics.perform(HapticFeedbackType.VirtualKey)
            onClick()
        },
        enabled = enabled,
        shape = CircleShape,
        color = if (dot) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = if (dot) BorderStroke(DotSizes.outline, MaterialTheme.colorScheme.outline) else null,
        interactionSource = interaction,
        modifier = modifier.size(size).pressScale(interaction, PRESS_SCALE_KEY),
    ) {
        Box(contentAlignment = Alignment.Center) { Text(digit.toString(), style = style) }
    }
}

@Composable
private fun IconKey(key: KeypadKey, size: Dp, enabled: Boolean, modifier: Modifier = Modifier) {
    val haptics = LocalHaptics.current
    val interaction = remember { MutableInteractionSource() }
    val tint = if (key.tint == KeyTint.PRIMARY) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val dot = LocalUiStyle.current.isDot
    Surface(
        onClick = {
            haptics.perform(HapticFeedbackType.VirtualKey)
            key.onClick()
        },
        enabled = enabled,
        shape = CircleShape,
        color = Color.Transparent,
        contentColor = tint,
        border = if (dot) BorderStroke(DotSizes.outline, MaterialTheme.colorScheme.outline) else null,
        interactionSource = interaction,
        modifier = modifier.size(size).pressScale(interaction, PRESS_SCALE_KEY),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(key.icon, contentDescription = key.label) }
    }
}

private val DIGIT_ROWS = listOf("123", "456", "789")
private const val DOT_POP_MS = 160
private const val DIMMED = 0.6f
private const val DISABLED = 0.38f

private enum class Slot { PROBE, HEADER, PIN, KEYPAD, FOOTER }

/**
 * A PIN page: [header] (the explanation) at the top, then the [pin] area, the keypad and an optional [footer] pinned
 * at the bottom. Keys are as large as the design allows while the header still fits; on a short screen they shrink
 * (down to 56 dp). When the header does not fit even then (large text) it scrolls, and the page shows
 * [compactHeader] instead when there is one (the same content with what must be read first at the top: the setup's
 * data-loss warning) and fades the cut edge of the header while more is below or above it.
 */
@Composable
internal fun PinLayout(
    header: @Composable ColumnScope.() -> Unit,
    pin: @Composable () -> Unit,
    keypad: @Composable (keySize: Dp) -> Unit,
    modifier: Modifier = Modifier,
    footer: @Composable () -> Unit = {},
    compactHeader: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val scroll = rememberScrollState()
    SubcomposeLayout(modifier) { constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val loose = Constraints(maxWidth = w)
        // The full header, measured on its own, says whether it fits; the page then shows it or the compact one.
        val probe = subcompose(Slot.PROBE) { Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.screenMargin), content = header) }
        val wanted = probe.maxOfOrNull { it.maxIntrinsicHeight(w) } ?: 0
        val pinPlaced = subcompose(Slot.PIN, pin).map { it.measure(loose) }
        val footerPlaced = subcompose(Slot.FOOTER, footer).map { it.measure(loose) }
        val pinH = pinPlaced.sumOf { it.height }
        val footerH = footerPlaced.sumOf { it.height }
        val rowGap = VaultSizes.keyRowGap.roundToPx()
        val keyMin = VaultSizes.keyMin.roundToPx()
        val fits = VaultLogic.headerFits(h, wanted + pinH, rowGap, footerH, keyMin)
        val shown = if (fits || compactHeader == null) header else compactHeader
        val headerSlot = subcompose(Slot.HEADER) {
            Column(Modifier.fillMaxWidth().scrollFade(scroll).verticalScroll(scroll).padding(horizontal = Spacing.screenMargin), content = shown)
        }
        val key = VaultLogic.keySize(
            availablePx = h,
            aboveKeypadPx = wanted + pinH,
            rowGapPx = rowGap,
            footerPx = footerH,
            minPx = keyMin,
            maxPx = VaultSizes.keyMax.roundToPx(),
        )
        val keypadPlaced = subcompose(Slot.KEYPAD) { keypad(key.toDp()) }.map { it.measure(loose) }
        val keypadH = keypadPlaced.sumOf { it.height }
        val headerH = (h - pinH - keypadH - footerH).coerceAtLeast(0)
        val headerPlaced = headerSlot.map { it.measure(Constraints(minWidth = w, maxWidth = w, minHeight = 0, maxHeight = headerH)) }
        layout(w, h) {
            // A short header (the confirm step, the unlock page) sits in the middle of the room above the dots, not at its top edge.
            headerPlaced.forEach { it.place(0, VaultLogic.headerTop(headerH, it.height)) }
            var y = headerH
            for (group in listOf(pinPlaced, keypadPlaced, footerPlaced)) {
                for (p in group) p.place((w - p.width) / 2, y)
                y += group.sumOf { it.height }
            }
        }
    }
}

/**
 * Fades the edge of a scrolling column that is cut ([state] can still move that way) to nothing over 32 dp, so a
 * line that is half hidden reads as "more is here", not as the end of the text.
 */
internal fun Modifier.scrollFade(state: ScrollState): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val fade = minOf(Spacing.xl.toPx(), size.height / 2)
        if (fade <= 0f) return@drawWithContent
        if (state.canScrollForward) {
            drawRect(
                Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height - fade, endY = size.height),
                topLeft = Offset(0f, size.height - fade),
                size = Size(size.width, fade),
                blendMode = BlendMode.DstIn,
            )
        }
        if (state.canScrollBackward) {
            drawRect(
                Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = 0f, endY = fade),
                size = Size(size.width, fade),
                blendMode = BlendMode.DstIn,
            )
        }
    }

/** The line under the dots. A countdown keeps one content key while its digits tick, so it does not cross-fade each second. */
@Immutable
private data class PinLine(val text: String?, val error: Boolean, val speech: String?, val countdown: String? = null)

/**
 * Dot (DESIGN-DOT 5, "Vault unlock"): the lockout's time left as dot.hero digits ([value], "0:30"), with the sentence
 * under it in mono. TalkBack hears [speech] only (the same 30, 10 and 0 second points as the sentence did), so the
 * sentence below is hidden from it and the ticking never speaks.
 */
@Composable
private fun LockoutReadout(value: String, sentence: String, speech: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        DotCounter(value, DotType.hero, color = MaterialTheme.colorScheme.onSurface, spoken = speech, live = true, fallback = MaterialTheme.typography.headlineMedium)
        Text(
            sentence,
            style = MaterialTheme.typography.bodySmall.tabular.mono(),
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = Spacing.s).clearAndSetSemantics {},
        )
    }
}

/** What a PIN page does with a complete PIN. */
internal sealed interface PinVerdict {
    /** Accepted: the caller moves on (the dots stay full while the next step comes in). */
    data object Accepted : PinVerdict

    /** Refused: the dots shake, [message] shows under them and the entry clears. */
    data class Rejected(val message: String) : PinVerdict
}

/**
 * One PIN entry (setup, confirm, unlock, change PIN, delete): [header] above, then [label], the dots, a line that
 * shows [helper] or the latest error, and the keypad. [onPin] runs off the keypad once 6 digits are in (it may take
 * a moment: key derivation); meanwhile the keys are off and the dots dim. [locked] disables the keys (a lockout)
 * and [status] replaces the helper line (for example the countdown, which TalkBack hears as [statusSpeech] so it
 * speaks only when that changes). [startError] opens the page already shaking with that message (a PIN that did
 * not match sends setup back here). [compactHeader] replaces [header] when the header does not fit above the keys at
 * large text (see [PinLayout]). [entry] is the PIN being typed, for a page that needs to know whether anything has been
 * typed (Close on the first setup step asks only then).
 */
@Composable
internal fun PinPrompt(
    onPin: suspend (String) -> PinVerdict,
    header: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    helper: String? = null,
    status: String? = null,
    statusIsError: Boolean = false,
    statusSpeech: String? = null,
    statusCountdown: String? = null,
    locked: Boolean = false,
    leading: KeypadKey? = null,
    startError: String? = null,
    footer: @Composable () -> Unit = {},
    compactHeader: (@Composable ColumnScope.() -> Unit)? = null,
    entry: PinEntry = remember { PinEntry() },
) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val dot = LocalUiStyle.current.isDot
    val scope = rememberCoroutineScope()
    val shake = remember { PinShake() }
    var error by remember { mutableStateOf(startError) }
    var busy by remember { mutableStateOf(false) }
    // A lockout takes the "Wrong PIN" that caused it when it STARTS (its countdown hides the line then), so no frame after it ends
    // shows the old one. Keyed on the error too: it can land after the lock did.
    LaunchedEffect(locked, error) { error = VaultLogic.errorUnderLockout(locked, error) }
    LaunchedEffect(Unit) {
        if (startError != null) {
            haptics.perform(HapticFeedbackType.Reject)
            shake.run(motion)
        }
    }

    fun type(d: Char) {
        if (busy || locked) return
        if (entry.count == 0) error = null
        if (!entry.type(d)) return
        busy = true
        scope.launch {
            val verdict = try {
                onPin(entry.digits)
            } finally {
                busy = false
            }
            if (verdict is PinVerdict.Rejected) {
                error = verdict.message
                haptics.perform(HapticFeedbackType.Reject)
                entry.clear()
                shake.run(motion)
            }
        }
    }

    PinLayout(
        header = header,
        compactHeader = compactHeader,
        // The bottom row of keys stays clear of the navigation bar (gesture pill or buttons).
        modifier = modifier.windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = Spacing.m),
        pin = {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = Spacing.screenMargin, vertical = Spacing.l),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (label != null) {
                    Text(label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = Spacing.m))
                }
                PinDots(entry.count, entry.length, shake, dimmed = busy)
                // A lockout's countdown wins over the error that caused it.
                val showStatus = status != null && (locked || error == null)
                val line = if (showStatus) status else error ?: helper
                val isError = if (showStatus) statusIsError else error != null
                AnimatedContent(
                    targetState = PinLine(line, isError, if (showStatus) statusSpeech else null, if (showStatus && dot) statusCountdown else null),
                    contentKey = { it.copy(text = if (it.speech != null) null else it.text, countdown = null) },
                    transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effectsFast()) },
                    label = "pinLine",
                    modifier = Modifier.padding(top = Spacing.m).heightIn(min = Spacing.l),
                ) { shown ->
                    if (shown.text != null && shown.countdown != null && shown.speech != null) {
                        LockoutReadout(shown.countdown, shown.text, shown.speech)
                    } else if (shown.text != null) {
                        Text(
                            shown.text,
                            // A wrong PIN and a lockout are the one thing to read on the page: body size, not a caption.
                            style = MaterialTheme.typography.bodyMedium.tabular,
                            color = if (shown.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = when {
                                shown.speech != null -> Modifier.clearAndSetSemantics {
                                    contentDescription = shown.speech
                                    liveRegion = LiveRegionMode.Polite
                                }
                                shown.error -> Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                else -> Modifier
                            },
                        )
                    }
                }
            }
        },
        keypad = { size ->
            Keypad(
                keySize = size,
                enabled = !busy && !locked,
                onDigit = ::type,
                onBackspace = {
                    if (!busy) entry.backspace()
                },
                leading = leading,
                leadingEnabled = !busy,
            )
        },
        footer = footer,
    )
}

package com.markfoundry.gallery.ui.editor

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import kotlin.math.abs

/**
 * The editor's ruler slider (6.4, 5.12, 5.13): ticks on a strip that moves under a fixed centre mark. Drag to change
 * [value] (shown live through [onChange], recorded once through [onCommit] on release), double tap to go back to 0.
 * Every tick that passes the mark gives a light haptic and arriving at 0 a firmer one (7.9). TalkBack sees one
 * adjustable node named [label] whose value reads [spoken]; a keyboard or D-pad moves it one step per press.
 * Dot (DESIGN-DOT 5, editor): the ticks are dots, the zero tick the signal red, under the same fixed mark.
 */
@Composable
internal fun RulerSlider(
    value: Float,
    spec: RulerSpec,
    unit: Dp,
    label: String,
    spoken: (Float) -> String,
    onChange: (Float) -> Unit,
    onCommit: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val haptics = LocalHaptics.current
    val scheme = MaterialTheme.colorScheme
    val dot = LocalUiStyle.current.isDot
    val current by rememberUpdatedState(value)
    val change by rememberUpdatedState(onChange)
    val commit by rememberUpdatedState(onCommit)
    // While dragging, the strip follows the finger; between drags it follows [value] (undo, reset, another control).
    var dragging by remember { mutableStateOf(false) }
    var live by remember { mutableFloatStateOf(value) }
    val shown = if (dragging) live else value
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val fade by animateFloatAsState(if (enabled) 1f else DISABLED_ALPHA, LocalMotion.current.effects(), label = "rulerEnabled")

    fun feel(old: Float, new: Float) {
        when (RulerMath.feel(old, new, spec)) {
            RulerFeel.TICK -> haptics.perform(HapticFeedbackType.SegmentFrequentTick)
            RulerFeel.ZERO -> haptics.perform(HapticFeedbackType.SegmentTick)
            RulerFeel.NONE -> Unit
        }
    }

    fun step(by: Float) {
        val next = RulerMath.snap(current + by, spec, magnet = false)
        if (next != current) {
            feel(current, next)
            commit(next)
        }
    }

    Canvas(
        modifier
            .fillMaxWidth()
            .height(EditorMetrics.rulerHeight)
            .alpha(fade)
            .semantics {
                contentDescription = label
                stateDescription = spoken(shown)
                progressBarRangeInfo = ProgressBarRangeInfo(shown, spec.range, spec.a11ySteps)
                if (enabled) {
                    setProgress { target ->
                        val v = RulerMath.snap(target, spec, magnet = false)
                        if (v != current) commit(v)
                        true
                    }
                }
            }
            .focusable(enabled)
            .onKeyEvent { e ->
                if (!enabled || e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (e.key) {
                    Key.DirectionRight -> { step(if (rtl) -spec.step else spec.step); true }
                    Key.DirectionLeft -> { step(if (rtl) spec.step else -spec.step); true }
                    else -> false
                }
            }
            .pointerInput(enabled, spec, unit) {
                if (!enabled) return@pointerInput
                detectTapGestures(onDoubleTap = {
                    if (current != 0f) {
                        haptics.perform(HapticFeedbackType.SegmentTick)
                        commit(0f)
                    }
                })
            }
            .pointerInput(enabled, spec, unit) {
                if (!enabled) return@pointerInput
                val perUnit = unit.toPx()
                var start = 0f
                var moved = 0f
                detectHorizontalDragGestures(
                    onDragStart = {
                        start = current
                        live = current
                        moved = 0f
                        dragging = true
                    },
                    // Always commit: a drag that comes back to where it started still ends the live preview.
                    onDragEnd = {
                        dragging = false
                        commit(live)
                    },
                    onDragCancel = {
                        dragging = false
                        commit(live)
                    },
                    onHorizontalDrag = { ch, dx ->
                        ch.consume()
                        moved += if (rtl) -dx else dx
                        val next = RulerMath.dragged(start, moved, perUnit, spec)
                        if (next != live) {
                            feel(live, next)
                            live = next
                            change(next)
                        }
                    },
                )
            },
    ) {
        val perUnit = unit.toPx()
        val mid = size.width / 2
        val half = size.width / 2
        val minor = EditorMetrics.tickMinor.toPx()
        val major = EditorMetrics.tickMajor.toPx()
        val zero = EditorMetrics.tickZero.toPx()
        val stroke = EditorMetrics.handleStroke.toPx() / 2
        val cy = size.height / 2
        val span = half / perUnit
        for (t in RulerMath.ticks(shown - span, shown + span, spec)) {
            val dx = (t - shown) * perUnit
            val x = if (rtl) mid - dx else mid + dx
            // Ticks fade toward the ends of the strip.
            val edge = (abs(dx) / half).coerceIn(0f, 1f)
            val a = (1f - edge * edge).coerceIn(MIN_TICK_ALPHA, 1f)
            val h = when {
                t == 0f -> zero
                RulerMath.isMajor(t, spec) -> major
                else -> minor
            }
            if (dot) {
                // A dot per tick, larger for the major ones; zero is the signal dot.
                val r = when {
                    t == 0f -> stroke * DOT_ZERO
                    RulerMath.isMajor(t, spec) -> stroke * DOT_MAJOR
                    else -> stroke
                }
                drawCircle(if (t == 0f) scheme.error.copy(alpha = a) else scheme.onSurfaceVariant.copy(alpha = a), r, Offset(x, cy + zero / 2 + r * 2))
            } else {
                drawLine(scheme.onSurfaceVariant.copy(alpha = a), Offset(x, cy - h / 2), Offset(x, cy + h / 2), stroke, StrokeCap.Round)
            }
        }
        // The fixed mark: the value under it is the value.
        val markH = zero + minor
        drawLine(scheme.primary, Offset(mid, cy - markH / 2), Offset(mid, cy + markH / 2), stroke * 2, StrokeCap.Round)
    }
}

private const val DISABLED_ALPHA = 0.38f
private const val MIN_TICK_ALPHA = 0.12f
/** Dot ticks: major and zero dots as multiples of the minor dot's radius. */
private const val DOT_MAJOR = 1.5f
private const val DOT_ZERO = 2f

package com.markfoundry.gallery.ui.components.dot

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.Spacing
import kotlin.math.min
import kotlin.math.roundToInt

/** Dots in a [DotSeekBar] unless the caller asks for another count. */
const val SEEK_DOTS = 32

/** The dot the head sits on for [value] (0 to 1) in a row of [dots]: the first at 0, the last at 1, so the head is always on the row. */
fun seekHead(value: Float, dots: Int): Int = (value.coerceIn(0f, 1f) * (dots - 1)).roundToInt().coerceIn(0, (dots - 1).coerceAtLeast(0))

/**
 * The value (0 to 1) under a finger at pixel [x] of a row [width] wide holding [dots] dots: 0 at the first dot's centre,
 * 1 at the last one's, mirrored in a right-to-left layout. Continuous, so a long video seeks finely while the head
 * still snaps to the nearest dot ([seekHead] of this value is the dot under the finger).
 */
fun seekFraction(x: Float, width: Float, dots: Int, rtl: Boolean): Float {
    if (width <= 0f || dots < 2) return 0f
    val pitch = width / dots
    val f = ((x - pitch / 2) / (width - pitch)).coerceIn(0f, 1f)
    return if (rtl) 1f - f else f
}

/** The head is a little larger than the rest, and larger again while a finger holds it. */
private const val HEAD_REST = 1.25f
private const val HEAD_HELD = 1.7f

/**
 * The seek bar of the Dot style (DESIGN-DOT 5, "Video controls"): a row of dots like [DotProgress], with ONE head dot
 * ([head], the signal red) that the finger moves. Dots before the head are [lit], the ones after it [rest]; the head
 * is on the row at 0 and at 1. 48 dp tall to touch. Nothing animates (the head moves one dot at a time), so reduced
 * motion needs nothing; every dot the finger crosses gets a SegmentFrequentTick.
 *
 * A press seeks to the finger and a drag follows it: [onValueChange] gets the new value (0 to 1) as it moves and
 * [onValueChangeFinished] runs when the finger lifts or the gesture is cancelled. [value] is read while drawing, so the
 * caller's own state drives the head. TalkBack hears [description] and [valueText] and adjusts in steps of [step]
 * (a share of the range) through [onAdjust], which gets the stepped value.
 */
@Composable
fun DotSeekBar(
    value: () -> Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    description: String,
    valueText: String,
    step: Float,
    lit: Color,
    rest: Color,
    head: Color,
    modifier: Modifier = Modifier,
    dots: Int = SEEK_DOTS,
    onAdjust: (Float) -> Unit = { onValueChange(it); onValueChangeFinished() },
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val change by rememberUpdatedState(onValueChange)
    val finished by rememberUpdatedState(onValueChangeFinished)
    val adjust by rememberUpdatedState(onAdjust)
    val haptics by rememberUpdatedState(LocalHaptics.current)
    var held by remember { mutableStateOf(false) }
    Spacer(
        modifier
            .fillMaxWidth()
            .height(Spacing.touchTarget)
            .semantics {
                contentDescription = description
                stateDescription = valueText
                progressBarRangeInfo = ProgressBarRangeInfo(value().coerceIn(0f, 1f), 0f..1f, steps = 0)
                setProgress { target ->
                    val now = value()
                    adjust((if (target > now) now + step else now - step).coerceIn(0f, 1f))
                    true
                }
            }
            .pointerInput(rtl, dots) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var last = -1
                    fun move(x: Float) {
                        val f = seekFraction(x, size.width.toFloat(), dots, rtl)
                        val at = seekHead(f, dots)
                        if (last >= 0 && at != last) haptics.perform(HapticFeedbackType.SegmentFrequentTick)
                        last = at
                        change(f)
                    }
                    down.consume()
                    held = true
                    try {
                        move(down.position.x)
                        drag(down.id) { moved ->
                            moved.consume()
                            move(moved.position.x)
                        }
                    } finally {
                        held = false
                        finished()
                    }
                }
            }
            .drawWithCache {
                val pitch = size.width / dots
                val d = min(DotSizes.progressDot.toPx(), pitch * 0.6f)
                val width = size.width
                val points = FloatArray(dots * 2) { i ->
                    if (i % 2 == 0) {
                        val x = pitch * (i / 2) + pitch / 2
                        if (rtl) width - x else x
                    } else {
                        size.height / 2
                    }
                }
                val ink = DotInk(d)
                val resting = DotInk(d * HEAD_REST)
                val holding = DotInk(d * HEAD_HELD)
                onDrawBehind {
                    drawIntoCanvas { canvas ->
                        val c = canvas.nativeCanvas
                        val at = seekHead(value(), dots)
                        if (at > 0) c.drawPoints(points, 0, at * 2, ink.paint(lit))
                        if (at < dots - 1) c.drawPoints(points, (at + 1) * 2, (dots - 1 - at) * 2, ink.paint(rest))
                        c.drawPoints(points, at * 2, 2, (if (held) holding else resting).paint(head))
                    }
                }
            },
    )
}

package com.markfoundry.gallery.ui.components.dot

import android.os.Build
import android.os.Trace
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import kotlin.math.ceil

/** Reveal for text that is simply there (no ripple). */
val FullReveal: () -> Float = { 1f }

/**
 * Whether dot text is drawn as dots here (DESIGN-DOT risk 2): not above a combined font scale of 1.5 and not with the
 * phone's bold text on; then it falls back to mono text, which the reader can enlarge and embolden as usual.
 */
@Composable
fun dotsReadable(): Boolean {
    val bold = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && LocalConfiguration.current.fontWeightAdjustment > 0
    return !bold && LocalDensity.current.fontScale <= DotPitch.MAX_SCALE
}

/**
 * Short display text drawn from our own 5 x 7 dots (DESIGN-DOT 4): dates, titles, counters, states. Always upper case;
 * never for sentences, buttons or anything a reader may want to copy. Measures `(6n - 1) x pitch` by `7 x pitch`;
 * when that is wider than the space it lowers the pitch down to 2 sp, and below that, or for any character outside
 * the sheet (another script), more than 16 characters, very large or bold text, it renders [fallback] text instead.
 *
 * The width fallback is not for good: once the text has the width the dots need again (a rotation, a fold, a window
 * resize; the activity handles those itself), the dots come back (review 1225b, P2 12).
 *
 * TalkBack hears [spoken] (pass the full form: a header shows "24 DEC" but says "Thursday, 24 December 2026, 14
 * items"), as a heading when [heading]. [ghost] draws the unlit dots at 14% (only at a pitch of 5 sp or more);
 * [signalAt] draws one character in the signal red; [reveal] (0 to 1, read while drawing) is the ripple-in (D1).
 * Geometry comes from [DotFont.layout]'s cache and is drawn with one `drawPoints` call; nothing is allocated per frame.
 */
@Composable
fun DotText(
    text: String,
    pitch: DotPitch,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    spoken: String = text,
    heading: Boolean = false,
    ghost: Boolean = false,
    signalAt: Int = -1,
    reveal: () -> Float = FullReveal,
    fallback: TextStyle = MaterialTheme.typography.titleMedium,
) {
    val ink = color.takeOrElse { LocalContentColor.current }
    val shown = remember(text) { text.uppercase() }
    // The width (px) the dots needed when they did not fit; 0 while they fit.
    var neededPx by remember(shown) { mutableIntStateOf(0) }
    val semantics = Modifier.clearAndSetSemantics {
        contentDescription = spoken
        if (heading) heading()
    }
    val drawable = dotsReadable() && shown.length <= DotType.MAX_CHARS && DotFont.supports(shown)
    if (neededPx > 0 || !drawable) {
        // Only width sent it to mono: watch the width, and go back to dots when they fit.
        val watch = if (drawable) Modifier.then(FitsAgainElement(neededPx) { neededPx = 0 }) else Modifier
        Text(shown, modifier.then(semantics).then(watch), color = ink, style = fallback.copy(fontFamily = MonoFamily), maxLines = 1, overflow = TextOverflow.Ellipsis)
        return
    }
    val signal = MaterialTheme.colorScheme.error
    Spacer(modifier.then(semantics).then(DotTextElement(DotFont.layout(shown), pitch, ink, signal, signalAt, ghost, reveal) { neededPx = it }))
}

/** The width (px) dots [widthPitches] wide need at the smallest pitch, [minPitchPx]: below it they fall back to mono. */
internal fun dotsNeedPx(widthPitches: Int, minPitchPx: Float): Int = ceil(widthPitches.coerceAtLeast(1) * minPitchPx).toInt()

/** Whether dots that needed [needPx] fit in [maxWidth] (or in an unbounded width): the same line both ways, so no flip-flop. */
internal fun dotsFit(bounded: Boolean, maxWidth: Int, needPx: Int): Boolean = !bounded || maxWidth >= needPx

/** On the mono fallback of dots that did not fit: calls [onFits] once the space is [needPx] wide again. */
private class FitsAgainElement(val needPx: Int, val onFits: () -> Unit) : ModifierNodeElement<FitsAgainNode>() {
    override fun create() = FitsAgainNode(needPx, onFits)

    override fun update(node: FitsAgainNode) {
        node.needPx = needPx
        node.onFits = onFits
        node.invalidateMeasurement()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "dotFitsAgain"
    }

    override fun equals(other: Any?): Boolean = other is FitsAgainElement && other.needPx == needPx

    override fun hashCode(): Int = needPx
}

private class FitsAgainNode(var needPx: Int, var onFits: () -> Unit) : Modifier.Node(), LayoutModifierNode {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        if (dotsFit(constraints.hasBoundedWidth, constraints.maxWidth, needPx)) onFits()
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
}

private val MonoFamily = androidx.compose.ui.text.font.FontFamily.Monospace

private class DotTextElement(
    val layout: DotLayout,
    val pitch: DotPitch,
    val ink: Color,
    val signal: Color,
    val signalAt: Int,
    val ghost: Boolean,
    val reveal: () -> Float,
    val onTooWide: (neededPx: Int) -> Unit,
) : ModifierNodeElement<DotTextNode>() {
    override fun create() = DotTextNode(layout, pitch, ink, signal, signalAt, ghost, reveal, onTooWide)

    override fun update(node: DotTextNode) {
        val remeasure = node.layout !== layout || node.pitch != pitch
        node.layout = layout
        node.pitch = pitch
        node.ink = ink
        node.signal = signal
        node.signalAt = signalAt
        node.ghost = ghost
        node.reveal = reveal
        node.onTooWide = onTooWide
        node.split = null
        if (remeasure) node.invalidateMeasurement()
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "dotText"
    }

    override fun equals(other: Any?): Boolean = other is DotTextElement && other.layout === layout && other.pitch == pitch &&
        other.ink == ink && other.signal == signal && other.signalAt == signalAt && other.ghost == ghost && other.reveal === reveal

    override fun hashCode(): Int = ((layout.hashCode() * 31 + pitch.hashCode()) * 31 + ink.hashCode()) * 31 + signalAt
}

private class DotTextNode(
    var layout: DotLayout,
    var pitch: DotPitch,
    var ink: Color,
    var signal: Color,
    var signalAt: Int,
    var ghost: Boolean,
    var reveal: () -> Float,
    var onTooWide: (neededPx: Int) -> Unit,
) : Modifier.Node(), LayoutModifierNode, DrawModifierNode {
    private val ink2 = DotInk()
    private var pitchPx = 0f
    private var ghostOk = false

    /** The signal character's dots and the rest, split once per text (only when [signalAt] is used). */
    var split: Pair<FloatArray, FloatArray>? = null

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val across = layout.widthPitches.coerceAtLeast(1)
        var p = pitch.px(this)
        if (constraints.hasBoundedWidth && across * p > constraints.maxWidth) {
            p = constraints.maxWidth / across.toFloat()
            val need = dotsNeedPx(across, DotType.min.px(this))
            if (!dotsFit(true, constraints.maxWidth, need)) onTooWide(need)
        }
        pitchPx = p
        ghostOk = p >= DotType.ghostMin.px(this)
        val w = ceil(layout.widthPitches * p).toInt().coerceIn(constraints.minWidth, constraints.maxWidth)
        val h = ceil(layout.heightPitches * p).toInt().coerceIn(constraints.minHeight, constraints.maxHeight)
        val placeable = measurable.measure(Constraints.fixed(w, h))
        return layout(w, h) { placeable.place(0, 0) }
    }

    // UnclosedTrace: nothing between the two calls throws except a crash of the draw itself, which ends the process, trace or no trace.
    @Suppress("UnclosedTrace")
    override fun ContentDrawScope.draw() {
        Trace.beginSection(TRACE_DOT_TEXT)
        val shown = layout.revealed(reveal())
        val p = pitchPx
        drawIntoCanvas { canvas ->
            val c = canvas.nativeCanvas
            c.save()
            c.scale(p, p)
            if (ghost && ghostOk) c.drawPoints(layout.ghost, 0, layout.ghost.size, ink2.paint(ink, GHOST_ALPHA))
            if (signalAt < 0 || signalAt >= layout.chars) {
                c.drawPoints(layout.lit, 0, shown * 2, ink2.paint(ink))
            } else {
                // Partial reveals draw every bucket of both parts; the signal text is never rippled in practice.
                val (rest, mark) = split ?: splitSignal(layout, signalAt).also { split = it }
                c.drawPoints(rest, 0, rest.size, ink2.paint(ink))
                c.drawPoints(mark, 0, mark.size, ink2.paint(signal))
            }
            c.restore()
        }
        Trace.endSection()
    }
}

private fun splitSignal(layout: DotLayout, at: Int): Pair<FloatArray, FloatArray> {
    val rest = ArrayList<Float>()
    val mark = ArrayList<Float>()
    for (i in 0 until layout.count) {
        val into = if (layout.owner[i].toInt() == at) mark else rest
        into += layout.lit[i * 2]
        into += layout.lit[i * 2 + 1]
    }
    return rest.toFloatArray() to mark.toFloatArray()
}

/** The trace section around a dot text draw (DESIGN-DOT risk 1: one header must cost under 0.3 ms). */
const val TRACE_DOT_TEXT = "DotText.draw"

/** Ghost dots: 14% of the ink (DESIGN-DOT 4). */
internal const val GHOST_ALPHA = 0.14f

/**
 * One reusable round-cap paint for dots drawn in pitch units (the canvas is scaled by the pitch, so the stroke is the
 * dot diameter as a share of it), or in pixels with a pixel [diameter]. Setting the colour allocates nothing.
 */
internal class DotInk(diameter: Float = DotFont.DOT) {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = android.graphics.Paint.Cap.ROUND
        strokeWidth = diameter
        style = android.graphics.Paint.Style.STROKE
    }

    fun paint(color: Color, alpha: Float = 1f): android.graphics.Paint = p.apply {
        this.color = if (alpha >= 1f) color.toArgb() else color.copy(alpha = color.alpha * alpha).toArgb()
    }

}

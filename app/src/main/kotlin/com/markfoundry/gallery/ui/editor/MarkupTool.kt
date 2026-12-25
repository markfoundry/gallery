package com.markfoundry.gallery.ui.editor

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FormatColorFill
import androidx.compose.material.icons.outlined.BorderColor
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.FormatColorFill
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconToggleButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke as StrokeStyle
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import com.markfoundry.gallery.edit.EditOp
import com.markfoundry.gallery.edit.EditState
import com.markfoundry.gallery.edit.Ink
import com.markfoundry.gallery.edit.InkTool
import com.markfoundry.gallery.edit.Mark
import com.markfoundry.gallery.edit.Markup
import com.markfoundry.gallery.edit.Stroke
import com.markfoundry.gallery.edit.TextLabels
import com.markfoundry.gallery.edit.TextMark
import com.markfoundry.gallery.ui.components.Haptics
import com.markfoundry.gallery.ui.components.dot.Slider
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import kotlin.math.atan2
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The Markup tool's working state (5.15): the chosen mode, colour, width and fill, the line under the finger, marks
 * waiting for the next preview (so ink never blinks between lift and render), the eraser's pick, and a text label
 * being typed or dragged (kept out of the render and drawn live instead).
 */
@Stable
internal class MarkupController(
    private val push: (EditOp) -> Unit,
    private val setPending: (EditOp?) -> Unit,
    private val nextId: () -> Int,
    private val marks: () -> List<Mark>,
) {
    /** Set by the screen from the app's haptics (they follow `settings.haptics`). */
    var haptics: Haptics = Haptics.Off

    var mode by mutableStateOf(MarkupMode.PEN)
    var colour by mutableIntStateOf(EditorCopy.inkColours[2].argb)
    var width by mutableIntStateOf(DEFAULT_WIDTH)
    var filled by mutableStateOf(false)

    /** A label being typed: placed but not recorded until Done. */
    var draft by mutableStateOf<TextMark?>(null)
        private set
    private var draftIsNew = false

    /** A label under a finger (drag to move, pinch to scale). */
    var moving by mutableStateOf<TextMark?>(null)
        private set
    private var movedText = false

    /** Marks recorded but not yet in the shown preview. */
    var awaiting by mutableStateOf<List<Mark>>(emptyList())
        private set

    /** The line being drawn, in 0..1 of the oriented image (x, y pairs) and its stylus pressure. */
    private val live = ArrayList<Float>()
    private val livePressure = ArrayList<Float>()
    private var liveStylus = false
    private var lastScreen = Offset.Unspecified
    var liveVersion by mutableIntStateOf(0)
        private set

    private var erasing = emptySet<Int>()

    /** Marks the preview must leave out: they are drawn live. */
    val hidden: Set<Int> get() = setOfNotNull(draft?.id, moving?.id)

    private val labels = LinkedHashMap<LabelKey, Pair<ImageBitmap, Float>>()

    /**
     * Drops marks from [awaiting] once the shown preview has them, or once they are no longer in the edit as they are
     * (undone, or replaced by a later move) or are drawn live again: a cancelled render must not leave a ghost.
     */
    fun rendered(state: EditState) {
        if (awaiting.isEmpty()) return
        val current = marks()
        val skip = hidden
        val kept = awaiting.filter { a -> state.marks.none { it == a } && current.any { it == a } && a.id !in skip }
        if (kept.size != awaiting.size) awaiting = kept
    }

    fun handle(e: CanvasEvent, m: MarkMapping?): Boolean {
        if (m == null) return false
        return when (mode) {
            MarkupMode.PEN, MarkupMode.HIGHLIGHTER -> ink(e, m)
            MarkupMode.ERASER -> erase(e, m)
            MarkupMode.TEXT -> text(e, m)
        }
    }

    private fun ink(e: CanvasEvent, m: MarkMapping): Boolean {
        when (e) {
            is CanvasEvent.Down -> {
                live.clear(); livePressure.clear()
                liveStylus = e.stylus
                add(m, e.at, e.pressure)
            }
            is CanvasEvent.Move -> {
                val d = e.at - lastScreen
                if (d.getDistance() >= MIN_STEP_PX) add(m, e.at, e.pressure)
            }
            CanvasEvent.Cancel -> {
                live.clear(); livePressure.clear()
                liveVersion++
            }
            is CanvasEvent.Up -> commitLine(m)
            is CanvasEvent.Transform, CanvasEvent.End -> return false
        }
        return true
    }

    private fun add(m: MarkMapping, at: Offset, pressure: Float) {
        val (x, y) = m.toNormalized(at.x, at.y)
        live += x; live += y
        livePressure += if (liveStylus) STYLUS_MIN + pressure.coerceIn(0f, 1f) * STYLUS_SPAN else 1f
        lastScreen = at
        liveVersion++
    }

    private fun commitLine(m: MarkMapping) {
        if (live.isEmpty()) return
        val tool = mode.ink ?: return
        val tolerance = SIMPLIFY_SCREEN_PX / m.screenPerOriented
        val (pts, prs) = Ink.simplify(live.toFloatArray(), if (liveStylus) livePressure.toFloatArray() else null, m.ow, m.oh, tolerance)
        val stroke = Stroke(nextId(), tool, colour, width * Markup.UNIT, pts, prs)
        live.clear(); livePressure.clear()
        awaiting = awaiting + stroke
        liveVersion++
        push(EditOp.Draw(stroke))
    }

    private fun erase(e: CanvasEvent, m: MarkMapping): Boolean {
        when (e) {
            is CanvasEvent.Down -> pick(m, e.at)
            is CanvasEvent.Move -> pick(m, e.at)
            CanvasEvent.Cancel -> {
                erasing = emptySet()
                setPending(null)
            }
            CanvasEvent.End -> return false
            is CanvasEvent.Up -> if (erasing.isNotEmpty()) {
                val ids = erasing.toList()
                erasing = emptySet()
                push(EditOp.Erase(ids))
            }
            is CanvasEvent.Transform -> return false
        }
        return true
    }

    private fun pick(m: MarkMapping, at: Offset) {
        val (x, y) = m.toOriented(at.x, at.y)
        val radius = ERASER_SCREEN_PX / m.screenPerOriented
        val visible = marks().filter { it.id !in erasing }
        val id = Markup.hit(visible, x, y, m.ow, m.oh, radius) { t -> halfSize(t, m) } ?: return
        erasing = erasing + id
        haptics.perform(HapticFeedbackType.SegmentTick)
        setPending(EditOp.Erase(erasing.toList()))
    }

    private fun text(e: CanvasEvent, m: MarkMapping): Boolean {
        when (e) {
            is CanvasEvent.Down -> {
                if (draft != null) return true
                val (x, y) = m.toOriented(e.at.x, e.at.y)
                val texts = marks().filterIsInstance<TextMark>()
                val id = Markup.hit(texts, x, y, m.ow, m.oh, TEXT_SLOP_SCREEN_PX / m.screenPerOriented) { t -> halfSize(t, m) }
                moving = texts.firstOrNull { it.id == id }
                movedText = false
            }
            is CanvasEvent.Move -> {
                val t = moving ?: return true
                if (!e.pastSlop) return true
                val (x, y) = m.toNormalized(e.at.x, e.at.y)
                val (px, py) = m.toNormalized(e.at.x - e.delta.x, e.at.y - e.delta.y)
                moving = t.copy(x = t.x + (x - px), y = t.y + (y - py))
                movedText = true
            }
            is CanvasEvent.Transform -> {
                val t = moving ?: return false
                val (x, y) = m.toNormalized(e.centroid.x, e.centroid.y)
                val (px, py) = m.toNormalized(e.centroid.x - e.pan.x, e.centroid.y - e.pan.y)
                moving = t.copy(
                    size = (t.size * e.zoom).coerceIn(Markup.MIN_TEXT_SIZE, Markup.MAX_TEXT_SIZE),
                    x = t.x + (x - px),
                    y = t.y + (y - py),
                )
                movedText = true
            }
            CanvasEvent.Cancel -> Unit
            // A pinch on a label ends with no Up: record the new size and place.
            CanvasEvent.End -> {
                val t = moving ?: return false
                moving = null
                if (movedText) record(t)
            }
            is CanvasEvent.Up -> {
                val t = moving
                moving = null
                when {
                    draft != null -> finishDraft()
                    t != null && movedText -> record(t)
                    t != null -> openDraft(t, isNew = false)
                    !e.pastSlop -> {
                        val (x, y) = m.toNormalized(e.at.x, e.at.y)
                        openDraft(TextMark(nextId(), "", x, y, Markup.DEFAULT_TEXT_SIZE, colour, filled, Markup.levelAngle(m.toOutput)), isNew = true)
                    }
                }
            }
        }
        return true
    }

    private fun record(t: TextMark) {
        awaiting = awaiting + t
        push(EditOp.PutText(t))
    }

    private fun openDraft(t: TextMark, isNew: Boolean) {
        draft = t
        draftIsNew = isNew
        colour = t.color
        filled = t.filled
    }

    /** TalkBack's "Add text" (5.15): a label in the middle of what is on screen. */
    fun addCentred(m: MarkMapping, w: Float, h: Float) {
        finishDraft()
        mode = MarkupMode.TEXT
        val (x, y) = m.toNormalized(w / 2, h / 2)
        openDraft(TextMark(nextId(), "", x, y, Markup.DEFAULT_TEXT_SIZE, colour, filled, Markup.levelAngle(m.toOutput)), isNew = true)
    }

    /** Moves the label being typed by ([dx], [dy]) screen pixels (TalkBack), whatever way the photo is turned. */
    fun nudge(m: MarkMapping, dx: Float, dy: Float) {
        val t = draft ?: return
        val (sx, sy) = m.toScreen(t.x, t.y)
        val (x, y) = m.toNormalized(sx + dx, sy + dy)
        draft = t.copy(x = x, y = y)
    }

    fun typed(text: String) {
        draft = draft?.copy(text = text)
    }

    fun pickColour(argb: Int) {
        colour = argb
        draft = draft?.copy(color = argb)
    }

    fun toggleFilled() {
        filled = !filled
        draft = draft?.copy(filled = filled)
    }

    /** Done: records the label (an emptied label that existed is removed). */
    fun finishDraft() {
        val t = draft ?: return
        draft = null
        when {
            t.text.isNotBlank() -> record(t)
            !draftIsNew -> push(EditOp.Erase(listOf(t.id)))
        }
    }

    /** Leaving the tool or saving: nothing half-made stays behind. */
    fun settle() {
        finishDraft()
        moving = null
        live.clear(); livePressure.clear()
        liveVersion++
    }

    private fun halfSize(t: TextMark, m: MarkMapping): Pair<Float, Float> {
        val (w, h) = TextLabels.size(t, t.size * m.shortSide)
        return w / 2 to h / 2
    }

    /**
     * A label as a bitmap near its on-screen size and the font size it was drawn at, cached by look and 10% size steps
     * so dragging reuses it and a pinch redraws it only every step (typing redraws only the label that changed).
     */
    fun label(t: TextMark, fontPx: Float): Pair<ImageBitmap, Float>? {
        val step = (ln(fontPx.coerceAtLeast(1f)) / ln(LABEL_STEP)).roundToInt()
        val key = LabelKey(t.text, t.color, t.filled, step)
        labels[key]?.let { return it }
        val (bmp, drawnPx) = TextLabels.bitmap(t, LABEL_STEP.pow(step), MAX_OVERLAY_PIXELS) ?: return null
        if (labels.size >= LABEL_CACHE) labels.remove(labels.keys.first())
        return (bmp.asImageBitmap() to drawnPx).also { labels[key] = it }
    }

    private data class LabelKey(val text: String, val color: Int, val filled: Boolean, val step: Int)

    /** Live points for drawing, in screen pixels. */
    fun liveLine(m: MarkMapping): List<Offset> {
        val out = ArrayList<Offset>(live.size / 2)
        for (i in 0 until live.size / 2) {
            val (x, y) = m.toScreen(live[2 * i], live[2 * i + 1])
            out += Offset(x, y)
        }
        return out
    }

    fun livePressureAt(i: Int): Float = livePressure.getOrElse(i) { 1f }

    val liveTool: InkTool? get() = if (live.isEmpty()) null else mode.ink

    companion object {
        const val MIN_WIDTH = 2
        const val MAX_WIDTH = 40
        const val DEFAULT_WIDTH = 8
        private const val MIN_STEP_PX = 1.5f
        private const val SIMPLIFY_SCREEN_PX = 0.6f
        private const val ERASER_SCREEN_PX = 36f
        private const val TEXT_SLOP_SCREEN_PX = 12f
        private const val STYLUS_MIN = 0.25f
        private const val STYLUS_SPAN = 1.25f
        private const val MAX_OVERLAY_PIXELS = 1_500_000
        private const val LABEL_CACHE = 6
        private const val LABEL_STEP = 1.1f
    }
}

/** Draws what Markup keeps out of the preview: the line under the finger, marks waiting for the preview, live labels. */
internal fun DrawScope.drawMarkupOverlay(c: MarkupController, m: MarkMapping) {
    c.liveVersion // read so the overlay redraws as the line grows
    val live = c.hidden
    for (mark in c.awaiting) if (mark.id !in live) drawMark(c, mark, m)
    c.liveTool?.let { tool -> drawLiveLine(c, tool, m) }
    c.moving?.let { drawLabel(c, it, m, alpha = 1f) }
    c.draft?.let { t ->
        if (t.text.isBlank()) drawLabel(c, t.copy(text = EditorCopy.TYPE_SOMETHING), m, alpha = PLACEHOLDER_ALPHA) else drawLabel(c, t, m, alpha = 1f)
    }
}

private fun DrawScope.drawMark(c: MarkupController, mark: Mark, m: MarkMapping) {
    when (mark) {
        is Stroke -> {
            val pts = (0 until mark.pointCount).map { i -> m.toScreen(mark.points[2 * i], mark.points[2 * i + 1]).let { (x, y) -> Offset(x, y) } }
            drawInk(pts, mark.tool, Color(mark.color), mark.width * m.shortSide * m.screenPerOriented) { i -> mark.pressure?.get(i) ?: 1f }
        }
        is TextMark -> drawLabel(c, mark, m, alpha = 1f)
    }
}

private fun DrawScope.drawLiveLine(c: MarkupController, tool: InkTool, m: MarkMapping) {
    val pts = c.liveLine(m)
    drawInk(pts, tool, Color(c.colour), c.width * Markup.UNIT * m.shortSide * m.screenPerOriented, c::livePressureAt)
}

/** Ink the same shape the renderer makes: pen round and opaque, highlighter flat-ended at 40% in one coat. */
private fun DrawScope.drawInk(pts: List<Offset>, tool: InkTool, colour: Color, width: Float, pressure: (Int) -> Float) {
    if (pts.isEmpty()) return
    val w = width.coerceAtLeast(1f)
    if (tool == InkTool.HIGHLIGHTER || pts.size == 1) {
        val alpha = if (tool == InkTool.HIGHLIGHTER) Markup.HIGHLIGHTER_ALPHA else 1f
        if (pts.size == 1) {
            drawCircle(colour.copy(alpha = alpha), w / 2, pts[0])
            return
        }
        val path = Path().apply {
            moveTo(pts[0].x, pts[0].y)
            for (p in pts.drop(1)) lineTo(p.x, p.y)
        }
        drawPath(path, colour.copy(alpha = alpha), style = StrokeStyle(w, cap = StrokeCap.Butt, join = StrokeJoin.Round))
        return
    }
    for (i in 0 until pts.size - 1) {
        val pw = w * (pressure(i) + pressure(i + 1)) / 2
        drawLine(colour, pts[i], pts[i + 1], pw, StrokeCap.Round)
    }
}

private fun DrawScope.drawLabel(c: MarkupController, t: TextMark, m: MarkMapping, alpha: Float) {
    val fontPx = t.size * m.shortSide * m.screenPerOriented
    val (img, drawnPx) = c.label(t, fontPx) ?: return
    val (cx, cy) = m.toScreen(t.x, t.y)
    val centre = Offset(cx, cy)
    val lin = Markup.labelLinear(m.toOutput, t.angle, 1.0)
    val deg = Math.toDegrees(atan2(lin.d, lin.a)).toFloat()
    val k = fontPx / drawnPx
    rotate(deg, pivot = centre) {
        scale(k, k, pivot = centre) {
            drawImage(img, Offset(cx - img.width / 2f, cy - img.height / 2f), alpha = alpha)
        }
    }
}

private const val PLACEHOLDER_ALPHA = 0.5f

/** TalkBack actions on the canvas in Markup: add a centred label, then move it (5.15). */
internal fun markupActions(c: MarkupController, mapping: () -> Triple<MarkMapping, Float, Float>?): List<CustomAccessibilityAction> {
    val add = CustomAccessibilityAction(EditorCopy.ADD_TEXT) { mapping()?.let { (m, w, h) -> c.addCentred(m, w, h) } != null }
    if (c.draft == null) return listOf(add)
    fun nudge(label: String, dx: Float, dy: Float) = CustomAccessibilityAction(label) {
        mapping()?.let { (m, w, h) -> c.nudge(m, dx * w, dy * h) } != null
    }
    return listOf(
        add,
        nudge(EditorCopy.MOVE_LEFT, -NUDGE, 0f), nudge(EditorCopy.MOVE_RIGHT, NUDGE, 0f),
        nudge(EditorCopy.MOVE_UP, 0f, -NUDGE), nudge(EditorCopy.MOVE_DOWN, 0f, NUDGE),
    )
}

private const val NUDGE = 0.05f

/**
 * Markup controls (5.15): seven colour dots, then the width slider (thin to thick) or, for Text, the background
 * toggle, then the four modes. While a label is being typed the bottom row is the text field and Done.
 */
@Composable
internal fun MarkupControls(c: MarkupController, enabled: Boolean, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    Column(modifier.controlsWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        ColourDots(c.colour, onPick = c::pickColour, enabled = enabled && c.mode != MarkupMode.ERASER)
        AnimatedContent(
            targetState = c.draft != null,
            transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effects()) },
            label = "markupRow",
        ) { typing ->
            if (typing) {
                DraftRow(c, enabled)
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (c.mode == MarkupMode.TEXT) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.m), horizontalArrangement = Arrangement.Center) {
                            EditorChip(
                                EditorCopy.BACKGROUND,
                                selected = c.filled,
                                role = Role.Switch,
                                leadingIcon = if (c.filled && !LocalUiStyle.current.isDot) Icons.Filled.FormatColorFill else Icons.Outlined.FormatColorFill,
                                enabled = enabled,
                                onClick = c::toggleFilled,
                            )
                        }
                    } else {
                        WidthRow(c, enabled = enabled && c.mode != MarkupMode.ERASER)
                    }
                    ChipRow {
                        for (mode in MarkupMode.entries) {
                            EditorChip(
                                mode.label,
                                selected = c.mode == mode,
                                leadingIcon = when (mode) {
                                    MarkupMode.PEN -> Icons.Outlined.Draw
                                    MarkupMode.HIGHLIGHTER -> Icons.Outlined.BorderColor
                                    MarkupMode.TEXT -> Icons.Outlined.TextFields
                                    MarkupMode.ERASER -> EraserIcon
                                },
                                enabled = enabled,
                                onClick = { c.mode = mode },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ColourDots(selected: Int, onPick: (Int) -> Unit, enabled: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val motion = LocalMotion.current
    val fade by animateFloatAsState(if (enabled) 1f else DISABLED, motion.effects(), label = "dots")
    // Seven 48 dp targets (design 8) fit a 360 dp phone; a narrower window scrolls the row instead of shrinking them.
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .alpha(fade)
            .selectableGroup()
            .semantics { contentDescription = EditorCopy.COLOURS }
            .padding(horizontal = Spacing.s),
        horizontalArrangement = Arrangement.Center,
    ) {
        for (ink in EditorCopy.inkColours) {
            val on = ink.argb == selected
            val ring by animateColorAsState(if (on) scheme.primary else Color.Transparent, motion.effects(), label = "dotRing")
            val grow by animateFloatAsState(if (on) 1f else DOT_REST, motion.spatialFast(), label = "dotSize")
            Box(
                Modifier
                    .size(Spacing.touchTarget)
                    .selectable(selected = on, enabled = enabled, role = Role.RadioButton, onClick = { onPick(ink.argb) })
                    .semantics { contentDescription = ink.name },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(EditorMetrics.colourDot + EditorMetrics.colourRing * 4)
                        .border(EditorMetrics.colourRing, ring, CircleShape)
                        .padding(EditorMetrics.colourRing * 2),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(EditorMetrics.colourDot * grow)
                            .background(Color(ink.argb), CircleShape)
                            // A hairline so black on black and white on white still read as dots.
                            .border(EditorMetrics.colourRing / 2, scheme.outlineVariant, CircleShape),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WidthRow(c: MarkupController, enabled: Boolean) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.m), verticalAlignment = Alignment.CenterVertically) {
        Text(dotCase(EditorCopy.THIN), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val slider = remember { SliderState(c.width.toFloat(), 0, MarkupController.MIN_WIDTH.toFloat()..MarkupController.MAX_WIDTH.toFloat()) }
        LaunchedEffect(c.width) { if (!slider.isDragging) slider.value = c.width.toFloat() }
        Slider(
            state = slider,
            onValueChange = {
                slider.value = it
                c.width = it.roundToInt()
            },
            enabled = enabled,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = Spacing.sm)
                .semantics {
                    contentDescription = EditorCopy.WIDTH
                    stateDescription = c.width.toString()
                },
        )
        Text(dotCase(EditorCopy.THICK), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DraftRow(c: MarkupController, enabled: Boolean) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Spacing.m, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        OutlinedTextField(
            value = c.draft?.text.orEmpty(),
            onValueChange = c::typed,
            placeholder = { Text(EditorCopy.TYPE_SOMETHING) },
            maxLines = 3,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { c.finishDraft() }),
            modifier = Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = EditorCopy.TEXT_LABEL },
        )
        if (LocalUiStyle.current.isDot) {
            // Dot: the on state is the inverted circle, the icon stays Outlined (DESIGN-DOT 3.4).
            OutlinedIconToggleButton(checked = c.filled, onCheckedChange = { c.toggleFilled() }, enabled = enabled) {
                Icon(Icons.Outlined.FormatColorFill, contentDescription = EditorCopy.BACKGROUND)
            }
        } else {
            IconToggleButton(checked = c.filled, onCheckedChange = { c.toggleFilled() }, enabled = enabled) {
                Icon(if (c.filled) Icons.Filled.FormatColorFill else Icons.Outlined.FormatColorFill, contentDescription = EditorCopy.BACKGROUND)
            }
        }
        Button(onClick = c::finishDraft, enabled = enabled) { Text(dotCase(EditorCopy.DONE)) }
    }
}

private const val DISABLED = 0.38f
private const val DOT_REST = 0.82f

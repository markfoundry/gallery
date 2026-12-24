package com.markfoundry.gallery.ui.components.dot

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Constraints
import com.markfoundry.gallery.ui.theme.LocalMotion
import kotlin.math.ceil

/** Steps and time of a counter character swap (DESIGN-DOT 7.2, D2). */
const val COUNTER_STEPS = 5
const val COUNTER_MS = 120

/**
 * How many columns of the new glyph show at [progress] of a swap: 0 to [DotFont.COLUMNS], left to right, in
 * [COUNTER_STEPS] steps (the stepped easing already quantises the progress; this keeps whole columns).
 */
fun counterColumns(progress: Float): Int = ceil(progress.coerceIn(0f, 1f) * DotFont.COLUMNS).toInt()

/** Steps and time of a scroller bubble character roll (D6): one step per dot row. */
const val ROLL_STEPS = DotFont.ROWS
const val ROLL_MS = 84

/** How many dot rows a rolling glyph has moved at [progress]: 0 to [DotFont.ROWS]. */
fun rollRows(progress: Float): Int = ceil(progress.coerceIn(0f, 1f) * DotFont.ROWS).toInt()

/** [old] and [new] padded on the left to one length, so digits stay aligned from the right as a count grows. */
fun counterPair(old: String, new: String): Pair<String, String> {
    val n = maxOf(old.length, new.length)
    return old.padStart(n) to new.padStart(n)
}

/** The strings a counter is between: [from] while the swap runs, [to] when it rests. */
@Stable
private class CounterState(initial: String) {
    var from by mutableStateOf(initial)
    var to by mutableStateOf(initial)
    val progress = Animatable(1f)
    /** Padded once per change, so drawing allocates nothing. */
    val pair by derivedStateOf { counterPair(from, to) }
}

/** The unlit cell behind every character when ghost dots are on. */
private val EmptyCell: DotLayout by lazy { DotFont.layout(" ") }

/**
 * Dot digits for a value that changes in place (DESIGN-DOT 4 and 7.2, D2): the selection count, the Cleanup total, a
 * result count, a countdown. A changed character is replaced column by column, left to right, in five steps over
 * 120 ms; unchanged ones do not move; a newer value retargets from what is on screen. Reduced motion swaps at once.
 * Falls back to mono text like [DotText]. TalkBack hears [spoken] (a polite live region when [live]).
 */
@Composable
fun DotCounter(
    value: String,
    pitch: DotPitch,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    spoken: String = value,
    live: Boolean = false,
    ghost: Boolean = false,
    fallback: TextStyle = MaterialTheme.typography.titleLarge,
) = DotSwapText(value, pitch, modifier, color, spoken, live, ghost, fallback, roll = 0)

/**
 * [DotCounter]'s engine. [roll] 0 swaps changed characters column by column (D2); +1 rolls them up by dot rows, the
 * new one entering from below, and -1 rolls them down (D6, the scroller bubble). A roll that is overtaken by a newer
 * value snaps to it, so the bubble always shows the true month.
 */
@Composable
internal fun DotSwapText(
    value: String,
    pitch: DotPitch,
    modifier: Modifier,
    color: Color,
    spoken: String,
    live: Boolean,
    ghost: Boolean,
    fallback: TextStyle,
    roll: Int,
) {
    val ink = color.takeOrElse { LocalContentColor.current }
    val shown = value.uppercase()
    val semantics = Modifier.clearAndSetSemantics {
        contentDescription = spoken
        if (live) liveRegion = LiveRegionMode.Polite
    }
    if (!dotsReadable() || shown.length > DotType.MAX_CHARS || !DotFont.supports(shown.replace(" ", "0"))) {
        Text(shown, modifier.then(semantics), color = ink, style = fallback.copy(fontFamily = FontFamily.Monospace), maxLines = 1)
        return
    }
    val motion = LocalMotion.current
    val state = remember { CounterState(shown) }
    val latestRoll by rememberUpdatedState(roll)
    LaunchedEffect(shown) {
        if (shown == state.to) return@LaunchedEffect
        val rolling = latestRoll != 0
        // Retarget: the swap starts from what is fully on screen now; an overtaken roll snaps to the newest value.
        val overtaken = rolling && state.progress.value < 1f
        state.from = if (state.progress.value >= 0.5f) state.to else state.from
        state.to = shown
        if (motion.reduced || overtaken) {
            state.progress.snapTo(1f)
        } else {
            state.progress.snapTo(0f)
            state.progress.animateTo(1f, if (rolling) motion.ratchet(ROLL_STEPS, ROLL_MS) else motion.ratchet(COUNTER_STEPS, COUNTER_MS))
        }
        state.from = shown
    }
    val ink2 = remember { DotInk() }
    val ghostInk = remember { DotInk() }
    Spacer(
        modifier
            .then(semantics)
            .layout { measurable, constraints ->
                val chars = maxOf(state.from.length, state.to.length)
                val p = pitch.px(this)
                val w = ceil(DotFont.widthPitches(chars) * p).toInt().coerceAtMost(if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE)
                val h = ceil(DotFont.ROWS * p).toInt()
                val placeable = measurable.measure(Constraints.fixed(w, h))
                layout(w, h) { placeable.place(0, 0) }
            }
            .drawBehind {
                val (old, new) = state.pair
                val rolling = latestRoll != 0
                val k = if (rolling) rollRows(state.progress.value) else counterColumns(state.progress.value)
                val done = if (rolling) DotFont.ROWS else DotFont.COLUMNS
                val p = DotFont.ROWS.let { size.height / it }
                drawIntoCanvas { canvas ->
                    val c = canvas.nativeCanvas
                    c.save()
                    c.scale(p, p)
                    for (i in new.indices) {
                        val a = old[i]
                        val b = new[i]
                        c.save()
                        c.translate((i * DotFont.ADVANCE).toFloat(), 0f)
                        if (ghost && p >= DotType.ghostMin.px(this@drawBehind)) {
                            c.drawPoints(EmptyCell.ghost, 0, EmptyCell.ghost.size, ghostInk.paint(ink, GHOST_ALPHA))
                        }
                        if (a == b || k >= done) {
                            val g = DotFont.glyph(b)
                            c.drawPoints(g.points, 0, g.points.size, ink2.paint(ink))
                        } else if (rolling) {
                            // Old glyph moves k rows out, the new one follows it in; the cell clips both.
                            val shift = (if (latestRoll > 0) -k else k).toFloat()
                            val follow = if (latestRoll > 0) DotFont.ROWS.toFloat() else -DotFont.ROWS.toFloat()
                            c.clipRect(0f, 0f, DotFont.COLUMNS.toFloat(), DotFont.ROWS.toFloat())
                            c.translate(0f, shift)
                            val gOld = DotFont.glyph(a)
                            c.drawPoints(gOld.points, 0, gOld.points.size, ink2.paint(ink))
                            c.translate(0f, follow)
                            val gNew = DotFont.glyph(b)
                            c.drawPoints(gNew.points, 0, gNew.points.size, ink2.paint(ink))
                        } else {
                            val gNew = DotFont.glyph(b)
                            val gOld = DotFont.glyph(a)
                            val newEnd = if (k == 0) 0 else gNew.columnEnds[k - 1]
                            val oldStart = if (k == 0) 0 else gOld.columnEnds[k - 1]
                            c.drawPoints(gNew.points, 0, newEnd * 2, ink2.paint(ink))
                            c.drawPoints(gOld.points, oldStart * 2, (gOld.count - oldStart) * 2, ink2.paint(ink))
                        }
                        c.restore()
                    }
                    c.restore()
                }
            },
    )
}

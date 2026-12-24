package com.markfoundry.gallery.ui.components.dot

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateValue
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.ui.theme.DotCorners
import com.markfoundry.gallery.ui.theme.LocalMotion
import kotlin.math.floor
import kotlin.math.min

/** Sizes of the dot parts (DESIGN-DOT 3.3 and 4). */
object DotSizes {
    /** Dotted dividers: 2 dp dots every 7 dp. */
    val dividerDot = 2.dp
    val dividerPitch = 7.dp
    /** Dotted outlines (`dottedBorder`): a 1.5 dp stroke, a dot every 5 dp. */
    val dottedStroke = 1.5.dp
    val dottedGap = 5.dp
    /** Outlined containers (`dotOutline`). */
    val outline = 1.dp
    /** The live signal dot before today's header, a running scan, a playing Motion chip. */
    val signal = 7.dp
    /** The empty-state field's cell. */
    val fieldCell = 14.dp
    val loader = 34.dp
    /** Largest progress dot; rows shrink them to fit. */
    val progressDot = 7.dp
}

/** An outlined Dot container's shape: 28 dp corners (DESIGN-DOT 3.3). */
val DotContainerShape: Shape = RoundedCornerShape(DotCorners.large)

/**
 * A row of dots instead of a rule (DESIGN-DOT 4): 2 dp dots on a 7 dp pitch filling the width, one draw call. Rows
 * inside an outlined group are split by it; date headers end in it.
 */
@Composable
fun DotDivider(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.outline) {
    Spacer(
        modifier
            .fillMaxWidth()
            .height(DotSizes.dividerDot)
            .drawWithCache {
                val pitch = DotSizes.dividerPitch.toPx()
                val r = DotSizes.dividerDot.toPx()
                val n = floor((size.width - r) / pitch).toInt().coerceAtLeast(0) + 1
                val points = FloatArray(n * 2) { i -> if (i % 2 == 0) r / 2 + (i / 2) * pitch else size.height / 2 }
                val ink = DotInk(r)
                onDrawBehind { drawIntoCanvas { it.nativeCanvas.drawPoints(points, ink.paint(color)) } }
            },
    )
}

/**
 * A dotted outline (DESIGN-DOT 3.3): round dots, not dashes, along [shape]. A dotted line means "this could be" (an
 * unselected check ring, an overlay chip, an empty slot, a drop target); a solid one means "this is a thing".
 */
fun Modifier.dottedBorder(color: Color, shape: Shape, width: Dp = DotSizes.dottedStroke, gap: Dp = DotSizes.dottedGap): Modifier =
    drawWithCache {
        val w = width.toPx()
        val inner = Size((size.width - w).coerceAtLeast(0f), (size.height - w).coerceAtLeast(0f))
        val path = Path().apply { addOutline(shape.createOutline(inner, layoutDirection, this@drawWithCache)) }
        val stroke = Stroke(w, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.01f, gap.toPx()), 0f))
        onDrawWithContent {
            drawContent()
            translate(w / 2, w / 2) { drawPath(path, color, style = stroke) }
        }
    }

/** The Dot form of a card or group (DESIGN-DOT 4): no fill, a 1 dp `outlineVariant` outline, 28 dp corners. */
@Composable
fun Modifier.dotOutline(shape: Shape = DotContainerShape, color: Color = MaterialTheme.colorScheme.outlineVariant): Modifier =
    border(DotSizes.outline, color, shape)

/** Lit dots of a determinate [DotProgress] at [progress] of [dots] (DESIGN-DOT 7.2, D3: no tween, it moves one dot at a time). */
fun progressLit(progress: Float, dots: Int): Int = floor(progress.coerceIn(0f, 1f) * dots).toInt().coerceIn(0, dots)

/** The first dot of the 3-dot window of an indeterminate row at [step] (it sweeps in and out of the row). */
fun sweepStart(step: Int, dots: Int): Int = (step % (dots + SWEEP)) - SWEEP + 1

private const val SWEEP = 3
private const val STEP_MS = 90

/**
 * A row of dots for progress (DESIGN-DOT 4, D3), in place of Material's linear and wavy indicators. Determinate
 * ([progress] read while drawing): [lit] dots (`onSurface`), the [head] dot signal red, the [rest] `outlineVariant`.
 * Indeterminate ([progress] null): a 3-dot window sweeps the row one step per 90 ms; reduced motion shows a static
 * half-lit row. Dots shrink to fit the width. The colours can be fixed for the always-black viewer.
 */
@Composable
fun DotProgress(
    progress: (() -> Float)?,
    modifier: Modifier = Modifier,
    dots: Int = 22,
    label: String? = null,
    lit: Color = MaterialTheme.colorScheme.onSurface,
    rest: Color = MaterialTheme.colorScheme.outlineVariant,
    head: Color = MaterialTheme.colorScheme.error,
) {
    val reduced = LocalMotion.current.reduced
    val step: State<Int> = if (progress == null && !reduced) {
        rememberInfiniteTransition(label = "dotSweep").animateValue(
            0, dots + SWEEP, Int.VectorConverter,
            infiniteRepeatable(tween((dots + SWEEP) * STEP_MS, easing = LinearEasing)), label = "sweep",
        )
    } else {
        remember { mutableStateOf(0) }
    }
    Spacer(
        modifier
            .fillMaxWidth()
            .height(DotSizes.progressDot)
            .semantics {
                if (progress != null) progressBarRangeInfo = ProgressBarRangeInfo(progress().coerceIn(0f, 1f), 0f..1f)
                if (label != null) contentDescription = label
            }
            .drawWithCache {
                val pitch = size.width / dots
                val d = min(DotSizes.progressDot.toPx(), pitch * 0.6f)
                val points = FloatArray(dots * 2) { i -> if (i % 2 == 0) pitch * (i / 2) + pitch / 2 else size.height / 2 }
                val ink = DotInk(d)
                onDrawBehind {
                    drawIntoCanvas { canvas ->
                        val c = canvas.nativeCanvas
                        if (progress != null) {
                            val n = progressLit(progress(), dots)
                            if (n > 1) c.drawPoints(points, 0, (n - 1) * 2, ink.paint(lit))
                            if (n > 0) c.drawPoints(points, (n - 1) * 2, 2, ink.paint(head))
                            if (n < dots) c.drawPoints(points, n * 2, (dots - n) * 2, ink.paint(rest))
                        } else {
                            c.drawPoints(points, 0, points.size, ink.paint(rest))
                            if (reduced) {
                                c.drawPoints(points, 0, dots, ink.paint(lit))
                            } else {
                                val start = sweepStart(step.value, dots)
                                val from = start.coerceAtLeast(0)
                                val to = (start + SWEEP).coerceAtMost(dots)
                                if (to > from) c.drawPoints(points, from * 2, (to - from) * 2, ink.paint(lit))
                            }
                        }
                    }
                }
            },
    )
}

/** The order a lit dot chases around a 3 x 3 loader (DESIGN-DOT 4): the perimeter, clockwise from the top left. */
val LOADER_ORDER = intArrayOf(0, 1, 2, 5, 8, 7, 6, 3)

/**
 * The indeterminate loader of the Dot style (DESIGN-DOT 4, D3): 3 x 3 dots, one lit dot chasing the perimeter with a
 * dim tail, a step every 90 ms. Reduced motion: still. It runs only while composed (the frame clock stops with the app).
 */
@Composable
fun DotLoader(modifier: Modifier = Modifier, size: Dp = DotSizes.loader, label: String = "Working") {
    val scheme = MaterialTheme.colorScheme
    val reduced = LocalMotion.current.reduced
    val step: State<Int> = if (!reduced) {
        rememberInfiniteTransition(label = "dotLoader").animateValue(
            0, LOADER_ORDER.size, Int.VectorConverter,
            infiniteRepeatable(tween(LOADER_ORDER.size * STEP_MS, easing = LinearEasing)), label = "chase",
        )
    } else {
        remember { mutableStateOf(0) }
    }
    val base = scheme.outlineVariant
    val dim = scheme.outline
    val lit = scheme.onSurface
    Spacer(
        modifier
            .size(size)
            .semantics { contentDescription = label }
            .drawWithCache {
                val cell = this.size.width / 3
                val d = cell * 0.62f
                val points = FloatArray(18) { i -> if (i % 2 == 0) (i / 2 % 3) * cell + cell / 2 else (i / 2 / 3) * cell + cell / 2 }
                val ink = DotInk(d)
                onDrawBehind {
                    drawIntoCanvas { canvas ->
                        val c = canvas.nativeCanvas
                        c.drawPoints(points, ink.paint(base))
                        c.drawPoints(points, 8, 2, ink.paint(dim))
                        val k = step.value % LOADER_ORDER.size
                        val tail = LOADER_ORDER[(k + LOADER_ORDER.size - 1) % LOADER_ORDER.size]
                        c.drawPoints(points, tail * 2, 2, ink.paint(dim))
                        c.drawPoints(points, LOADER_ORDER[k] * 2, 2, ink.paint(lit))
                    }
                }
            },
    )
}

/** Unlit field dots: 16% of the ink (DESIGN-DOT 4). */
private const val FIELD_GHOST = 0.16f
private const val TWINKLE_MS = 600

/** The cell that twinkles at [step] of the fixed 81-step sequence (D8): a stride coprime to 81 visits every cell once. */
fun twinkleCell(step: Int): Int = (step % FIELD_CELLS) * TWINKLE_STRIDE % FIELD_CELLS

private const val FIELD_CELLS = DotPictograms.SIZE * DotPictograms.SIZE
private const val TWINKLE_STRIDE = 29

/**
 * The empty-state illustration (DESIGN-DOT 4): a 9 x 9 dot grid with [pictogram]'s dots lit and the rest at 16%.
 * On first show the dots light along the diagonal (D1, 240 ms; reduced: a 100 ms fade); while it rests one unlit dot
 * twinkles every 600 ms (D8; reduced: still). Decorative: the empty state's title says what it is.
 */
@Composable
fun DotField(pictogram: String, modifier: Modifier = Modifier, cell: Dp = DotSizes.fieldCell, idle: Boolean = true) {
    val layout = DotPictograms.layout(pictogram) ?: return
    val motion = LocalMotion.current
    val ink = MaterialTheme.colorScheme.onSurface
    val reveal = remember(pictogram) { Animatable(0f) }
    LaunchedEffect(pictogram) { reveal.animateTo(1f, motion.tweenOrFade(RIPPLE_MS, easing = LinearEasing)) }
    val twinkle: State<Int> = if (idle && !motion.reduced) {
        rememberInfiniteTransition(label = "twinkle").animateValue(
            0, FIELD_CELLS, Int.VectorConverter, infiniteRepeatable(tween(FIELD_CELLS * TWINKLE_MS, easing = LinearEasing)), label = "cell",
        )
    } else {
        remember { mutableStateOf(-1) }
    }
    val paint = remember { DotInk() }
    val unlit = remember(layout) { BooleanArray(FIELD_CELLS) { true }.also { u -> for (i in 0 until layout.count) u[layout.cells[i * 2 + 1] * DotPictograms.SIZE + layout.cells[i * 2]] = false } }
    Spacer(
        modifier
            .size(cell * DotPictograms.SIZE)
            .drawBehind {
                val p = size.width / DotPictograms.SIZE
                val r = reveal.value
                // Reduced motion fades the whole field in instead of rippling (tweenOrFade is then 100 ms).
                val alpha = if (motion.reduced) r else 1f
                val shown = if (motion.reduced) layout.count else layout.revealed(r)
                drawIntoCanvas { canvas ->
                    val c = canvas.nativeCanvas
                    c.save()
                    c.scale(p, p)
                    c.drawPoints(layout.ghost, 0, layout.ghost.size, paint.paint(ink, FIELD_GHOST * alpha))
                    c.drawPoints(layout.lit, 0, shown * 2, paint.paint(ink, alpha))
                    val t = twinkle.value
                    if (t >= 0 && r >= 1f) {
                        val cellIndex = twinkleCell(t)
                        if (unlit[cellIndex]) {
                            c.drawPoint(cellIndex % DotPictograms.SIZE + 0.5f, cellIndex / DotPictograms.SIZE + 0.5f, paint.paint(ink, TWINKLE_ALPHA))
                        }
                    }
                    c.restore()
                }
            },
    )
}

private const val TWINKLE_ALPHA = 0.55f
internal const val RIPPLE_MS = 240

/** A signal dot (7 dp, the error red): today's header, a running scan, a playing Motion Photo. */
@Composable
fun SignalDot(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.error) {
    Spacer(modifier.size(DotSizes.signal).drawBehind { drawCircle(color, size.minDimension / 2, Offset(size.width / 2, size.height / 2)) })
}

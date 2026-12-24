package com.markfoundry.gallery.ui.components.dot

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.ui.components.drawGlyph
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/** 7.D4: the photo steps in over the first 50 ms (2 steps), then the check fills over 45 ms (3 steps). */
const val DOT_PICK_MS = 95
private const val INSET_MS = 50
private const val INSET_STEPS = 2
private const val CHECK_STEPS = 3

private val DotPick: FiniteAnimationSpec<Float> = tween(DOT_PICK_MS, easing = LinearEasing)
private val DotPickReduced: FiniteAnimationSpec<Float> = snap()

/** The one selection progress a Dot tile animates; both phases are read from it while drawing. Reduced: instant. */
fun dotPickSpec(reduced: Boolean): FiniteAnimationSpec<Float> = if (reduced) DotPickReduced else DotPick

/** The photo's inset at selection progress [p], as a share of [DotTileSizes.inset]: 0, 1/2 or 1. */
fun dotInsetStep(p: Float): Float = ceil((p * DOT_PICK_MS / INSET_MS).coerceIn(0f, 1f) * INSET_STEPS) / INSET_STEPS

/** The check at [p]: 0 none, 1 a diagonal of three dots, 2 the 3 x 3 cluster, 3 the solid circle with its tick. */
fun dotCheckStep(p: Float): Int = ceil(((p * DOT_PICK_MS - INSET_MS) / (DOT_PICK_MS - INSET_MS)).coerceIn(0f, 1f) * CHECK_STEPS).toInt()

/** Tile selection sizes (DESIGN-DOT 5, "Tile selection"). */
internal object DotTileSizes {
    val inset: Dp = 9.dp
    val frame: Dp = 2.dp
    val check: Dp = 20.dp
    val checkInset: Dp = 6.dp
    val tick: Dp = 14.dp
    val openRing: Dp = 18.dp
    val ringDot: Dp = 2.dp
}

private const val RING_DOTS = 12
private const val CLUSTER_PITCH = 0.3f
private const val CLUSTER_DOT = 0.11f
private val RingShade = Color.Black.copy(alpha = 0.25f)

/** The dotted open ring's dots on a unit circle, scaled to the ring when drawn (no allocation per frame). */
private val RingUnit: List<Offset> = List(RING_DOTS) { i ->
    val a = 2 * PI * i / RING_DOTS
    Offset(cos(a).toFloat(), sin(a).toFloat())
}

/** A selected Dot tile does not scale: the photo steps inward by [DotTileSizes.inset] on each side (7.D4). */
internal fun GraphicsLayerScope.dotTileLayer(picked: Float, press: Float, corner: Dp) {
    val inset = dotInsetStep(picked) * DotTileSizes.inset.toPx() * 2
    scaleX = if (size.width > 0f) (size.width - inset) / size.width * press else press
    scaleY = if (size.height > 0f) (size.height - inset) / size.height * press else press
    shape = if (corner.value == 0f) RectangleShape else RoundedCornerShape(corner)
    clip = true
}

/**
 * The Dot tile selection drawn over the tile (DESIGN-DOT 5): a 2 dp [ink] frame while the photo is inset, a 20 dp
 * check at the top start that fills as a dot cluster and ends as a solid [ink] circle with a [paper] tick, and in
 * selection mode ([checks] > 0) an 18 dp dotted white ring on tiles that are not selected.
 */
internal fun DrawScope.drawDotSelection(picked: Float, checks: Float, ink: Color, paper: Color, tick: Painter) {
    val inset = dotInsetStep(picked) * DotTileSizes.inset.toPx()
    if (inset > 0f) {
        val f = DotTileSizes.frame.toPx()
        drawRect(ink, Offset(f / 2, f / 2), Size(size.width - f, size.height - f), style = Stroke(f))
    }
    if (checks <= 0f && picked <= 0f) return
    val d = DotTileSizes.check.toPx()
    val pad = inset + DotTileSizes.checkInset.toPx()
    val cx = if (layoutDirection == LayoutDirection.Rtl) size.width - pad - d / 2 else pad + d / 2
    val cy = pad + d / 2
    val step = dotCheckStep(picked)
    if (step < CHECK_STEPS && checks > 0f) {
        val r = DotTileSizes.openRing.toPx() / 2
        val dot = DotTileSizes.ringDot.toPx()
        translate(cx, cy) {
            scale(r, Offset.Zero) {
                drawPoints(RingUnit, PointMode.Points, RingShade, strokeWidth = (dot + 2f) / r, cap = StrokeCap.Round, alpha = checks)
                drawPoints(RingUnit, PointMode.Points, Color.White, strokeWidth = dot / r, cap = StrokeCap.Round, alpha = checks)
            }
        }
    }
    when (step) {
        0 -> Unit
        CHECK_STEPS -> {
            drawCircle(ink, d / 2, Offset(cx, cy))
            val g = DotTileSizes.tick.toPx()
            drawGlyph(tick, cx - g / 2, cy - g / 2, g, paper)
        }
        else -> for (row in -1..1) for (col in -1..1) {
            if (step == 1 && row != col) continue
            drawCircle(ink, d * CLUSTER_DOT, Offset(cx + col * d * CLUSTER_PITCH, cy + row * d * CLUSTER_PITCH))
        }
    }
}

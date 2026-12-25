package com.markfoundry.gallery.ui.components.dot

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import androidx.compose.material3.CircularProgressIndicator as M3CircularProgressIndicator
import androidx.compose.material3.CircularWavyProgressIndicator as M3CircularWavyProgressIndicator
import androidx.compose.material3.LinearProgressIndicator as M3LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator as M3LinearWavyProgressIndicator

/*
 * Drop-in Dot forms of Material's progress indicators (DESIGN-DOT 4, D3). Same names, parameters and Material defaults;
 * Standard calls Material with what it was given. Under Dot: a bar is a [DotProgress] row (the head dot signal red),
 * an indeterminate ring is the [DotLoader], a determinate ring is a [DotRing]. Colours the caller gives are used for
 * the lit and unlit dots (the always-black viewer passes its own); otherwise the Dot tokens.
 */

/** Material's determinate LinearProgressIndicator; under Dot a [DotProgress] row. */
@Composable
fun LinearProgressIndicator(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    trackColor: Color = Color.Unspecified,
    strokeCap: StrokeCap = ProgressIndicatorDefaults.LinearStrokeCap,
) {
    if (LocalUiStyle.current.isDot) return DotBar(progress, modifier, color, trackColor)
    M3LinearProgressIndicator(
        progress = progress,
        modifier = modifier,
        color = color.takeOrElse { ProgressIndicatorDefaults.linearColor },
        trackColor = trackColor.takeOrElse { ProgressIndicatorDefaults.linearTrackColor },
        strokeCap = strokeCap,
    )
}

/** Material's indeterminate LinearProgressIndicator; under Dot the sweeping [DotProgress] row. */
@Composable
fun LinearProgressIndicator(
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    trackColor: Color = Color.Unspecified,
    strokeCap: StrokeCap = ProgressIndicatorDefaults.LinearStrokeCap,
) {
    if (LocalUiStyle.current.isDot) return DotBar(null, modifier, color, trackColor)
    M3LinearProgressIndicator(
        modifier = modifier,
        color = color.takeOrElse { ProgressIndicatorDefaults.linearColor },
        trackColor = trackColor.takeOrElse { ProgressIndicatorDefaults.linearTrackColor },
        strokeCap = strokeCap,
    )
}

/** Material's determinate CircularProgressIndicator; under Dot a [DotRing]. */
@Composable
fun CircularProgressIndicator(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    strokeWidth: Dp = ProgressIndicatorDefaults.CircularStrokeWidth,
    trackColor: Color = Color.Unspecified,
    strokeCap: StrokeCap = ProgressIndicatorDefaults.CircularDeterminateStrokeCap,
) {
    if (LocalUiStyle.current.isDot) return DotRing(progress, modifier, lit = color, rest = trackColor)
    M3CircularProgressIndicator(
        progress = progress,
        modifier = modifier,
        color = color.takeOrElse { ProgressIndicatorDefaults.circularColor },
        strokeWidth = strokeWidth,
        trackColor = trackColor.takeOrElse { ProgressIndicatorDefaults.circularDeterminateTrackColor },
        strokeCap = strokeCap,
    )
}

/** Material's indeterminate CircularProgressIndicator; under Dot the [DotLoader] (the caller's size still applies). */
@Composable
fun CircularProgressIndicator(
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    strokeWidth: Dp = ProgressIndicatorDefaults.CircularStrokeWidth,
    trackColor: Color = Color.Unspecified,
    strokeCap: StrokeCap = ProgressIndicatorDefaults.CircularIndeterminateStrokeCap,
) {
    if (LocalUiStyle.current.isDot) return DotLoader(modifier)
    M3CircularProgressIndicator(
        modifier = modifier,
        color = color.takeOrElse { ProgressIndicatorDefaults.circularColor },
        strokeWidth = strokeWidth,
        trackColor = trackColor.takeOrElse { ProgressIndicatorDefaults.circularIndeterminateTrackColor },
        strokeCap = strokeCap,
    )
}

/** Material's determinate LinearWavyProgressIndicator; under Dot a [DotProgress] row (dots do not wave). */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LinearWavyProgressIndicator(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    trackColor: Color = Color.Unspecified,
) {
    if (LocalUiStyle.current.isDot) return DotBar(progress, modifier, color, trackColor)
    M3LinearWavyProgressIndicator(
        progress = progress,
        modifier = modifier,
        color = color.takeOrElse { WavyProgressIndicatorDefaults.indicatorColor },
        trackColor = trackColor.takeOrElse { WavyProgressIndicatorDefaults.trackColor },
    )
}

/** Material's indeterminate LinearWavyProgressIndicator; under Dot the sweeping [DotProgress] row. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LinearWavyProgressIndicator(
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    trackColor: Color = Color.Unspecified,
) {
    if (LocalUiStyle.current.isDot) return DotBar(null, modifier, color, trackColor)
    M3LinearWavyProgressIndicator(
        modifier = modifier,
        color = color.takeOrElse { WavyProgressIndicatorDefaults.indicatorColor },
        trackColor = trackColor.takeOrElse { WavyProgressIndicatorDefaults.trackColor },
    )
}

/** Material's determinate CircularWavyProgressIndicator; under Dot a [DotRing]. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CircularWavyProgressIndicator(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    trackColor: Color = Color.Unspecified,
    stroke: Stroke = WavyProgressIndicatorDefaults.circularIndicatorStroke,
    trackStroke: Stroke = WavyProgressIndicatorDefaults.circularTrackStroke,
    amplitude: (progress: Float) -> Float = WavyProgressIndicatorDefaults.indicatorAmplitude,
) {
    if (LocalUiStyle.current.isDot) return DotRing(progress, modifier, lit = color, rest = trackColor)
    M3CircularWavyProgressIndicator(
        progress = progress,
        modifier = modifier,
        color = color.takeOrElse { WavyProgressIndicatorDefaults.indicatorColor },
        trackColor = trackColor.takeOrElse { WavyProgressIndicatorDefaults.trackColor },
        stroke = stroke,
        trackStroke = trackStroke,
        amplitude = amplitude,
    )
}

@Composable
private fun DotBar(progress: (() -> Float)?, modifier: Modifier, color: Color, trackColor: Color) {
    val s = MaterialTheme.colorScheme
    DotProgress(progress, modifier, lit = color.takeOrElse { s.onSurface }, rest = trackColor.takeOrElse { s.outlineVariant })
}

/** Lit dots of a [DotRing] of [dots] at [progress]: the same floor as a [DotProgress] row. */
fun ringLit(progress: Float, dots: Int): Int = progressLit(progress, dots)

/** Dots in a [DotRing]. */
private const val RING_COUNT = 12

/**
 * A determinate ring of dots (in place of Material's circular indicator under Dot): 12 dots on a circle from
 * the top, clockwise; filled dots [lit] (`onSurface`), the newest one signal red, the rest [rest] (`outlineVariant`).
 * [progress] is read while drawing; nothing moves between dots (D3). TalkBack hears the progress.
 */
@Composable
fun DotRing(progress: () -> Float, modifier: Modifier = Modifier, size: Dp = DotSizes.ring, lit: Color = Color.Unspecified, rest: Color = Color.Unspecified) {
    val s = MaterialTheme.colorScheme
    val on = if (lit.isSpecified) lit else s.onSurface
    val off = if (rest.isSpecified) rest else s.outlineVariant
    val head = s.error
    Spacer(
        modifier
            .size(size)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress().coerceIn(0f, 1f), 0f..1f) }
            .drawWithCache {
                val r = min(this.size.width, this.size.height) / 2
                val d = r * RING_DOT_SHARE
                val ring = r - d / 2
                val points = FloatArray(RING_COUNT * 2) { i ->
                    val a = 2 * PI * (i / 2) / RING_COUNT - PI / 2
                    if (i % 2 == 0) this.size.width / 2 + (ring * cos(a)).toFloat() else this.size.height / 2 + (ring * sin(a)).toFloat()
                }
                val ink = DotInk(d)
                onDrawBehind {
                    drawIntoCanvas { canvas ->
                        val c = canvas.nativeCanvas
                        val n = ringLit(progress(), RING_COUNT)
                        if (n > 1) c.drawPoints(points, 0, (n - 1) * 2, ink.paint(on))
                        if (n > 0) c.drawPoints(points, (n - 1) * 2, 2, ink.paint(head))
                        if (n < RING_COUNT) c.drawPoints(points, n * 2, (RING_COUNT - n) * 2, ink.paint(off))
                    }
                }
            },
    )
}

/** A ring dot's diameter as a share of the ring's radius. */
private const val RING_DOT_SHARE = 0.28f

package com.markfoundry.gallery.ui.tour

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.ui.components.dot.photoShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.TourSizes
import com.markfoundry.gallery.ui.theme.isDot
import kotlinx.coroutines.isActive
import kotlin.math.min

/** The viewer is black in every look; so is the stage the lift and zoom tips play on. Only the card over it follows the theme. */
private val StageBlack = Color.Black
private val OnStage = Color.White

/** The time, in seconds, that a demo is at: a loop that runs only while the demo is on screen and stands still with reduced motion. */
@Composable
private fun rememberClock(loopSeconds: Float, running: Boolean): Animatable<Float, androidx.compose.animation.core.AnimationVector1D> {
    val clock = remember { Animatable(0f) }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        // Leaves with the composition: the loop stops when the stop is no longer on screen (DESIGN 7).
        while (isActive) {
            clock.snapTo(0f)
            clock.animateTo(loopSeconds, tween((loopSeconds * MS).toInt(), easing = LinearEasing))
        }
    }
    return clock
}

/** The stage of the two viewer tips: black, with a quiet imitation of the viewer's bar. Decorative, hidden from TalkBack. */
@Composable
private fun Stage(modifier: Modifier = Modifier, content: @Composable (picture: androidx.compose.ui.unit.Dp) -> Unit) {
    BoxWithConstraints(modifier.fillMaxSize().background(StageBlack).clearAndSetSemantics {}) {
        Row(Modifier.statusBarsPadding().fillMaxWidth().padding(horizontal = Spacing.s), horizontalArrangement = Arrangement.SpaceBetween) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null, tint = OnStage.copy(alpha = BAR_ALPHA), modifier = Modifier.padding(Spacing.sm))
            Icon(Icons.Outlined.MoreVert, contentDescription = null, tint = OnStage.copy(alpha = BAR_ALPHA), modifier = Modifier.padding(Spacing.sm))
        }
        // A 3:4 picture that leaves the lower part for the card.
        val width = min(maxWidth.value * PICTURE_SHARE, min(TourSizes.demoPicture.value, maxHeight.value * PICTURE_HEIGHT_SHARE * 3f / 4f)).dp
        Box(Modifier.align(Alignment.TopCenter).padding(top = maxHeight * TOP_SHARE)) { content(width) }
    }
}

/**
 * Tip 1: press and hold a person, pet or object to lift it out of the photo. It plays on the sample picture, never a photo of
 * the person's, and needs no model. The photo dims to 60%, the subject rises and gets an outline and a sheen, and the viewer's
 * four actions appear. One loop is 7 s and it stops with the stop; with reduced motion it shows the end state, still.
 */
@Composable
internal fun LiftDemo(modifier: Modifier = Modifier) {
    val reduced = LocalMotion.current.reduced
    val clock = rememberClock(LiftTimeline.LOOP, running = !reduced)
    val frame = { if (reduced) LiftTimeline.END else LiftTimeline.at(clock.value) }
    val density = LocalDensity.current
    val rise = with(density) { TourSizes.liftRise.toPx() }
    val ring = with(density) { TourSizes.pressRing.toPx() }
    val stroke = with(density) { TourSizes.ringStroke.toPx() }
    val chipRise = with(density) { Spacing.s.toPx() }
    Stage(modifier) { width ->
        val height = width * PICTURE_ASPECT
        Box(Modifier.size(width, height).clipToBounds().then(Modifier)) {
            Canvas(Modifier.fillMaxSize()) { drawLift(frame(), rise, ring, stroke) }
        }
        Row(
            Modifier.offset(y = height + Spacing.m).size(width, TourSizes.actionChipHeight + Spacing.xs).graphicsLayer {
                val a = frame().actions
                alpha = a
                translationY = (1f - a) * chipRise
            },
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            for (label in TourCopy.LIFT_ACTIONS) {
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = TourSizes.actionChipHeight)
                        .background(OnStage.copy(alpha = CHIP_ALPHA), photoRound()),
                    contentAlignment = Alignment.Center,
                ) { Text(label, style = MaterialTheme.typography.labelMedium, color = OnStage) }
            }
        }
    }
}

@Composable
private fun photoRound(): androidx.compose.ui.graphics.Shape = photoShape(RoundedCornerShape(percent = 50))

private fun DrawScope.drawLift(f: LiftTimeline.Frame, risePx: Float, ringPx: Float, strokePx: Float) {
    with(SamplePicture) {
        drawBackground()
        if (f.dim > 0f) drawRect(Color.Black.copy(alpha = f.dim))
        // The subject lifts: it grows a little and rises a few dp, from the middle of the person.
        withTransform({
            scale(1f + SCALE_UP * f.lift, 1f + SCALE_UP * f.lift, pivot = Offset(size.width * SUBJECT_X, size.height * SUBJECT_Y))
            translate(0f, -risePx * f.lift)
        }) {
            drawSubject()
            if (f.lift > 0f) drawOutline(OnStage.copy(alpha = f.lift), OUTLINE_UNITS)
            f.sheen?.let { drawSheen(x = -SHEEN_SPAN + it * (WIDTH + 2 * SHEEN_SPAN), color = OnStage.copy(alpha = SHEEN_ALPHA)) }
        }
        if (f.ring > 0f) {
            drawCircle(OnStage.copy(alpha = RING_ALPHA), radius = ringPx * f.ring, center = Offset(size.width * SUBJECT_X, size.height * PRESS_Y), style = Stroke(strokePx))
        }
    }
}

/**
 * Tip 2: pinch or double-tap to zoom, swipe down to close. The photo is double-tapped in and out, then dragged down and away
 * (the swipe only while the setting is on). With reduced motion the photo stays and two labels say the same.
 */
@Composable
internal fun ZoomDemo(swipeDownToClose: Boolean, modifier: Modifier = Modifier) {
    val reduced = LocalMotion.current.reduced
    val clock = rememberClock(ZoomTimeline.LOOP, running = !reduced)
    val frame = { if (reduced) ZoomTimeline.STILL else ZoomTimeline.at(clock.value, includeSwipe = swipeDownToClose) }
    val density = LocalDensity.current
    val tapRing = with(density) { TourSizes.tapRing.toPx() }
    val stroke = with(density) { TourSizes.ringStroke.toPx() }
    Stage(modifier) { width ->
        val height = width * PICTURE_ASPECT
        Box(
            Modifier
                .size(width, height)
                .graphicsLayer {
                    val f = frame()
                    val away = f.drag
                    scaleX = f.zoom * (1f - AWAY_SHRINK * away)
                    scaleY = scaleX
                    translationY = away * size.height * AWAY_TRAVEL
                    alpha = 1f - away
                    clip = true
                    shape = RoundedCornerShape(0.dp)
                },
        ) { SamplePictureFull(Modifier.fillMaxSize()) }
        Canvas(Modifier.size(width, height)) {
            val f = frame()
            if (f.tap > 0f) drawCircle(OnStage.copy(alpha = RING_ALPHA * (1f - f.tap)), radius = tapRing * f.tap, center = center, style = Stroke(stroke))
        }
        if (reduced) {
            Row(Modifier.offset(y = height + Spacing.m).size(width, TourSizes.actionChipHeight + Spacing.xs), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                val labels = if (swipeDownToClose) listOf(TourCopy.ZOOM_LABEL_DOUBLE_TAP, TourCopy.ZOOM_LABEL_SWIPE) else listOf(TourCopy.ZOOM_LABEL_DOUBLE_TAP)
                for (label in labels) {
                    Box(Modifier.weight(1f).heightIn(min = TourSizes.actionChipHeight).background(OnStage.copy(alpha = CHIP_ALPHA), photoRound()), contentAlignment = Alignment.Center) {
                        Text(label, style = MaterialTheme.typography.labelMedium, color = OnStage)
                    }
                }
            }
        }
    }
}

private const val MS = 1000
private const val PICTURE_ASPECT = 4f / 3f
private const val PICTURE_SHARE = 0.72f
private const val PICTURE_HEIGHT_SHARE = 0.5f
private const val TOP_SHARE = 0.12f
private const val BAR_ALPHA = 0.6f
private const val CHIP_ALPHA = 0.16f
private const val SCALE_UP = 0.06f
private const val SUBJECT_X = 0.47f
private const val SUBJECT_Y = 0.78f
private const val PRESS_Y = 0.55f
private const val OUTLINE_UNITS = 1.2f
private const val SHEEN_ALPHA = 0.55f
private const val SHEEN_SPAN = 20f
private const val RING_ALPHA = 0.9f
private const val AWAY_SHRINK = 0.18f
private const val AWAY_TRAVEL = 0.7f

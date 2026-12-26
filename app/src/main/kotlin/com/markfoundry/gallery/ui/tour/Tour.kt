package com.markfoundry.gallery.ui.tour

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import com.markfoundry.gallery.ml.ModelDisk
import com.markfoundry.gallery.ml.ModelRuntime
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerAction
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.TourSizes
import com.markfoundry.gallery.ui.theme.isDot

/**
 * Where the tour is, kept across a rotation. Starting, going on and leaving it are one call each; the screens read [phase]
 * and [running]. It stores nothing on its own: the settings are written by whoever ends it ([TourFlow.ended]).
 */
@Stable
class TourController internal constructor(private val state: androidx.compose.runtime.MutableState<TourPhase>) {
    val phase: TourPhase get() = state.value
    val running: Boolean get() = state.value is TourPhase.On

    fun start(stops: List<TourStop>) {
        state.value = TourFlow.start(stops)
    }

    /** Goes to the next stop; true when it was the last one and the tour is over. */
    fun next(): Boolean {
        val after = TourFlow.next(state.value)
        state.value = after
        return after is TourPhase.Off
    }

    fun stop() {
        state.value = TourFlow.skip(state.value)
    }
}

private val PhaseSaver = Saver<androidx.compose.runtime.MutableState<TourPhase>, List<Int>>(
    save = { TourFlow.save(it.value) },
    restore = { mutableStateOf(TourFlow.restore(it)) },
)

@Composable
fun rememberTourController(): TourController {
    val state = rememberSaveable(saver = PhaseSaver) { mutableStateOf<TourPhase>(TourPhase.Off) }
    return remember(state) { TourController(state) }
}

/**
 * The stops the tour has right now, worked out from what is true now (the Cutout model on the phone, the search model on the phone or allowed), not from what was
 * answered once: asking again later, or deleting a model, changes the plan the next time the tour starts. Read when it is
 * needed (a tap on Take the tour, or the About page), on a background thread. The search model is asked about consent first,
 * so an allowed one is never looked for on disk (that hashes its files); the Cutout model is the small one and is looked for.
 */
suspend fun tourStopsNow(context: Context, settings: AppSettings): List<TourStop> = withContext(Dispatchers.IO) {
    val runtime = ModelRuntime.get(context)
    val consent = runtime.consent.flow.value
    TourPlan.stopsNow(settings, consented = { consent.allows(it.consentKey) }, onDisk = { runtime.store.diskState(it) is ModelDisk.Ready })
}

/**
 * The small card at the top of the first Photos grid: an offer, never a start. It arrives and leaves like the partial-access
 * banner above it, with the same margins.
 */
@Composable
fun TourOfferRow(visible: Boolean, onTake: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(motion.effects()) + expandVertically(motion.spatial()),
        exit = fadeOut(motion.effects()) + shrinkVertically(motion.spatial()),
        modifier = modifier,
    ) {
        Box(Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.s)) {
            Banner(
                TourCopy.CARD_BODY,
                icon = Icons.Outlined.Lightbulb,
                actions = listOf(BannerAction(TourCopy.CARD_TITLE, onTake), BannerAction(TourCopy.CARD_CLOSE, onClose)),
            )
        }
    }
}

/**
 * The tour on top of the app: a dim layer over everything, the stop's picture or spotlight, and its [CoachCard]. The lift and
 * zoom tips play on a black stage (a drawn sample picture, no photo of the person's); the search and Vault tips spotlight the
 * real tab and tool, and show their card in the middle if what they point at is not on screen. Back is Skip. Nothing under it
 * can be touched while it is up.
 */
@Composable
fun TourOverlay(
    controller: TourController,
    targets: TourTargets,
    swipeDownToClose: Boolean,
    onNext: () -> Unit,
    onSkip: () -> Unit,
) {
    val motion = LocalMotion.current
    val on = controller.phase as? TourPhase.On
    // The last stop stays for the fade out.
    var kept by remember { mutableStateOf(on?.state) }
    LaunchedEffect(on) { if (on != null) kept = on.state }
    val shown = on?.state ?: kept
    // Registered only while a tour is on, so it is the newest handler then (it wins over the screens under it) and none otherwise.
    if (on != null) BackHandler(onBack = onSkip)
    AnimatedVisibility(visible = on != null, enter = fadeIn(motion.effectsSlow()), exit = fadeOut(motion.effectsSlow())) {
        if (shown != null) {
            TourBody(shown, targets, swipeDownToClose, onNext, onSkip)
        }
    }
}

@Composable
private fun TourBody(state: TourState, targets: TourTargets, swipeDownToClose: Boolean, onNext: () -> Unit, onSkip: () -> Unit) {
    val motion = LocalMotion.current
    val demo = state.stop == TourStop.LIFT || state.stop == TourStop.ZOOM
    val registered = tourTargetForStop(state.stop)?.let(targets::of)
    val density = LocalDensity.current
    val card: @Composable () -> Unit = { key(state.stop) { PoppingCard(state, swipeDownToClose, onSkip, onNext) } }
    BoxWithConstraints(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }) {
        val wide = maxWidth > maxHeight
        // A target scrolled off screen (or not drawn yet) counts as not there: its card is then shown in the middle.
        val width = with(density) { maxWidth.toPx() }
        val height = with(density) { maxHeight.toPx() }
        val target = registered?.takeIf { it.center.x in 0f..width && it.center.y in 0f..height }
        Crossfade(demo, animationSpec = motion.effectsSlow(), label = "tourLayer", modifier = Modifier.fillMaxSize()) { isDemo ->
            if (isDemo) {
                DemoLayer(state.stop, wide, swipeDownToClose, card)
            } else {
                SpotlightLayer(target, card)
            }
        }
    }
}

/** The card of a stop, growing from 92% while it fades in (the same pop for each stop). */
@Composable
private fun PoppingCard(state: TourState, swipeDownToClose: Boolean, onSkip: () -> Unit, onNext: () -> Unit) {
    val motion = LocalMotion.current
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }
    val pop = animateFloatAsState(if (appeared) 1f else 0f, motion.spatial(), label = "tourCardPop")
    val fade = animateFloatAsState(if (appeared) 1f else 0f, motion.effects(), label = "tourCardFade")
    CoachCard(
        state, swipeDownToClose, onSkip, onNext,
        Modifier.graphicsLayer {
            alpha = fade.value
            scaleX = POP_FROM + (1f - POP_FROM) * pop.value
            scaleY = scaleX
        },
    )
}

/** The lift and zoom tips: the black stage with the demo, the card under it (beside it on a wide window). */
@Composable
private fun DemoLayer(stop: TourStop, wide: Boolean, swipeDownToClose: Boolean, card: @Composable () -> Unit) {
    val demo: @Composable (Modifier) -> Unit = { m -> if (stop == TourStop.LIFT) LiftDemo(m) else ZoomDemo(swipeDownToClose, m) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (wide) {
            Row(Modifier.fillMaxSize().systemBarsPadding()) {
                demo(Modifier.weight(1f).fillMaxHeight())
                Box(Modifier.weight(1f).fillMaxHeight().padding(end = Spacing.m), contentAlignment = Alignment.Center) { card() }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                demo(Modifier.weight(1f).fillMaxWidth())
                Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(Spacing.m), contentAlignment = Alignment.Center) { card() }
            }
        }
    }
}

/**
 * The search and Vault tips: the app dimmed, a hole round the real tab or tool with a ring, and the card above or below it
 * (whichever side has more room). The hole moves from one target to the next with the theme's movement (stepped under Dot) and
 * is not drawn while its target is not on screen; then the card is in the middle.
 */
@Composable
private fun SpotlightLayer(target: Rect?, card: @Composable () -> Unit) {
    val motion = LocalMotion.current
    val dot = LocalUiStyle.current.isDot
    val density = LocalDensity.current
    val pad = with(density) { TourSizes.ringPad.toPx() }
    val corner = if (dot) 0f else with(density) { TourSizes.ringCorner.toPx() }
    val stroke = with(density) { TourSizes.ringStroke.toPx() }
    val gap = with(density) { Spacing.m.toPx() }
    val rect = remember { Animatable(Rect.Zero, Rect.VectorConverter) }
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(target) {
        val t = target ?: return@LaunchedEffect
        val goal = Rect(t.left - pad, t.top - pad, t.right + pad, t.bottom + pad)
        if (placed) {
            rect.animateTo(goal, if (dot) motion.ratchet(3, RATCHET_MS) else motion.spatial())
        } else {
            rect.snapTo(goal)
            placed = true
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = with(density) { maxHeight.toPx() }
        Canvas(Modifier.fillMaxSize().graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)) {
            drawRect(Color.Black.copy(alpha = SCRIM))
            if (target != null && placed) {
                val r = rect.value
                drawRoundRect(Color.Black, r.topLeft, r.size, CornerRadius(corner), blendMode = BlendMode.Clear)
                drawRoundRect(Color.White, r.topLeft, r.size, CornerRadius(corner), style = Stroke(stroke))
            }
        }
        if (target == null) {
            Box(Modifier.fillMaxSize().systemBarsPadding().padding(Spacing.m), contentAlignment = Alignment.Center) { card() }
        } else if (target.center.y < height / 2) {
            // The target is in the top half: the card goes under it.
            Box(Modifier.fillMaxWidth().padding(Spacing.m).offset { IntOffset(0, (target.bottom + pad + gap).roundToInt()) }, contentAlignment = Alignment.TopCenter) { card() }
        } else {
            // In the bottom half (the tab bar, the tools): the card goes over it, its bottom edge a gap above the ring.
            Box(Modifier.fillMaxSize().padding(horizontal = Spacing.m).offset { IntOffset(0, -(height - (target.top - pad - gap)).roundToInt()) }, contentAlignment = Alignment.BottomCenter) { card() }
        }
    }
}

private const val POP_FROM = 0.92f
private const val SCRIM = 0.6f
private const val RATCHET_MS = 90

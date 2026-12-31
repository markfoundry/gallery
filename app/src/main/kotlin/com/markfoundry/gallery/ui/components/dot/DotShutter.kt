package com.markfoundry.gallery.ui.components.dot

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.markfoundry.gallery.ui.Route
import com.markfoundry.gallery.ui.theme.MotionTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 7.D7: the blades close in 3 steps over 60 ms, the screens swap, the blades open in 4 steps over 90 ms. */
const val SHUTTER_CLOSE_MS = 60
const val SHUTTER_OPEN_MS = 90
private const val SHUTTER_CLOSE_STEPS = 3
private const val SHUTTER_OPEN_STEPS = 4
private const val SHUTTER_FADE_MS = 100

/** A push or pop between [from] and [to] that gets the shutter: not into or out of a viewer (the library's or the cloud's), not between tabs. */
fun shutterApplies(from: String?, to: String?): Boolean =
    from != null && to != null && from != to && from !in viewers && to !in viewers && !(Route.isTab(from) && Route.isTab(to))

private val viewers = setOf(Route.VIEWER, Route.CLOUD_VIEWER, Route.CLOUD_GRID_VIEWER)

/**
 * Which route changes play the shutter: [shutterApplies], except the one a predictive back gesture made (review 1225b,
 * P2 11). The gesture runs the normal pop animation and the screen has already changed when the route does, so blades
 * then would close over the new screen. The shell calls [gesturePop] from the NavHost's predictive pop transition and
 * [changed] on every route change. A gesture the user cancels leaves its target noted until the next route change: a
 * pop to that same route right after plays no blades (the cost is one missing shutter).
 */
class ShutterRoutes {
    private var gestureTo: String? = null

    /** A predictive back gesture is popping to [target]. */
    fun gesturePop(target: String?) {
        gestureTo = target
    }

    /** The route went from [from] to [to]: true when the blades should play. */
    fun changed(from: String?, to: String?): Boolean {
        val byGesture = gestureTo != null && gestureTo == to
        gestureTo = null
        return !byGesture && shutterApplies(from, to)
    }
}

/**
 * The Dot screen shutter (DESIGN-DOT 7.D7): two black blades close from the top and the bottom, the content swaps
 * behind them ([dotShutterEnter], [dotShutterExit]) and they open again. Drawn by [dotShutter] over the nav host with
 * no pointer input, so the new screen takes touches from its first frame. A new [play] restarts it. Reduced motion:
 * no blades, the transitions are a 100 ms cross-fade.
 */
@Stable
class DotShutter internal constructor(private val scope: CoroutineScope) {
    internal val blades = Animatable(0f)
    private var job: Job? = null

    fun play(motion: MotionTokens) {
        if (motion.reduced) return
        job?.cancel()
        job = scope.launch {
            blades.snapTo(0f)
            blades.animateTo(1f, motion.ratchet(SHUTTER_CLOSE_STEPS, SHUTTER_CLOSE_MS))
            blades.animateTo(0f, motion.ratchet(SHUTTER_OPEN_STEPS, SHUTTER_OPEN_MS))
        }
    }
}

@Composable
fun rememberDotShutter(): DotShutter {
    val scope = rememberCoroutineScope()
    return remember(scope) { DotShutter(scope) }
}

/** Draws [shutter]'s blades over the content; reads the blade position only while drawing. */
fun Modifier.dotShutter(shutter: DotShutter): Modifier = drawWithContent {
    drawContent()
    val b = shutter.blades.value
    if (b > 0f) {
        val h = size.height / 2 * b
        drawRect(Color.Black, Offset.Zero, Size(size.width, h))
        drawRect(Color.Black, Offset(0f, size.height - h), Size(size.width, h))
    }
}

/** The incoming screen appears at once when the blades meet. */
fun dotShutterEnter(motion: MotionTokens): EnterTransition =
    if (motion.reduced) fadeIn(tween(SHUTTER_FADE_MS)) else fadeIn(tween(durationMillis = 0, delayMillis = SHUTTER_CLOSE_MS))

/** The outgoing screen stays under the closing blades, then goes at once. */
fun dotShutterExit(motion: MotionTokens): ExitTransition =
    if (motion.reduced) fadeOut(tween(SHUTTER_FADE_MS)) else fadeOut(tween(durationMillis = 0, delayMillis = SHUTTER_CLOSE_MS))

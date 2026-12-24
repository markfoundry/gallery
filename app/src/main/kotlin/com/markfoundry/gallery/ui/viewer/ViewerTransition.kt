package com.markfoundry.gallery.ui.viewer

import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope.OverlayClip
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.markfoundry.gallery.ui.components.LocalNavAnimatedVisibilityScope
import com.markfoundry.gallery.ui.components.LocalSharedTransitionScope
import com.markfoundry.gallery.ui.components.sharedMediaKey
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionTokens

/**
 * The page side of the grid-to-viewer shared element (design 7.1, contract in the round-3 brief). The caller enables
 * it for the settled page only, whose id the viewer keeps in `LocalSharedMediaTarget` so the matching tile registers
 * the other side. No shared element when the scopes are missing (previews, tests), with reduced motion (7.10: the
 * route's fade stands in) or while [enabled] is false (zoomed in).
 *
 * The clip's corner animates from the tile corner to 0 on the way in and back on the way out; [dragCorner] adds the
 * corner that grows while the photo is dragged down.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun Modifier.viewerSharedBounds(id: Long, enabled: Boolean, tileCorner: Dp, dragCorner: () -> Float): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val visibility = LocalNavAnimatedVisibilityScope.current ?: return this
    val motion = LocalMotion.current
    if (!enabled || motion.reduced) return this
    val entered by visibility.transition.animateFloat(
        transitionSpec = { motion.hero() },
        label = "viewerCorner",
    ) { if (it == EnterExitState.Visible) 1f else 0f }
    val drag by rememberUpdatedState(dragCorner)
    val shape = remember(tileCorner) { FlightShape(tileCorner, { entered }, { drag() }) }
    return with(shared) {
        this@viewerSharedBounds.sharedBounds(
            sharedContentState = rememberSharedContentState(sharedMediaKey(id)),
            animatedVisibilityScope = visibility,
            boundsTransform = { _, _ -> MotionTokens.Full.hero() },
            clipInOverlayDuringTransition = OverlayClip(shape),
        )
    }
}

/** A rounded rectangle whose corner is read at draw time: tile corner when [entered] is 0, square at 1. */
@Stable
private class FlightShape(private val tileCorner: Dp, private val entered: () -> Float, private val drag: () -> Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val fraction = maxOf(1f - entered().coerceIn(0f, 1f), drag().coerceIn(0f, 1f))
        return RoundedCornerShape(tileCorner * fraction).createOutline(size, layoutDirection, density)
    }
}

/**
 * Connects the viewer's own gestures to the app's back navigation (design 4.4 and 7.2). The shell's navigation host
 * shows the screen underneath only while a back gesture is in progress, so the swipe-down drag is fed to it as one:
 * [start] when the drag begins, [close] to close, [cancel] to stay. [systemProgress] is the progress of a system
 * back swipe that the navigation host is handling (0 when none), so the photo can take its dismiss pose as the preview.
 *
 * While the drag runs, the viewer clears the shared target so the tile stays out of the match and the photo follows
 * the finger (a matched pair is held at its starting bounds while the back is seeking). [close] ends the seek and
 * pops as an ordinary back in the same frame; the tile joins at the start of that transition and the photo flies
 * from where the finger left it, the same way as a back press.
 */
@Stable
internal class DismissBridge {
    internal val input = DirectNavigationEventInput()
    internal var dispatcher: NavigationEventDispatcher? = null

    /** True between [start] and [close] or [cancel]. */
    var dragging by mutableStateOf(false)
        private set

    var systemProgress by mutableFloatStateOf(0f)
        internal set

    var systemEdge by mutableStateOf(NavigationEvent.EDGE_LEFT)
        internal set

    /** Whether the drag can reveal the screen underneath (there is a dispatcher and something to go back to). */
    val available: Boolean get() = dispatcher != null

    fun start(x: Float, y: Float) {
        if (dragging) return
        dragging = true
        runCatching { input.backStarted(NavigationEvent(NavigationEvent.EDGE_NONE, 0f, x, y)) }
    }

    /** Closes after a drag: ends the seek and runs [pop] in the same frame, before the screen underneath can leave. */
    fun close(pop: () -> Unit) {
        if (dragging) {
            dragging = false
            runCatching { input.backCancelled() }
        }
        pop()
    }

    fun cancel() {
        if (!dragging) return
        dragging = false
        runCatching { input.backCancelled() }
    }
}

@Composable
internal fun rememberDismissBridge(): DismissBridge {
    val dispatcher = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    val bridge = remember { DismissBridge() }
    DisposableEffect(dispatcher) {
        bridge.dispatcher = dispatcher
        dispatcher?.addInput(bridge.input)
        onDispose {
            bridge.cancel()
            dispatcher?.removeInput(bridge.input)
            bridge.dispatcher = null
        }
    }
    val latest by rememberUpdatedState(bridge)
    LaunchedEffect(dispatcher) {
        dispatcher?.transitionState?.collect { s ->
            val b = latest
            if (s is NavigationEventTransitionState.InProgress && !b.dragging) {
                b.systemProgress = s.latestEvent.progress
                b.systemEdge = s.latestEvent.swipeEdge
            } else {
                b.systemProgress = 0f
            }
        }
    }
    return bridge
}

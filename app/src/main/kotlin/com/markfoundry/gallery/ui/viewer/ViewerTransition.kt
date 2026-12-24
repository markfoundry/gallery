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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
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
import com.markfoundry.gallery.ui.components.LocalSharedMediaTarget
import com.markfoundry.gallery.ui.components.LocalSharedTransitionScope
import com.markfoundry.gallery.ui.components.sharedMediaKey
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionTokens

/**
 * The page side of the grid-to-viewer shared element (design 7.1, contract in the round-3 brief). Only the photo whose
 * id is `LocalSharedMediaTarget.current.id` registers, so the tile it came from (or the tile of the photo the user
 * paged to) is the one it flies to and from. No shared element when the scopes are missing (previews, tests), with
 * reduced motion (7.10: the route's fade stands in) or while [enabled] is false (zoomed in).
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
    if (!enabled || motion.reduced || LocalSharedMediaTarget.current.id != id) return this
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
 * [start] when the drag begins, [complete] to close, [cancel] to stay. [systemProgress] is the progress of a system
 * back swipe that the navigation host is handling (0 when none), so the photo can take its dismiss pose as the preview.
 */
@Stable
internal class DismissBridge {
    internal val input = DirectNavigationEventInput()
    internal var dispatcher: NavigationEventDispatcher? = null

    /** True between [start] and [complete] or [cancel]. */
    var dragging by mutableStateOf(false)
        private set

    /**
     * True while the page must stay out of the shared bounds, so the photo follows the finger rather than the seek:
     * from [start] until [complete] re-joins them, or until a [cancel] has [settled] (re-joining while the screen
     * underneath animates away makes the photo jump to its tile and back).
     */
    var detached by mutableStateOf(false)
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
        detached = true
        runCatching { input.backStarted(NavigationEvent(NavigationEvent.EDGE_NONE, 0f, x, y)) }
    }

    /**
     * Re-joins the shared bounds while the back is still at 0, waits for them to be matched (a frame to compose, one
     * to measure), then completes: the flight to the tile is part of the closing transition from its first frame. A
     * shared element that joins a transition already under way is snapped to its end instead.
     */
    suspend fun complete() {
        if (!dragging) return
        dragging = false
        detached = false
        repeat(JOIN_FRAMES) { withFrameNanos { } }
        runCatching { input.backCompleted() }
    }

    /** The back was cancelled and the viewer is fully back: the page may join the shared bounds again. */
    fun settled() {
        if (!dragging) detached = false
    }

    fun cancel() {
        if (!dragging) return
        dragging = false
        runCatching { input.backCancelled() }
    }
}

private const val JOIN_FRAMES = 2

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
    val visibility = LocalNavAnimatedVisibilityScope.current
    LaunchedEffect(visibility) {
        val t = visibility?.transition
        snapshotFlow { bridge.detached && !bridge.dragging && (t == null || (!t.isRunning && t.targetState == EnterExitState.Visible)) }
            .collect { if (it) bridge.settled() }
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

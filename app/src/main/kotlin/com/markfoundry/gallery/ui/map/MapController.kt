package com.markfoundry.gallery.ui.map

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalDensity
import com.markfoundry.gallery.domain.GeoBounds
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionEasing
import com.markfoundry.gallery.ui.theme.MotionTokens
import kotlinx.coroutines.CoroutineScope

/**
 * What the buttons and gestures ask of the map: zoom a step, show every photo, bring a place into view. Each is a short
 * animation (a snap under reduced motion; stepped in Dot) that a touch cancels. [bounds] is the box round every place.
 */
internal class MapController(
    private val state: MapViewState,
    private val scope: CoroutineScope,
    private val motion: MotionTokens,
    private val metrics: MapMetrics,
    private val bounds: () -> GeoBounds?,
) {
    /** The animation behind every move of the view. */
    private val spec: AnimationSpec<Float>
        get() = when {
            motion.reduced -> snap()
            motion.stepped -> motion.ratchet(STEPS, MOVE_MS)
            else -> tween(MOVE_MS, easing = MotionEasing.emphasized)
        }

    /** The view that shows every photo, or the whole world when none has a place. */
    fun overview(): MapView? {
        if (!state.ready) return null
        val box = bounds() ?: return state.worldView()
        return state.fitView(box, metrics.fitPadding, metrics.fitMaxScale)
    }

    fun showAll() {
        overview()?.let { state.animateTo(scope, it, spec, byHand = false) }
    }

    /** Opens on the photos: no animation, and not counted as a move by the person. */
    fun fitNow() {
        overview()?.let { state.show(it) }
    }

    fun zoomBy(factor: Double, fx: Float = state.width / 2, fy: Float = state.height / 2) {
        val v = state.view ?: return
        state.animateTo(scope, v.zoomAround(factor, fx, fy, state.width, state.height, state.maxScale), spec, byHand = true)
    }

    /** A double tap: in by a step at the finger; at the deepest zoom, back out to every photo. */
    fun doubleTap(fx: Float, fy: Float) {
        val v = state.view ?: return
        if (v.scale >= state.maxScale * NEAR_MAX) showAll() else zoomBy(DOUBLE_TAP_ZOOM, fx, fy)
    }

    /** Whether another step in or out has anywhere to go (the buttons dim at the ends). */
    fun canZoomIn(): Boolean = (state.view?.scale ?: 0.0) < state.maxScale * NEAR_MAX

    fun canZoomOut(): Boolean = (state.view?.scale ?: 0.0) > MapView.minScale(state.width) * 1.01

    /** The map shows [box] in the part of the screen above a sheet that covers [coveredBottom] of its height. */
    fun show(box: GeoBounds, coveredBottom: Float = 0f) {
        if (!state.ready) return
        val usable = state.height * (1f - coveredBottom)
        val sized = MapView.fit(box, state.width, usable, metrics.fitPadding, state.maxScale, metrics.fitMaxScale)
        // Fit in the free part, then slide the view so that part is the top of the screen.
        val shifted = sized.copy(lat = sized.lat - (state.height - usable) / 2.0 / sized.scale)
        state.animateTo(scope, shifted, spec, byHand = true)
    }

    /** Brings the point at [lat], [lon] to [yFraction] of the screen height without changing the zoom. */
    fun centreOn(lat: Double, lon: Double, yFraction: Float) {
        val v = state.view ?: return
        val shifted = MapView(lat - (0.5f - yFraction) * state.height / v.scale, lon, v.scale)
        state.animateTo(scope, shifted, spec, byHand = true)
    }

    companion object {
        const val STEPS = 5
        const val MOVE_MS = 320
        const val DOUBLE_TAP_ZOOM = 2.5
        const val ZOOM_STEP = 2.0
        private const val NEAR_MAX = 0.98
    }
}

@Composable
internal fun rememberMapController(state: MapViewState, metrics: MapMetrics, bounds: GeoBounds?): MapController {
    val scope = rememberCoroutineScope()
    val motion = LocalMotion.current
    val latest = rememberUpdatedState(bounds)
    return remember(state, scope, motion, metrics) { MapController(state, scope, motion, metrics) { latest.value } }
}

@Composable
internal fun rememberMapMetrics(): MapMetrics {
    val density = LocalDensity.current
    return remember(density.density) { MapMetrics(density) }
}

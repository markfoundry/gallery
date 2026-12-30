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

    /** The map shows [box] in the part of the screen above a sheet that covers [coveredBottom] of its height, zoomed in and never out. */
    fun show(box: GeoBounds, coveredBottom: Float = 0f) {
        if (!state.ready) return
        val goal = framing(box, state.width, state.height, coveredBottom, metrics, state.maxScale, currentScale = state.view?.scale ?: 0.0)
        state.animateTo(scope, goal, spec, byHand = true)
    }

    /**
     * What the map does when its canvas has a size or its data changed: the first view (on [focus] when the map was opened
     * on a photo's place, else fitted to every photo), later [Opening.SHOW_ALL] while the person has not moved it.
     */
    fun arrive(focus: MapFocus?, hasData: Boolean) {
        when (opening(state.view != null, focus, hasData, state.touched)) {
            Opening.FOCUS -> focus?.let(::focusNow)
            Opening.FIT -> fitNow()
            Opening.SHOW_ALL -> showAll()
            Opening.STAY -> Unit
        }
    }

    /** Opens on [at]: no animation, and counted as the person's own move so that places read later do not pull the map away. */
    fun focusNow(at: MapFocus) {
        if (!state.ready) return
        state.show(focused(at, state.width, state.height, metrics.focusScale, state.maxScale), byHand = true)
    }

    /** Brings the point at [lat], [lon] to [yFraction] of the screen height without changing the zoom. */
    fun centreOn(lat: Double, lon: Double, yFraction: Float) {
        val v = state.view ?: return
        state.animateTo(scope, centred(v, lat, lon, yFraction, state.height), spec, byHand = true)
    }

    companion object {
        /**
         * The first view and what follows it: no view yet is [Opening.FOCUS] on the photo's place when there is one and
         * [Opening.FIT] to the photos otherwise; a view the person has not moved follows the photos as places are read
         * ([Opening.SHOW_ALL], once there is data); anything else stays where it is.
         */
        fun opening(hasView: Boolean, focus: MapFocus?, hasData: Boolean, touched: Boolean): Opening = when {
            !hasView -> if (focus != null) Opening.FOCUS else Opening.FIT
            hasData && !touched -> Opening.SHOW_ALL
            else -> Opening.STAY
        }

        /** The view centred on [at] at [scale], clamped like any view: next to a pole or the date line the place sits off centre rather than the canvas showing past the world. */
        fun focused(at: MapFocus, width: Float, height: Float, scale: Double, maxScale: Double): MapView =
            MapView(at.lat.toDouble(), at.lon.toDouble(), scale).clamped(width, height, maxScale)

        /** [view] moved so that the point [lat], [lon] sits at [yFraction] of the canvas height (and in the middle across). */
        fun centred(view: MapView, lat: Double, lon: Double, yFraction: Float, height: Float): MapView =
            MapView(lat - (0.5f - yFraction) * height / view.scale, lon, view.scale)

        /**
         * The view that shows [box] in the top part of a canvas whose bottom [coveredBottom] (a share of its height) is
         * under a sheet: fitted to the free part, then slid down so that part is the top of the screen. A fit stops at
         * [MapMetrics.fitMaxScale] (a box with no size would fit at any zoom), which can be less than the zoom the map is
         * at already: the scale is then a step in from [currentScale] instead, so this never zooms out. At most [maxScale].
         */
        fun framing(
            box: GeoBounds, width: Float, height: Float, coveredBottom: Float, m: MapMetrics, maxScale: Double,
            currentScale: Double = 0.0,
        ): MapView {
            val usable = height * (1f - coveredBottom)
            val fitted = MapView.fit(box, width, usable, m.fitPadding, maxScale, m.fitMaxScale)
            val scale = maxOf(fitted.scale, currentScale * ZOOM_STEP).coerceAtMost(maxScale)
            val framed = MapView((box.south + box.north) / 2, (box.west + box.east) / 2, scale).clamped(width, usable, maxScale)
            return framed.copy(lat = framed.lat - (height - usable) / 2.0 / framed.scale)
        }

        /** Whether two photos of [box] can ever be told apart: apart by at least a pixel at the deepest zoom, [maxScale] px per degree. */
        fun canSplit(box: GeoBounds, maxScale: Double): Boolean = maxOf(box.east - box.west, box.north - box.south) * maxScale >= 1.0

        const val STEPS = 5
        const val MOVE_MS = 320
        const val DOUBLE_TAP_ZOOM = 2.5
        const val ZOOM_STEP = 2.0
        private const val NEAR_MAX = 0.98
    }
}

/** What [MapController.opening] chose. */
internal enum class Opening { FOCUS, FIT, SHOW_ALL, STAY }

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

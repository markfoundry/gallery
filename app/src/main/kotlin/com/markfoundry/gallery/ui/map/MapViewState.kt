package com.markfoundry.gallery.ui.map

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDecay
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.markfoundry.gallery.domain.GeoBounds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Where the map looks right now and how it moves. [view] is null until the canvas has a size and the first fit ran.
 * Drags and pinches write it directly (one write per touch event, read only while drawing, so following a finger never
 * recomposes anything); a recentre, a double tap or a fling is an animation that the next touch cancels.
 */
@Stable
class MapViewState internal constructor(initial: MapView?, touched: Boolean = false) {
    var view: MapView? by mutableStateOf(initial)
        private set

    /** The canvas, in pixels (0 until it is measured). */
    var width: Float by mutableFloatStateOf(0f)
        private set
    var height: Float by mutableFloatStateOf(0f)
        private set

    /** The person moved the map themselves: later data must not pull it away to fit the photos again. */
    var touched: Boolean by mutableStateOf(touched)
        private set

    /** The most the map zooms in, pixels per degree (set from the density by the canvas). */
    var maxScale: Double = 1e6

    private var running: Job? = null

    val ready: Boolean get() = width > 0f && height > 0f

    fun resize(width: Float, height: Float) {
        this.width = width
        this.height = height
        view = view?.clamped(width, height, maxScale)
    }

    fun pan(dx: Float, dy: Float) {
        val v = view ?: return
        view = v.panBy(dx, dy, width, height, maxScale)
        touched = true
    }

    fun zoom(factor: Double, fx: Float, fy: Float) {
        val v = view ?: return
        view = v.zoomAround(factor, fx, fy, width, height, maxScale)
        touched = true
    }

    /** Shows [target] at once (the first fit, a rotation). [byHand] says whether the person chose it. */
    fun show(target: MapView, byHand: Boolean = false) {
        stop()
        view = target.clamped(width, height, maxScale)
        if (byHand) touched = true
    }

    /** The view that shows all of [bounds] with room around it. */
    fun fitView(bounds: GeoBounds, paddingPx: Float, maxFitScale: Double): MapView =
        MapView.fit(bounds, width, height, paddingPx, maxScale, maxFitScale)

    /** The whole world: the least zoom, centred. */
    fun worldView(): MapView = MapView(0.0, 0.0, MapView.minScale(width)).clamped(width, height, maxScale)

    /** Moves to [target] over [spec]; the next touch (or another call) cancels it. [byHand] as in [show]. */
    fun animateTo(scope: CoroutineScope, target: MapView, spec: AnimationSpec<Float>, byHand: Boolean) {
        val start = view
        if (start == null) {
            show(target, byHand)
            return
        }
        stop()
        if (byHand) touched = true
        val goal = target.clamped(width, height, maxScale)
        running = scope.launch {
            Animatable(0f).animateTo(1f, spec) { view = MapView.between(start, goal, value.toDouble()).clamped(width, height, maxScale) }
            view = goal
        }
    }

    /** Keeps the map gliding after a drag let go at [velocity] px/s. */
    fun fling(scope: CoroutineScope, velocity: Offset, decay: DecayAnimationSpec<Offset>) {
        stop()
        running = scope.launch {
            var last = Offset.Zero
            AnimationState(Offset.VectorConverter, Offset.Zero, velocity).animateDecay(decay) {
                val step = value - last
                last = value
                // The first frame reports the start value: no step yet, so nothing to judge by.
                if (step == Offset.Zero) return@animateDecay
                val before = view
                pan(step.x, step.y)
                // Pushed against the edge of the world on both axes: nothing left to glide over.
                if (before == view) cancelAnimation()
            }
        }
    }

    /** A touch landed: whatever was moving the map stops where it is. */
    fun stop() {
        running?.cancel()
        running = null
    }

    companion object {
        /** Survives rotation and the process being recreated: the place, the zoom and whether the person moved it. */
        val Saver = listSaver<MapViewState, Any>(
            save = { s -> s.view?.let { listOf(it.lat, it.lon, it.scale, s.touched) } ?: emptyList() },
            restore = { l -> if (l.size < 4) MapViewState(null) else MapViewState(MapView(l[0] as Double, l[1] as Double, l[2] as Double), l[3] as Boolean) },
        )
    }
}

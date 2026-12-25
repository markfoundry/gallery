package com.markfoundry.gallery.ui.components

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.snap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * A float that eases to its target, with no coroutine until the target first changes (docs/PERFORMANCE.md, round 4).
 * A grid composes dozens of new tiles per frame while it flings, and `animateFloatAsState` starts two coroutines and a
 * channel for every call even when nothing ever animates. Read [value] while drawing. A new target mid-way carries the
 * velocity on, as `Animatable` does; leaving the composition stops it.
 */
@Stable
internal class TileFloat(initial: Float) : RememberObserver {
    private val state = mutableFloatStateOf(initial)
    private var velocity = 0f
    private var job: Job? = null

    /** Where the value is going (or rests). */
    var target: Float = initial
        private set

    val value: Float get() = state.floatValue

    /** True while an animation runs. */
    val running: Boolean get() = job?.isActive == true

    fun animateTo(target: Float, spec: AnimationSpec<Float>, scope: CoroutineScope, onEnd: () -> Unit = {}) {
        if (target == this.target) return
        this.target = target
        job?.cancel()
        val from = state.floatValue
        val v0 = velocity
        job = scope.launch {
            animate(from, target, v0, spec) { v, vel ->
                state.floatValue = v
                velocity = vel
            }
            velocity = 0f
            onEnd()
        }
    }

    fun snapTo(value: Float) {
        job?.cancel()
        job = null
        velocity = 0f
        target = value
        state.floatValue = value
    }

    override fun onRemembered() = Unit

    override fun onForgotten() {
        job?.cancel()
    }

    override fun onAbandoned() {
        job?.cancel()
    }
}

/** A [TileFloat] that follows [target], animating with [spec] on [scope] only once the target changes. */
@Composable
internal fun rememberTileFloat(target: Float, spec: AnimationSpec<Float>, scope: CoroutineScope): TileFloat {
    val anim = remember { TileFloat(target) }
    if (anim.target != target) SideEffect { anim.animateTo(target, spec, scope) }
    return anim
}

/**
 * Press feedback for a whole grid (design 7.5): the tile a finger rests on shrinks to [scale] and springs back when it
 * lifts. One instance per grid instead of an animation per tile; tiles read [scaleOf] in their graphics layer, so a
 * press recomposes nothing. One tile animates in and at most one other back out at a time (a second press while the
 * first is still springing back).
 */
@Stable
internal class PressFeedback(private val scope: CoroutineScope, private val scale: Float = PRESS_SCALE_CARD) {
    private var pressedId by mutableLongStateOf(NONE)
    private var releasedId by mutableLongStateOf(NONE)
    private val pressed = TileFloat(1f)
    private val released = TileFloat(1f)

    /** The spring, from the current motion tokens (set by the grid on every composition). */
    var spec: AnimationSpec<Float> = snap()

    /** The press scale of tile [id] now: 1 unless it is the pressed one or the one springing back. */
    fun scaleOf(id: Long): Float = when (id) {
        pressedId -> pressed.value
        releasedId -> released.value
        else -> 1f
    }

    /** [id] is now pressed; [NONE] (or null) lifts the press. */
    fun press(id: Long?) {
        val next = id ?: NONE
        if (next == pressedId) return
        if (pressedId != NONE) release()
        if (next == NONE) return
        if (next == releasedId) {
            // Pressed again while springing back: carry on from where it is.
            pressed.snapTo(released.value)
            released.snapTo(1f)
            releasedId = NONE
        } else {
            pressed.snapTo(1f)
        }
        pressedId = next
        pressed.animateTo(scale, spec, scope)
    }

    private fun release() {
        val id = pressedId
        val from = pressed.value
        pressed.snapTo(1f)
        pressedId = NONE
        if (from == 1f) return
        released.snapTo(from)
        releasedId = id
        released.animateTo(1f, spec, scope) { if (releasedId == id) releasedId = NONE }
    }

    companion object {
        /** No tile (media ids are never negative). */
        const val NONE = Long.MIN_VALUE
    }
}

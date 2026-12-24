package com.markfoundry.gallery.ui.editor

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * How a ruler slider feels (5.12, 5.13). The ruler moves under a fixed centre mark: dragging it left raises the value.
 * Values snap to [step]; a tick passes under the mark every [tickEvery] units (a light haptic each); within [magnet]
 * of 0 the value sticks to 0 (a firmer haptic when it arrives).
 */
data class RulerSpec(
    val min: Float,
    val max: Float,
    val step: Float,
    val tickEvery: Float,
    val majorEvery: Float,
    val magnet: Float,
) {
    val range: ClosedFloatingPointRange<Float> get() = min..max

    /** Steps between [min] and [max] for TalkBack's adjustable node (one swipe = one [step]). */
    val a11ySteps: Int get() = ((max - min) / step).roundToInt() - 1

    companion object {
        /** Light and colour: -100..100, ticks every 5 (5.13). */
        val Signed = RulerSpec(-100f, 100f, 1f, 5f, 25f, magnet = 0f)

        /** Sharpen and Vignette: 0..100. */
        val Positive = RulerSpec(0f, 100f, 1f, 5f, 25f, magnet = 0f)

        /** Straighten: -45..45 degrees in half degrees, a tick every degree, a half-degree magnetic stop at 0 (5.12). */
        val Straighten = RulerSpec(-45f, 45f, 0.5f, 1f, 5f, magnet = 0.5f)
    }
}

/** What a value change under the finger should feel like. */
enum class RulerFeel { NONE, TICK, ZERO }

object RulerMath {
    /** The value after dragging the ruler [dragPx] (positive = to the right) from [start], at [pxPerUnit]. */
    fun dragged(start: Float, dragPx: Float, pxPerUnit: Float, spec: RulerSpec): Float = snap(start - dragPx / pxPerUnit, spec)

    /**
     * Clamped, snapped to the step, and pulled to 0 inside the magnet. Single steps (keys, TalkBack) pass
     * [magnet] false, or a half-degree step could never leave 0.
     */
    fun snap(v: Float, spec: RulerSpec, magnet: Boolean = true): Float {
        val c = v.coerceIn(spec.min, spec.max)
        if (magnet && spec.magnet > 0f && abs(c) <= spec.magnet) return 0f
        return ((c / spec.step).roundToInt() * spec.step).coerceIn(spec.min, spec.max)
    }

    /** Haptic for a change from [old] to [new]: ZERO on arriving at 0, TICK when a tick passes the mark. */
    fun feel(old: Float, new: Float, spec: RulerSpec): RulerFeel = when {
        old == new -> RulerFeel.NONE
        new == 0f -> RulerFeel.ZERO
        arrivedAtTick(old, new, spec.tickEvery) -> RulerFeel.TICK
        else -> RulerFeel.NONE
    }

    /** True when a tick lies in (old, new] going up or in [new, old) going down: the tick under the mark changed. */
    private fun arrivedAtTick(old: Float, new: Float, t: Float): Boolean = if (new > old) {
        floor(new / t + EPS) > floor(old / t + EPS)
    } else {
        kotlin.math.ceil(new / t - EPS) < kotlin.math.ceil(old / t - EPS)
    }

    private const val EPS = 1e-4f

    /** Tick values from [from] to [to] (inclusive, clamped to the range), for drawing. */
    fun ticks(from: Float, to: Float, spec: RulerSpec): List<Float> {
        val lo = maxOf(spec.min, from)
        val hi = minOf(spec.max, to)
        if (lo > hi) return emptyList()
        val first = kotlin.math.ceil(lo / spec.tickEvery - 1e-4f).toInt()
        val last = floor(hi / spec.tickEvery + 1e-4f).toInt()
        return (first..last).map { it * spec.tickEvery }
    }

    fun isMajor(tick: Float, spec: RulerSpec): Boolean {
        val k = tick / spec.majorEvery
        return abs(k - k.roundToInt()) < 1e-4f
    }

    /** "24", "3.5": whole numbers without a decimal point. */
    fun number(v: Float): String {
        val r = (v * 10).roundToInt() / 10f
        return if (r == floor(r)) abs(r.toInt()).toString() else abs(r).toString()
    }

    /** "+24", "-3.5", "0". */
    fun signed(v: Float): String = when {
        v > 0f -> "+" + number(v)
        v < 0f -> "-" + number(v)
        else -> "0"
    }

    /** "plus 24", "minus 3.5", "0", for TalkBack. */
    fun spoken(v: Float): String = when {
        v > 0f -> "plus " + number(v)
        v < 0f -> "minus " + number(v)
        else -> "0"
    }
}

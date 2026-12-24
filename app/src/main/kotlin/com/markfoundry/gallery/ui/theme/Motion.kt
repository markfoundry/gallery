package com.markfoundry.gallery.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import com.markfoundry.gallery.settings.MotionPref

/** The easings of design 7, for anything that must be a tween. */
object MotionEasing {
    val emphasized: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val emphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val emphasizedAccelerate: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
}

/**
 * The motion tokens of design 7, read through `LocalMotion.current`. Springs for anything that moves or scales,
 * short tweens for fades and colours. With [reduced] (7.10) movement snaps and fades shorten to 100 ms; direct
 * manipulation (a finger dragging something) is not animation and is not affected.
 *
 * [stepped] is the Dot style's flavour (DESIGN-DOT 7.1): the same names, critically damped and stiffer, so nothing
 * overshoots anywhere, plus [ratchet] for movement in visible steps. Use the shared instances ([Full], [Reduced],
 * [Dot], [DotReduced]); the theme picks one.
 */
@Immutable
class MotionTokens(val reduced: Boolean, val stepped: Boolean = false) {
    /** Small parts: check marks, pills, key presses, label width. */
    fun <T> spatialFast(visibilityThreshold: T? = null): FiniteAnimationSpec<T> = when {
        reduced -> snap()
        stepped -> spring(STEPPED_DAMPING, STEPPED_SPATIAL_FAST_STIFFNESS, visibilityThreshold)
        else -> spring(SPATIAL_FAST_DAMPING, SPATIAL_FAST_STIFFNESS, visibilityThreshold)
    }

    /** Default movement and size: bar morph, sheets, tiles. */
    fun <T> spatial(visibilityThreshold: T? = null): FiniteAnimationSpec<T> = when {
        reduced -> snap()
        stepped -> spring(STEPPED_DAMPING, STEPPED_SPATIAL_STIFFNESS, visibilityThreshold)
        else -> spring(SPATIAL_DAMPING, SPATIAL_STIFFNESS, visibilityThreshold)
    }

    /** Full-screen moves: viewer open and close. */
    fun <T> spatialSlow(visibilityThreshold: T? = null): FiniteAnimationSpec<T> = when {
        reduced -> snap()
        stepped -> spring(STEPPED_DAMPING, STEPPED_SPATIAL_SLOW_STIFFNESS, visibilityThreshold)
        else -> spring(SPATIAL_DAMPING, SPATIAL_SLOW_STIFFNESS, visibilityThreshold)
    }

    /** Shared-element bounds. Reduced motion replaces the flight with a cross-fade (use [effects] then). */
    fun <T> hero(visibilityThreshold: T? = null): FiniteAnimationSpec<T> = when {
        reduced -> snap()
        stepped -> spring(STEPPED_DAMPING, STEPPED_HERO_STIFFNESS, visibilityThreshold)
        else -> spring(HERO_DAMPING, HERO_STIFFNESS, visibilityThreshold)
    }

    /**
     * Movement in [steps] visible steps over [durationMs] (DESIGN-DOT 7.1, the "ratchet"): a tween with [StepEasing],
     * whose first step lands in the first frame. Not [stepped]: the fast spatial spring. Reduced: a snap.
     */
    fun <T> ratchet(steps: Int, durationMs: Int): FiniteAnimationSpec<T> = when {
        reduced -> snap()
        stepped -> tween(durationMs, easing = StepEasing.of(steps))
        else -> spatialFast()
    }

    /** Icon cross-fades, ripples out. */
    fun <T> effectsFast(): FiniteAnimationSpec<T> = tween(EFFECTS_FAST_MS, easing = LinearEasing)

    /** Opacity and colour. */
    fun <T> effects(): FiniteAnimationSpec<T> =
        if (reduced) tween(REDUCED_FADE_MS, easing = LinearEasing) else tween(EFFECTS_MS, easing = FastOutSlowInEasing)

    /** Theme changes, scrims, token changes after a Look switch. */
    fun <T> effectsSlow(): FiniteAnimationSpec<T> =
        if (reduced) tween(REDUCED_FADE_MS, easing = LinearEasing) else tween(EFFECTS_SLOW_MS, easing = FastOutSlowInEasing)

    /** A tween of [durationMs] that collapses to a [REDUCED_FADE_MS] fade (or less) under reduced motion. */
    fun <T> tweenOrFade(durationMs: Int, delayMs: Int = 0, easing: Easing = MotionEasing.emphasized): FiniteAnimationSpec<T> =
        if (reduced) tween(minOf(durationMs, REDUCED_FADE_MS), easing = LinearEasing) else tween(durationMs, delayMs, easing)

    companion object {
        const val SPATIAL_FAST_DAMPING = 0.85f
        const val SPATIAL_FAST_STIFFNESS = 1400f
        const val SPATIAL_DAMPING = 0.80f
        const val SPATIAL_STIFFNESS = 380f
        const val SPATIAL_SLOW_STIFFNESS = 200f
        const val HERO_DAMPING = 0.85f
        const val HERO_STIFFNESS = 500f
        const val EFFECTS_FAST_MS = 100
        const val EFFECTS_MS = 150
        const val EFFECTS_SLOW_MS = 300
        const val REDUCED_FADE_MS = 100
        /** Dot (DESIGN-DOT 7.1): damping 1.0, nothing overshoots. */
        const val STEPPED_DAMPING = 1.0f
        const val STEPPED_SPATIAL_FAST_STIFFNESS = 3000f
        const val STEPPED_SPATIAL_STIFFNESS = 900f
        const val STEPPED_SPATIAL_SLOW_STIFFNESS = 450f
        const val STEPPED_HERO_STIFFNESS = 650f

        val Full = MotionTokens(reduced = false)
        val Reduced = MotionTokens(reduced = true)
        val Dot = MotionTokens(reduced = false, stepped = true)
        val DotReduced = MotionTokens(reduced = true, stepped = true)

        /** The shared instance for these flags (so the static local never changes identity for the same motion). */
        fun of(reduced: Boolean, stepped: Boolean): MotionTokens = when {
            stepped && reduced -> DotReduced
            stepped -> Dot
            reduced -> Reduced
            else -> Full
        }
    }
}

/**
 * Maps a fraction to `ceil(f * n) / n` (DESIGN-DOT 7.1): [n] equal steps, the first landing in the first frame, so a
 * ratchet never feels late. Instances for 2 to 8 steps are shared constants; there is no allocation per call.
 */
class StepEasing private constructor(val steps: Int) : Easing {
    override fun transform(fraction: Float): Float = when {
        fraction <= 0f -> 0f
        fraction >= 1f -> 1f
        else -> kotlin.math.ceil(fraction * steps) / steps
    }

    companion object {
        const val MIN_STEPS = 2
        const val MAX_STEPS = 8
        private val shared = Array(MAX_STEPS - MIN_STEPS + 1) { StepEasing(it + MIN_STEPS) }

        /** The shared easing for [steps], kept within 2 to 8 (outside it, stepped motion reads as dropped frames). */
        fun of(steps: Int): StepEasing = shared[steps.coerceIn(MIN_STEPS, MAX_STEPS) - MIN_STEPS]
    }
}

/**
 * Whether motion is reduced (design 7.10): SYSTEM follows the phone's "Remove animations" (animator duration scale
 * 0), REDUCED forces it, FULL ignores the phone for the app's own motion.
 */
fun reducedMotion(pref: MotionPref, systemAnimatorScale: Float): Boolean = when (pref) {
    MotionPref.SYSTEM -> systemAnimatorScale == 0f
    MotionPref.REDUCED -> true
    MotionPref.FULL -> false
}

val LocalMotion = staticCompositionLocalOf { MotionTokens.Full }

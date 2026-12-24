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
 */
@Immutable
class MotionTokens(val reduced: Boolean) {
    /** Small parts: check marks, pills, key presses, label width. */
    fun <T> spatialFast(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        if (reduced) snap() else spring(SPATIAL_FAST_DAMPING, SPATIAL_FAST_STIFFNESS, visibilityThreshold)

    /** Default movement and size: bar morph, sheets, tiles. */
    fun <T> spatial(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        if (reduced) snap() else spring(SPATIAL_DAMPING, SPATIAL_STIFFNESS, visibilityThreshold)

    /** Full-screen moves: viewer open and close. */
    fun <T> spatialSlow(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        if (reduced) snap() else spring(SPATIAL_DAMPING, SPATIAL_SLOW_STIFFNESS, visibilityThreshold)

    /** Shared-element bounds. Reduced motion replaces the flight with a cross-fade (use [effects] then). */
    fun <T> hero(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        if (reduced) snap() else spring(HERO_DAMPING, HERO_STIFFNESS, visibilityThreshold)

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

        val Full = MotionTokens(reduced = false)
        val Reduced = MotionTokens(reduced = true)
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

package com.markfoundry.gallery.ui.theme

import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** DESIGN-DOT 7.1: the stepped token values, the ratchet and its easing. */
class DotMotionTest {
    @Test
    fun stepEasingLandsTheFirstStepAtOnceAndMovesInEqualSteps() {
        val three = StepEasing.of(3)
        assertEquals(0f, three.transform(0f))
        assertEquals(1f / 3, three.transform(0.01f), 1e-6f)
        assertEquals(1f / 3, three.transform(1f / 3), 1e-6f)
        assertEquals(2f / 3, three.transform(0.34f), 1e-6f)
        assertEquals(1f, three.transform(0.9f))
        assertEquals(1f, three.transform(1f))
        // Every value is one of n + 1 levels.
        for (n in 2..8) {
            val e = StepEasing.of(n)
            val levels = (0..1000).map { e.transform(it / 1000f) }.toSet()
            assertEquals("n = $n", n + 1, levels.size)
        }
    }

    @Test
    fun stepEasingsAreSharedAndClamped() {
        assertSame(StepEasing.of(5), StepEasing.of(5))
        assertEquals(2, StepEasing.of(1).steps)
        assertEquals(8, StepEasing.of(20).steps)
    }

    @Test
    fun theRatchetIsASteppedTweenInDotASpringElseAndASnapWhenReduced() {
        val r = MotionTokens.Dot.ratchet<Float>(5, 120)
        assertTrue(r is TweenSpec<*>)
        r as TweenSpec<Float>
        assertEquals(120, r.durationMillis)
        assertSame(StepEasing.of(5), r.easing)
        assertTrue(MotionTokens.Full.ratchet<Float>(5, 120) is SpringSpec<*>)
        assertTrue(MotionTokens.DotReduced.ratchet<Float>(5, 120) is SnapSpec<*>)
        assertTrue(MotionTokens.Reduced.ratchet<Float>(5, 120) is SnapSpec<*>)
    }

    @Test
    fun steppedSpringsAreCriticallyDampedWithTheDesignsStiffness() {
        val m = MotionTokens.Dot
        fun spring(s: Any) = s as SpringSpec<*>
        assertEquals(listOf(1f, 1f, 1f, 1f), listOf(m.spatialFast<Float>(), m.spatial<Float>(), m.spatialSlow<Float>(), m.hero<Float>()).map { spring(it).dampingRatio })
        assertEquals(listOf(3000f, 900f, 450f, 650f), listOf(m.spatialFast<Float>(), m.spatial<Float>(), m.spatialSlow<Float>(), m.hero<Float>()).map { spring(it).stiffness })
        // Standard keeps its values.
        assertEquals(0.85f, spring(MotionTokens.Full.spatialFast<Float>()).dampingRatio)
        assertEquals(380f, spring(MotionTokens.Full.spatial<Float>()).stiffness)
        // Fades are the same in both.
        assertEquals((MotionTokens.Full.effects<Float>() as TweenSpec).durationMillis, (MotionTokens.Dot.effects<Float>() as TweenSpec).durationMillis)
    }

    @Test
    fun theThemePicksSharedInstances() {
        assertSame(MotionTokens.Dot, MotionTokens.of(reduced = false, stepped = true))
        assertSame(MotionTokens.DotReduced, MotionTokens.of(reduced = true, stepped = true))
        assertSame(MotionTokens.Full, MotionTokens.of(reduced = false, stepped = false))
        assertSame(MotionTokens.Reduced, MotionTokens.of(reduced = true, stepped = false))
    }
}

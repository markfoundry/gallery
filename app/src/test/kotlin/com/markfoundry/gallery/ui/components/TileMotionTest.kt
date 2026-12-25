package com.markfoundry.gallery.ui.components

import androidx.compose.animation.core.tween
import androidx.compose.runtime.MonotonicFrameClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TileMotionTest {
    /** Frames 16 ms apart, as fast as the test runs. */
    private class TestClock : MonotonicFrameClock {
        private var t = 0L
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            yield()
            t += 16_000_000L
            return onFrame(t)
        }
    }

    private fun frames(block: suspend CoroutineScope.() -> Unit) = runBlocking(TestClock()) { block() }

    private suspend fun settle(vararg anims: TileFloat) {
        while (anims.any { it.running }) yield()
    }

    private val spec = tween<Float>(64)

    @Test
    fun startsNothingUntilTheTargetChanges() = frames {
        val f = TileFloat(1f)
        f.animateTo(1f, spec, this)
        assertFalse(f.running)
        assertEquals(1f, f.value)
        f.animateTo(0f, spec, this)
        assertTrue(f.running)
        settle(f)
        assertEquals(0f, f.value)
        assertEquals(0f, f.target)
    }

    @Test
    fun aNewTargetMidWayContinuesFromTheCurrentValue() = frames {
        val f = TileFloat(0f)
        f.animateTo(1f, spec, this)
        while (f.value == 0f) yield()
        val mid = f.value
        assertTrue(mid > 0f && mid < 1f)
        f.animateTo(0f, spec, this)
        yield()
        assertTrue("went back from $mid, not from 1", f.value <= mid)
        settle(f)
        assertEquals(0f, f.value)
    }

    @Test
    fun snapStopsTheAnimationAtTheValue() = frames {
        val f = TileFloat(0f)
        f.animateTo(1f, spec, this)
        f.snapTo(0.5f)
        assertFalse(f.running)
        yield()
        assertEquals(0.5f, f.value)
        f.onForgotten()
    }

    @Test
    fun pressShrinksOneTileAndReleaseSpringsItBack() = frames {
        val press = PressFeedback(this, scale = 0.9f).also { it.spec = spec }
        press.press(5L)
        while (press.scaleOf(5L) != 0.9f) yield()
        assertEquals(1f, press.scaleOf(6L))
        press.press(null)
        while (press.scaleOf(5L) != 1f) yield()
        assertEquals(1f, press.scaleOf(6L))
    }

    @Test
    fun aSecondPressLetsTheFirstSpringBackWhileTheNewOneShrinks() = frames {
        val press = PressFeedback(this, scale = 0.9f).also { it.spec = spec }
        press.press(5L)
        while (press.scaleOf(5L) != 0.9f) yield()
        press.press(6L)
        // The first is on its way back, not snapped to 1.
        assertEquals(0.9f, press.scaleOf(5L))
        while (press.scaleOf(5L) != 1f || press.scaleOf(6L) != 0.9f) yield()
        press.press(PressFeedback.NONE)
        while (press.scaleOf(6L) != 1f) yield()
    }

    @Test
    fun pressingTheTileThatIsSpringingBackCarriesOnFromWhereItIs() = frames {
        val press = PressFeedback(this, scale = 0.9f).also { it.spec = spec }
        press.press(5L)
        while (press.scaleOf(5L) != 0.9f) yield()
        press.press(null)
        while (press.scaleOf(5L) == 0.9f) yield()
        val back = press.scaleOf(5L)
        assertTrue(back > 0.9f && back < 1f)
        press.press(5L)
        assertEquals(back, press.scaleOf(5L))
        while (press.scaleOf(5L) != 0.9f) yield()
    }
}

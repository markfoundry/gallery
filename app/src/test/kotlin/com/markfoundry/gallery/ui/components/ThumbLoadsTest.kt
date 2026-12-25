package com.markfoundry.gallery.ui.components

import androidx.compose.runtime.MonotonicFrameClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbLoadsTest {
    /** Frames as fast as the test runs; [count] says how many have passed. */
    private class Frames : MonotonicFrameClock {
        var count = 0
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            yield()
            count++
            return onFrame(count * 16_000_000L)
        }
    }

    private fun frames(block: suspend CoroutineScope.(Frames) -> Unit) {
        val clock = Frames()
        runBlocking(clock) { block(clock) }
    }

    private suspend fun until(what: String, cond: () -> Boolean) {
        var i = 0
        while (!cond()) {
            yield()
            check(++i < 10_000) { "never: $what" }
        }
    }

    @Test
    fun nothingWaitsUntilAPause() = frames {
        val loads = ThumbLoads(this)
        assertFalse(loads.waits(0))
        assertFalse(loads.waits(10_000))
        loads.resume { 0..10 }
        assertFalse("resume without a pause does nothing", loads.waits(5))
    }

    @Test
    fun whilePausedEveryTileWaits() = frames {
        val loads = ThumbLoads(this)
        loads.pause()
        assertTrue(loads.waits(0))
        assertTrue(loads.waits(500))
    }

    @Test
    fun resumingOpensTheRowsOnScreenAFewPerFrameFromTheTop() = frames { clock ->
        val loads = ThumbLoads(this)
        loads.pause()
        loads.resume(perFrame = 6) { 100..129 }
        // The release frame lays out first: still all waiting.
        assertTrue(loads.waits(100))
        until("the first rows open") { !loads.waits(100) }
        val opened = clock.count
        assertFalse(loads.waits(105))
        assertTrue("later rows wait their turn", loads.waits(120))
        until("the ramp ends") { !loads.waits(5_000) }
        for (row in 100..129) assertFalse(loads.waits(row))
        assertTrue("five more frames for the other 24 rows", clock.count - opened in 4..6)
    }

    @Test
    fun movingAgainMidRampPausesEverythingAgain() = frames {
        val loads = ThumbLoads(this)
        loads.pause()
        loads.resume(perFrame = 2) { 0..40 }
        until("the first rows open") { !loads.waits(0) }
        loads.pause()
        assertTrue(loads.waits(0))
        repeat(20) { yield() }
        assertTrue("the cancelled ramp does not reopen anything", loads.waits(0))
        assertTrue(loads.waits(1_000))
    }

    @Test
    fun noRowsOnScreenStillEndsTheWait() = frames {
        val loads = ThumbLoads(this)
        loads.pause()
        loads.resume { null }
        until("the wait ends") { !loads.waits(0) }
    }
}

package com.markfoundry.gallery.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DutyCycleTest {
    @Test
    fun aUnitThatUsedMoreCpuThanItsShareSleepsTheDifference() {
        // 50 ms of CPU in 30 ms of wall time, allowed 0.4 core: the unit may take 125 ms in all, so 95 ms of sleep.
        val d = DutyCycle()
        assertEquals(95L, d.sleepAfter(cpuMs = 50, wallMs = 30, cores = 0.4f))
    }

    @Test
    fun theAverageOverManyUnitsIsTheBudget() {
        val d = DutyCycle()
        var cpu = 0L
        var wall = 0L
        repeat(200) {
            val work = 25L // ms of wall time, one core busy
            val sleep = d.sleepAfter(cpuMs = work, wallMs = work, cores = 0.4f)
            cpu += work
            wall += work + sleep
        }
        val cores = cpu.toDouble() / wall
        assertTrue("average $cores", cores in 0.38..0.41)
    }

    @Test
    fun smallDebtsAreCarriedInsteadOfSleptTenTimesATenth() {
        val d = DutyCycle(minSleepMs = 20)
        // Each unit owes 15 ms (10 ms of CPU, 0.4 core, so 25 ms of unit, 10 ms taken): below the minimum, carried.
        assertEquals(0L, d.sleepAfter(cpuMs = 10, wallMs = 10, cores = 0.4f))
        assertEquals(30L, d.sleepAfter(cpuMs = 10, wallMs = 10, cores = 0.4f))
    }

    @Test
    fun aUnitThatWaitedOnIoOwesNothingAndNeverBanksCredit() {
        val d = DutyCycle()
        // 2 ms of CPU in 400 ms of wall time (waiting for the media provider): no sleep.
        assertEquals(0L, d.sleepAfter(cpuMs = 2, wallMs = 400, cores = 0.4f))
        // And it does not let the next unit off: that one owes its full 95 ms.
        assertEquals(95L, d.sleepAfter(cpuMs = 50, wallMs = 30, cores = 0.4f))
    }

    @Test
    fun oneSleepIsCappedAndTheRestIsDropped() {
        val d = DutyCycle(maxSleepMs = 1_000)
        assertEquals(1_000L, d.sleepAfter(cpuMs = 100_000, wallMs = 100, cores = 0.4f))
        // Nothing left over from the capped debt.
        assertEquals(0L, d.sleepAfter(cpuMs = 0, wallMs = 10, cores = 0.4f))
    }

    @Test
    fun aSmallerBudgetSleepsLonger() {
        assertEquals(95L, DutyCycle().sleepAfter(50, 30, 0.4f))
        assertEquals(470L, DutyCycle().sleepAfter(50, 30, 0.1f))
        assertEquals(0L, DutyCycle().sleepAfter(50, 30, 2f))
    }

    @Test
    fun resetForgetsTheDebt() {
        val d = DutyCycle(minSleepMs = 20)
        d.sleepAfter(cpuMs = 10, wallMs = 10, cores = 0.4f)
        d.reset()
        assertEquals(0L, d.sleepAfter(cpuMs = 10, wallMs = 10, cores = 0.4f))
    }

    @Test
    fun backoffDoublesUpToItsCeilingAndStartsOverOnReset() {
        val b = Backoff(firstMs = 5_000, maxMs = 60_000)
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 40_000L, 60_000L, 60_000L), List(6) { b.next() })
        b.reset()
        assertEquals(5_000L, b.next())
    }

    @Test
    fun backoffCanContinueFromWhereAnEarlierRunStopped() {
        val b = Backoff(firstMs = 5_000, maxMs = 60_000, startMs = 20_000)
        assertEquals(20_000L, b.next())
        assertEquals(40_000L, b.next())
        // A start under the first step or over the ceiling is clamped.
        assertEquals(5_000L, Backoff(5_000, 60_000, startMs = 100).next())
        assertEquals(60_000L, Backoff(5_000, 60_000, startMs = 600_000).next())
    }
}

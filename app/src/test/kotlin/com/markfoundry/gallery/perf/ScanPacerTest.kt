package com.markfoundry.gallery.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanPacerTest {
    /** A fake world: time moves only when work happens or the pacer sleeps. */
    private class World {
        var t = 0L
        var cpu = 0L
        var state = DeviceState()
        var stop = false
        val sleeps = ArrayList<Long>()
        val reports = ArrayList<ScanCondition>()
        val paused = ArrayList<Pair<Reason, Long>>()
        fun work(wallMs: Long, cpuMs: Long = wallMs) {
            t += wallMs
            cpu += cpuMs
        }
    }

    private val auto = ScanJob("Smart search", JobPriority.AUTOMATIC)
    private val manual = ScanJob("Smart search", JobPriority.MANUAL)

    private fun pacer(w: World, job: ScanJob = auto, backoff: Backoff = Backoff(), onSleep: (World) -> Unit = {}) = ScanPacer(
        job = job,
        state = { w.state },
        now = { w.t },
        cpuMs = { w.cpu },
        sleep = { ms ->
            w.sleeps += ms
            w.t += ms
            onSleep(w)
        },
        shouldStop = { w.stop },
        report = { c, _ -> if (w.reports.lastOrNull() != c) w.reports += c },
        backoff = backoff,
    )

    private fun ScanPacer.betweenRecording(w: World) = between { r, ms -> w.paused += r to ms }

    @Test
    fun aBusyUnitIsFollowedByTheSleepThatKeepsTheAverageAtTheBudget() {
        val w = World()
        val p = pacer(w)
        p.begin()
        w.work(25)
        assertTrue(p.between())
        // 25 ms of one core at 0.4 core: the unit may take 62 ms, so 37 ms of sleep.
        assertEquals(37L, w.sleeps.sum())
        assertEquals(listOf<ScanCondition>(ScanCondition.Running), w.reports)
    }

    @Test
    fun overManyPhotosAnAutomaticScanAveragesFortyPercentOfACore() {
        val w = World()
        val p = pacer(w)
        p.begin()
        val start = w.t
        repeat(300) {
            w.work(wallMs = 30, cpuMs = 55) // two ONNX threads for most of the photo
            assertTrue(p.between())
        }
        val cores = w.cpu.toDouble() / (w.t - start)
        assertTrue("average $cores cores", cores in 0.38..0.41)
    }

    @Test
    fun aScanTheUserStartedMayUseMore() {
        fun total(job: ScanJob): Long {
            val w = World()
            val p = pacer(w, job)
            p.begin()
            repeat(100) {
                w.work(30)
                p.between()
            }
            return w.t
        }
        assertTrue(total(manual) < total(auto))
    }

    @Test
    fun aWarmPhonePausesUntilItCoolsAndEachWaitIsLongerThanTheLast() {
        val w = World()
        w.state = DeviceState(thermalStatus = Thermal.MODERATE)
        val p = pacer(w) { if (it.t >= 12_000) it.state = DeviceState() }
        p.begin()
        w.work(25)
        assertTrue(p.betweenRecording(w))
        // 5 s (still warm at 5 s), then 10 s (cool by 15 s), then the unit's own 37 ms of duty sleep.
        assertEquals(15_000L + 37L, w.sleeps.sum())
        assertEquals(listOf(ScanCondition.Paused(Reason.THERMAL), ScanCondition.Running), w.reports)
        // The callback runs at the start of each round with how long the pause has lasted so far.
        assertEquals(listOf(Reason.THERMAL to 0L, Reason.THERMAL to 5_000L), w.paused)
    }

    @Test
    fun theTimeSpentPausedIsNotCountedAsWorkOfTheNextPhoto() {
        val w = World()
        w.state = DeviceState(batterySaver = true)
        val p = pacer(w) { if (it.t >= 5_000) it.state = DeviceState() }
        p.begin()
        w.work(25)
        p.between()
        w.sleeps.clear()
        w.work(25)
        p.between()
        // 37 or 38 (a half millisecond is carried from the first photo): never the seconds spent paused.
        assertTrue("slept ${w.sleeps.sum()} ms", w.sleeps.sum() in 37L..38L)
    }

    @Test
    fun aStopDuringAPauseReturnsWithinOneSliceAndNeverHangs() {
        val w = World()
        w.state = DeviceState(thermalStatus = Thermal.CRITICAL)
        val p = pacer(w) { if (it.t >= 1_000) it.stop = true }
        p.begin()
        w.work(10)
        assertFalse(p.between())
        assertTrue("slept ${w.sleeps.sum()} ms", w.sleeps.sum() <= 1_000 + ScanPacer.SLICE_MS)
        assertTrue(w.sleeps.all { it <= ScanPacer.SLICE_MS })
    }

    @Test
    fun aStopRequestedBeforeAnythingReturnsAtOnceWithoutSleeping() {
        val w = World()
        w.stop = true
        val p = pacer(w)
        p.begin()
        w.work(25)
        assertFalse(p.between())
        assertTrue(w.sleeps.isEmpty())
    }

    @Test
    fun aStopDuringTheDutySleepEndsItEarly() {
        val w = World()
        val p = pacer(w, manual) { if (it.t >= 30) it.stop = true }
        p.begin()
        w.work(1_000, cpuMs = 1_000) // owes 250 ms of sleep at 0.8 core
        assertFalse(p.between())
        assertTrue(w.sleeps.sum() < 250)
    }

    @Test
    fun aFingerOnTheAppSlowsToATrickleAndReportsIt() {
        val w = World()
        w.state = DeviceState(appVisible = true, userInteracting = true)
        val p = pacer(w, manual)
        p.begin()
        w.work(wallMs = 30, cpuMs = 30)
        assertTrue(p.between())
        // 30 ms of CPU at 0.1 core: 300 ms per photo, 270 ms of sleep.
        assertEquals(270L, w.sleeps.sum())
        assertEquals(ScanCondition.Slowed(Reason.USING_APP), w.reports.last())
    }

    @Test
    fun theBackoffStartsOverOnceTheScanRanAgain() {
        val w = World()
        var coolAt = 12_000L
        w.state = DeviceState(thermalStatus = Thermal.SEVERE)
        val p = pacer(w) { if (it.t >= coolAt) it.state = DeviceState() }
        p.begin()
        w.work(10)
        p.between()
        // Warm again, cooling within 4 s: the first wait is the first step (5 s), not the next one (20 s).
        w.state = DeviceState(thermalStatus = Thermal.SEVERE)
        coolAt = w.t + 4_000
        w.sleeps.clear()
        w.work(10)
        p.between()
        assertTrue("waited ${w.sleeps.sum()} ms", w.sleeps.sum() in 5_000L..5_100L)
    }

    @Test
    fun aSavedBackoffContinuesWhereAnEarlierRunLeftOff() {
        val w = World()
        w.state = DeviceState(thermalStatus = Thermal.MODERATE)
        val p = pacer(w, backoff = Backoff(5_000, 60_000, startMs = 40_000)) { if (it.t >= 1_000) it.state = DeviceState() }
        p.begin()
        w.work(10)
        p.between()
        assertTrue("waited ${w.sleeps.sum()} ms", w.sleeps.sum() in 40_000L..40_100L)
    }

    @Test
    fun theReportCarriesTheBackoffStepSoItCanBeSaved() {
        val w = World()
        w.state = DeviceState(thermalStatus = Thermal.MODERATE)
        val steps = ArrayList<Long>()
        val p = ScanPacer(
            job = auto, state = { w.state }, now = { w.t }, cpuMs = { w.cpu },
            sleep = { ms ->
                w.t += ms
                if (w.t >= 12_000) w.state = DeviceState()
            },
            shouldStop = { false }, report = { _, backoffMs -> steps += backoffMs },
        )
        p.begin()
        w.work(10)
        p.between()
        // Paused with 5 s next, then 10 s, then running (0).
        assertEquals(listOf(5_000L, 10_000L, 0L), steps)
    }
}

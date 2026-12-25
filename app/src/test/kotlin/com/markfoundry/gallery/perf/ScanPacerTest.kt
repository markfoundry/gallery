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

    /** A screen the user opened: it waits for the phone in the process rather than giving up. */
    private val screen = ScanJob("Cleanup", JobPriority.USER)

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
        val p = pacer(w, screen) { if (it.t >= 12_000) it.state = DeviceState() }
        p.begin()
        w.work(60)
        assertTrue(p.betweenRecording(w))
        // 5 s (still warm at 5 s), then 10 s (cool by 15 s), then the unit's own duty sleep (0.6 core for a screen: 40 ms).
        assertTrue("slept ${w.sleeps.sum()} ms", w.sleeps.sum() in 15_039L..15_040L)
        assertEquals(listOf(ScanCondition.Paused(Reason.THERMAL), ScanCondition.Running), w.reports)
        // The callback runs at the start of each round with how long the pause has lasted so far.
        assertEquals(listOf(Reason.THERMAL to 0L, Reason.THERMAL to 5_000L), w.paused)
    }

    @Test
    fun theTimeSpentPausedIsNotCountedAsWorkOfTheNextPhoto() {
        val w = World()
        w.state = DeviceState(thermalStatus = Thermal.MODERATE)
        val p = pacer(w, screen) { if (it.t >= 5_000) it.state = DeviceState() }
        p.begin()
        w.work(60)
        p.between()
        w.sleeps.clear()
        w.work(60)
        p.between()
        // 40 or 41 (a fraction of a millisecond is carried from the first photo): never the seconds spent paused.
        assertTrue("slept ${w.sleeps.sum()} ms", w.sleeps.sum() in 39L..41L)
    }

    @Test
    fun aStopDuringAPauseReturnsWithinOneSliceAndNeverHangs() {
        val w = World()
        w.state = DeviceState(thermalStatus = Thermal.CRITICAL)
        val p = pacer(w, screen) { if (it.t >= 1_000) it.stop = true }
        p.begin()
        w.work(10)
        assertFalse(p.between())
        assertTrue("slept ${w.sleeps.sum()} ms", w.sleeps.sum() <= 1_000 + ScanPacer.PAUSED_SLICE_MS)
        assertTrue(w.sleeps.all { it <= ScanPacer.PAUSED_SLICE_MS })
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
        val p = pacer(w, screen) { if (it.t >= coolAt) it.state = DeviceState() }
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
        val p = pacer(w, screen, backoff = Backoff(5_000, 60_000, startMs = 40_000)) { if (it.t >= 1_000) it.state = DeviceState() }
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
            job = screen, state = { w.state }, now = { w.t }, cpuMs = { w.cpu },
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

    // --- An automatic pass never sleeps through a pause (docs/EFFICIENCY.md, "Pausing") ---

    @Test
    fun anAutomaticPassThatIsToldToPauseStopsAtOnceInsteadOfSleepingInsideTheJob() {
        val w = World()
        w.state = DeviceState(thermalStatus = Thermal.MODERATE)
        val p = pacer(w)
        p.begin()
        w.work(25)
        assertFalse(p.between())
        assertTrue("slept ${w.sleeps}", w.sleeps.isEmpty())
        assertEquals(Reason.THERMAL, p.deferredFor)
        assertEquals(listOf<ScanCondition>(ScanCondition.Paused(Reason.THERMAL)), w.reports)
    }

    @Test
    fun anAutomaticPassOnALowBatteryAlsoStopsAtOnce() {
        val w = World()
        w.state = DeviceState(charging = false, batteryPercent = 17)
        val p = pacer(w)
        p.begin()
        assertFalse(p.between())
        assertEquals(Reason.LOW_BATTERY, p.deferredFor)
        assertTrue(w.sleeps.isEmpty())
    }

    @Test
    fun aStopAskedForByTheCallerIsNotADeferral() {
        val w = World()
        w.stop = true
        val p = pacer(w)
        p.begin()
        assertFalse(p.between())
        assertEquals(null, p.deferredFor)
    }

    @Test
    fun anAutomaticPassThatWasDeferredRunsOnWhenThePhoneIsFineAgain() {
        val w = World()
        w.state = DeviceState(thermalStatus = Thermal.SEVERE)
        val p = pacer(w)
        p.begin()
        assertFalse(p.between())
        w.state = DeviceState()
        w.work(25)
        assertTrue(p.between())
        assertEquals(null, p.deferredFor)
    }

    @Test
    fun aScreenWaitsInOneSecondSlicesNotTenTimesASecond() {
        val w = World()
        w.state = DeviceState(thermalStatus = Thermal.MODERATE)
        val p = pacer(w, screen) { if (it.t >= 5_000) it.state = DeviceState() }
        p.begin()
        w.work(10)
        assertTrue(p.between())
        val paused = w.sleeps.filter { it > ScanPacer.SLICE_MS }
        assertEquals(5, paused.size)
        assertTrue(paused.all { it == ScanPacer.PAUSED_SLICE_MS })
    }

    @Test
    fun theTimeSpentPausedInTheProcessIsReportedSoTheRateCanLeaveItOut() {
        val w = World()
        w.state = DeviceState(thermalStatus = Thermal.MODERATE)
        val p = pacer(w, screen) { if (it.t >= 12_000) it.state = DeviceState() }
        p.begin()
        assertEquals(0L, p.pausedMs)
        w.work(10)
        p.between()
        assertEquals(15_000L, p.pausedMs)
    }

    @Test
    fun anAutomaticPassOnAHotPhoneDoesNotEvenStartSoNoModelIsOpenedToThenBePaused() {
        val w = World()
        w.state = DeviceState(thermalStatus = Thermal.SEVERE)
        val p = pacer(w)
        p.begin()
        assertFalse(p.mayStart())
        assertEquals(Reason.THERMAL, p.deferredFor)
        assertEquals(listOf<ScanCondition>(ScanCondition.Paused(Reason.THERMAL)), w.reports)
        assertTrue(w.sleeps.isEmpty())
        w.state = DeviceState()
        assertTrue(p.mayStart())
        assertEquals(null, p.deferredFor)
    }

    @Test
    fun aScreenScanAlwaysStartsAndWaitsInTheProcessInstead() {
        val w = World()
        w.state = DeviceState(thermalStatus = Thermal.SEVERE)
        val p = pacer(w, screen)
        assertTrue(p.mayStart())
        assertEquals(null, p.deferredFor)
        assertTrue(w.reports.isEmpty())
    }

    // --- GuardedPacing: the decorator Perf puts around every pacer (it once hid deferredFor) ---

    @Test
    fun theGuardedPacerAnswersEverythingTheRealOneDoes() {
        val w = World()
        w.state = DeviceState(thermalStatus = Thermal.SEVERE)
        val inner = pacer(w)
        inner.begin()
        var guarded = 0
        val p = GuardedPacing(inner) { guarded++ }
        assertFalse(p.mayStart())
        assertEquals("a deferral must be visible through the decorator", Reason.THERMAL, p.deferredFor)
        w.state = DeviceState()
        assertTrue(p.mayStart())
        assertEquals(null, p.deferredFor)
        w.work(30)
        assertTrue(p.between())
        assertEquals("the guard runs before every wait", 1, guarded)
        // The paused time of a screen scan is visible through it too.
        val w2 = World()
        w2.state = DeviceState(thermalStatus = Thermal.MODERATE)
        val screenPacer = pacer(w2, screen) { if (it.t >= 5_000) it.state = DeviceState() }
        screenPacer.begin()
        val q = GuardedPacing(screenPacer) { }
        w2.work(30)
        assertTrue(q.between())
        assertEquals(5_000L, q.pausedMs)
        w2.state = DeviceState(thermalStatus = Thermal.SEVERE)
        val auto2 = pacer(w2)
        assertFalse(GuardedPacing(auto2) { }.also { auto2.begin() }.between())
        assertEquals(Reason.THERMAL, GuardedPacing(auto2) { }.deferredFor)
    }

    @Test
    fun aGuardThatThrowsStopsTheWaitBeforeAnythingSleeps() {
        val w = World()
        val p = GuardedPacing(pacer(w)) { error("main thread") }
        try {
            p.between()
            org.junit.Assert.fail("the guard must run first")
        } catch (_: IllegalStateException) {
        }
        assertTrue(w.sleeps.isEmpty())
    }
}

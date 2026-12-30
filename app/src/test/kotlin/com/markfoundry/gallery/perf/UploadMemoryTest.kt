package com.markfoundry.gallery.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The memory rule of light work (the cloud backup's uploads, [MemoryRule.LIGHT]) next to the scanners' ([MemoryRule.SCAN]). The numbers are the
 * owner's S24 log: the system's own threshold 390 MB, the critical line 780 MB, 1.5 GB available and swap at 92 to 99% all day (RAM Plus).
 */
class UploadMemoryTest {
    private val mb = 1024L * 1024
    private val gb = 1024L * mb

    private fun s24(availMb: Long, swapUsedPercent: Int = 0, low: Boolean = false) = MemorySample(
        totalBytes = 7_100 * mb, availBytes = availMb * mb, thresholdBytes = 390 * mb, lowMemory = low,
        swapTotalBytes = 4 * gb, swapFreeBytes = 4 * gb * (100 - swapUsedPercent) / 100,
    )

    /** What the S24's log says it had when uploads paused ("pause: why=memory ...", "deferred: nothing was started ..."): available MB and swap used. */
    private val logged = listOf(1_482L to 94, 1_540L to 96, 1_551L to 97, 1_585L to 99, 1_540L to 92, 1_585L to 92)

    @Test
    fun theLineIsTheLogsLine() {
        assertEquals(780 * mb, MemoryPolicy.criticalLine(s24(availMb = 1_482)))
    }

    @Test
    fun swapAloneIsNoShortageForUploadsOnAnyOfTheLoggedSamples() {
        for ((avail, swap) in logged) {
            val sample = s24(avail, swap)
            assertNotEquals("uploads at $avail MB, swap $swap%", MemoryPressure.CRITICAL, MemoryPolicy.pressure(sample, rule = MemoryRule.LIGHT))
            assertTrue("swap is what narrows them at $avail MB, swap $swap%", MemoryPolicy.swapSqueezed(sample))
        }
    }

    @Test
    fun theScannersKeepTheirStricterReadingOfTheSameSamples() {
        // 1,482 to 1,551 MB are under twice the line with swap over 90%: critical, as before. 1,585 is over twice the line: only squeezed.
        for ((avail, swap) in logged) {
            val expected = if (avail < 1_560) MemoryPressure.CRITICAL else MemoryPressure.ELEVATED
            assertEquals("scan at $avail MB, swap $swap%", expected, MemoryPolicy.pressure(s24(avail, swap)))
            assertEquals("scan, said out loud, at $avail MB, swap $swap%", expected, MemoryPolicy.pressure(s24(avail, swap), rule = MemoryRule.SCAN))
        }
    }

    @Test
    fun withoutSwapTheTwoRulesAgreeOnEverySampleSoRealLowMemoryStopsUploadsAsItDid() {
        val trims = listOf(0, MemoryPolicy.TRIM_RUNNING_MODERATE, MemoryPolicy.TRIM_RUNNING_LOW, MemoryPolicy.TRIM_RUNNING_CRITICAL, MemoryPolicy.TRIM_UI_HIDDEN, MemoryPolicy.TRIM_COMPLETE)
        for (avail in listOf(100L, 500L, 779L, 780L, 1_000L, 1_559L, 1_560L, 3_000L)) {
            for (low in listOf(false, true)) {
                for (trim in trims) {
                    val sample = s24(avail, swapUsedPercent = 0, low = low)
                    assertEquals("avail $avail, low $low, trim $trim", MemoryPolicy.pressure(sample, trim), MemoryPolicy.pressure(sample, trim, MemoryRule.LIGHT))
                }
            }
        }
    }

    @Test
    fun realShortageStopsUploadsWhateverTheSwapSays() {
        for (swap in listOf(0, 50, 95)) {
            assertEquals("the system's flag, swap $swap%", MemoryPressure.CRITICAL, MemoryPolicy.pressure(s24(3_000, swap, low = true), rule = MemoryRule.LIGHT))
            assertEquals("500 MB, swap $swap%", MemoryPressure.CRITICAL, MemoryPolicy.pressure(s24(500, swap), rule = MemoryRule.LIGHT))
            for (trim in listOf(MemoryPolicy.TRIM_RUNNING_LOW, MemoryPolicy.TRIM_RUNNING_CRITICAL)) {
                assertEquals("trim $trim, swap $swap%", MemoryPressure.CRITICAL, MemoryPolicy.pressure(s24(3_000, swap), trim, MemoryRule.LIGHT))
            }
        }
    }

    @Test
    fun swapNarrowsOnlyWhileTheAvailableMemoryIsUnderThreeLinesAndGoesWhenItEnds() {
        assertTrue(MemoryPolicy.swapSqueezed(s24(2_339, 86)))
        assertFalse("three lines (2,340 MB) of room", MemoryPolicy.swapSqueezed(s24(2_340, 99)))
        assertFalse("swap under 85%", MemoryPolicy.swapSqueezed(s24(1_500, 84)))
        assertFalse("a tiny swap file proves nothing", MemoryPolicy.swapSqueezed(s24(1_500).copy(swapTotalBytes = 64 * mb, swapFreeBytes = 1 * mb)))
        assertFalse("no swap", MemoryPolicy.swapSqueezed(s24(1_500).copy(swapTotalBytes = 0, swapFreeBytes = 0)))
    }

    // --- Hysteresis: each rule has a judge of its own ---

    @Test
    fun aRunThatStoppedForRealLowMemoryResumesAtOneAndAHalfLinesTwiceWhateverTheSwapIs() {
        val j = MemoryJudge(MemoryRule.LIGHT)
        assertEquals(MemoryPressure.CRITICAL, j.judge(s24(500, 95)))
        // 1,170 MB is 1.5 lines. Under it, still stopped; over it, one sample is not enough and the second lets go.
        assertEquals(MemoryPressure.CRITICAL, j.judge(s24(1_169, 95)))
        assertEquals(MemoryPressure.CRITICAL, j.judge(s24(1_300, 95)))
        assertNotEquals(MemoryPressure.CRITICAL, j.judge(s24(1_300, 95)))
    }

    @Test
    fun theScannersStillNeedTwiceTheRecoveryWhileSwapIsNearlyFull() {
        val j = MemoryJudge()
        assertEquals(MemoryPressure.CRITICAL, j.judge(s24(500, 95)))
        // 2 x 1.5 lines = 2,340 MB while swap is over 90%.
        repeat(3) { assertEquals(MemoryPressure.CRITICAL, j.judge(s24(1_585, 95))) }
        assertEquals(MemoryPressure.CRITICAL, j.judge(s24(2_339, 95)))
        assertEquals(MemoryPressure.CRITICAL, j.judge(s24(2_340, 95)))
        assertNotEquals(MemoryPressure.CRITICAL, j.judge(s24(2_340, 95)))
    }

    @Test
    fun theTwoJudgesAreFedTheSameSamplesAndKeepTheirOwnLatch() {
        val judges = MemoryJudges()
        for ((avail, swap) in logged) {
            val reading = judges.judge(s24(avail, swap))
            assertEquals("scan at $avail MB, swap $swap%", MemoryPressure.CRITICAL, reading.scan)
            assertNotEquals("uploads at $avail MB, swap $swap%", MemoryPressure.CRITICAL, reading.light)
            assertTrue(reading.swapSqueezed)
        }
    }

    @Test
    fun aRealStopLatchesTheUploadsAndOnlyTheirOwnRecoveryLineLetsGo() {
        val judges = MemoryJudges()
        assertEquals(MemoryPressure.CRITICAL, judges.judge(s24(500, 95)).light)
        assertEquals(MemoryPressure.CRITICAL, judges.judge(s24(1_300, 95)).light)
        val back = judges.judge(s24(1_300, 95))
        assertNotEquals(MemoryPressure.CRITICAL, back.light)
        assertEquals("the scanners are held: swap over 90% with under two lines free", MemoryPressure.CRITICAL, back.scan)
    }

    // --- A reading that could not be taken never widens the uploads ---

    @Test
    fun swapThatCouldNotBeReadKeepsTheNarrowingTheLastReadingHad() {
        val judges = MemoryJudges()
        assertFalse("nothing known yet: the usual count", judges.judge(s24(3_000, 0), swapKnown = false).swapSqueezed)
        assertTrue(judges.judge(s24(1_482, 94)).swapSqueezed)
        // /proc/meminfo is unreadable: the sample says swap 0, and that is not "swap is fine".
        assertTrue(judges.judge(s24(1_482, 0), swapKnown = false).swapSqueezed)
        assertTrue(judges.judge(s24(3_000, 0), swapKnown = false).swapSqueezed)
        // A reading that does know says so, and the count goes up.
        assertFalse(judges.judge(s24(3_000, 0)).swapSqueezed)
        assertFalse(judges.judge(s24(1_482, 0), swapKnown = false).swapSqueezed)
    }

    @Test
    fun aMemoryThatCouldNotBeReadAtAllIsNothingShortAsBeforeAndKeepsTheNarrowing() {
        val judges = MemoryJudges()
        assertEquals(MemoryReading(MemoryPressure.NONE, MemoryPressure.NONE, false), judges.unreadable())
        judges.judge(s24(1_482, 94))
        assertEquals(MemoryReading(MemoryPressure.NONE, MemoryPressure.NONE, true), judges.unreadable())
        judges.judge(s24(3_000, 0))
        assertEquals(MemoryReading(MemoryPressure.NONE, MemoryPressure.NONE, false), judges.unreadable())
    }

    @Test
    fun theLogSaysUnreadableAfterAFailedReadAndNeverTheLastGoodNumbersAsIfCurrent() {
        val good = s24(1_482, 94)
        assertNull("before any reading", MemoryPolicy.describeLast(null, 0, readFailed = false))
        assertEquals(MemoryPolicy.describe(good, 15), MemoryPolicy.describeLast(good, 15, readFailed = false))
        assertEquals("memory=unreadable", MemoryPolicy.describeLast(good, 15, readFailed = true))
        assertEquals("memory=unreadable", MemoryPolicy.describeLast(null, 0, readFailed = true))
        assertTrue("a line that says it has the shape of the others", Regex("""[a-z]+: [A-Za-z0-9_=/.:, ]+""").matches("uploads: limit=1 of 3 ${MemoryPolicy.UNREADABLE}"))
    }
}

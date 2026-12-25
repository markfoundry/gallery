package com.markfoundry.gallery.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MemoryPolicyTest {
    private val mb = 1024L * 1024
    private val gb = 1024L * mb

    /** The owner's S24 (7.1 GB) with the system's own low-memory line at 500 MB. */
    private fun s24(availMb: Long, swapUsedPercent: Int = 0, low: Boolean = false) = MemorySample(
        totalBytes = 7_100 * mb, availBytes = availMb * mb, thresholdBytes = 500 * mb, lowMemory = low,
        swapTotalBytes = 4 * gb, swapFreeBytes = 4 * gb * (100 - swapUsedPercent) / 100,
    )

    @Test
    fun plentyOfFreeMemoryIsNoPressure() {
        assertEquals(MemoryPressure.NONE, MemoryPolicy.pressure(s24(availMb = 3_000)))
    }

    @Test
    fun theSystemsOwnLowMemoryFlagPausesWhateverTheNumbersSay() {
        assertEquals(MemoryPressure.CRITICAL, MemoryPolicy.pressure(s24(availMb = 3_000, low = true)))
    }

    @Test
    fun underTwiceTheSystemsLineOrAFifteenthOfTheRamIsCriticalAndTwiceThatIsSqueezed() {
        // Critical below max(2 x 500 MB, 10% of 7,100 MB) = 1,000 MB; squeezed below 2,000 MB.
        assertEquals(MemoryPressure.CRITICAL, MemoryPolicy.pressure(s24(availMb = 900)))
        assertEquals(MemoryPressure.ELEVATED, MemoryPolicy.pressure(s24(availMb = 1_000)))
        // The owner's phone while Android was killing other apps: 1.7 GB available.
        assertEquals(MemoryPressure.ELEVATED, MemoryPolicy.pressure(s24(availMb = 1_700)))
        assertEquals(MemoryPressure.NONE, MemoryPolicy.pressure(s24(availMb = 2_000)))
    }

    @Test
    fun aSmallPhoneUsesTenPercentOfItsRamWhenTheSystemsLineIsLower() {
        val small = MemorySample(totalBytes = 2_500 * mb, availBytes = 240 * mb, thresholdBytes = 100 * mb, lowMemory = false)
        assertEquals(MemoryPressure.CRITICAL, MemoryPolicy.pressure(small)) // < max(200, 250)
        assertEquals(MemoryPressure.ELEVATED, MemoryPolicy.pressure(small.copy(availBytes = 400 * mb)))
        assertEquals(MemoryPressure.NONE, MemoryPolicy.pressure(small.copy(availBytes = 1_100 * mb)))
    }

    @Test
    fun aNearlyFullSwapSlowsAScanButNeverPausesIt() {
        // Swap at 93% (the owner's phone): available memory alone looks fine, but every page the scan needs costs a swap.
        assertEquals(MemoryPressure.ELEVATED, MemoryPolicy.pressure(s24(availMb = 3_000, swapUsedPercent = 93)))
        assertEquals(MemoryPressure.NONE, MemoryPolicy.pressure(s24(availMb = 3_000, swapUsedPercent = 60)))
        // A tiny swap file proves nothing.
        val tiny = s24(availMb = 3_000).copy(swapTotalBytes = 64 * mb, swapFreeBytes = 1 * mb)
        assertEquals(MemoryPressure.NONE, MemoryPolicy.pressure(tiny))
    }

    @Test
    fun trimSignalsFromTheSystemRaiseThePressure() {
        val fine = s24(availMb = 3_000)
        assertEquals(MemoryPressure.NONE, MemoryPolicy.pressure(fine, trimLevel = 0))
        assertEquals(MemoryPressure.ELEVATED, MemoryPolicy.pressure(fine, trimLevel = MemoryPolicy.TRIM_RUNNING_MODERATE))
        assertEquals(MemoryPressure.CRITICAL, MemoryPolicy.pressure(fine, trimLevel = MemoryPolicy.TRIM_RUNNING_LOW))
        assertEquals(MemoryPressure.CRITICAL, MemoryPolicy.pressure(fine, trimLevel = MemoryPolicy.TRIM_RUNNING_CRITICAL))
        // The user leaving the app is not a shortage.
        assertEquals(MemoryPressure.NONE, MemoryPolicy.pressure(fine, trimLevel = MemoryPolicy.TRIM_UI_HIDDEN))
        for (level in listOf(MemoryPolicy.TRIM_BACKGROUND, MemoryPolicy.TRIM_MODERATE, MemoryPolicy.TRIM_COMPLETE)) {
            assertEquals("level $level", MemoryPressure.CRITICAL, MemoryPolicy.pressure(fine, trimLevel = level))
        }
    }

    @Test
    fun theWorstSignalWins() {
        assertEquals(MemoryPressure.CRITICAL, MemoryPolicy.pressure(s24(availMb = 1_700, swapUsedPercent = 95), trimLevel = MemoryPolicy.TRIM_RUNNING_LOW))
        assertEquals(MemoryPressure.ELEVATED, MemoryPolicy.pressure(s24(availMb = 3_000), trimLevel = MemoryPolicy.TRIM_RUNNING_MODERATE))
    }

    @Test
    fun trimIsRemembered_untilItIsOldAndAMilderOneDoesNotHideAWorseOne() {
        val t = TrimTracker(holdMs = 60_000)
        assertEquals(0, t.level(nowMs = 0))
        t.onTrim(MemoryPolicy.TRIM_RUNNING_LOW, nowMs = 1_000)
        assertEquals(MemoryPolicy.TRIM_RUNNING_LOW, t.level(nowMs = 30_000))
        // A later "UI hidden" is not a milder state of the same shortage: the shortage is still on record.
        t.onTrim(MemoryPolicy.TRIM_UI_HIDDEN, nowMs = 31_000)
        assertEquals(MemoryPolicy.TRIM_RUNNING_LOW, t.level(nowMs = 32_000))
        assertEquals(0, t.level(nowMs = 61_001))
        // After the hold, anything new is taken.
        t.onTrim(MemoryPolicy.TRIM_RUNNING_MODERATE, nowMs = 70_000)
        assertEquals(MemoryPolicy.TRIM_RUNNING_MODERATE, t.level(nowMs = 71_000))
    }

    @Test
    fun procMeminfoIsParsedInKilobytes() {
        val text = """
            MemTotal:        2531992 kB
            MemFree:          291396 kB
            MemAvailable:    1103916 kB
            Buffers:           20000 kB
            SwapTotal:       1048572 kB
            SwapFree:         524286 kB
        """.trimIndent()
        val m = MemoryPolicy.parseMeminfo(text)!!
        assertEquals(2531992L * 1024, m.totalBytes)
        assertEquals(1103916L * 1024, m.availBytes)
        assertEquals(1048572L * 1024, m.swapTotalBytes)
        assertEquals(524286L * 1024, m.swapFreeBytes)
    }

    @Test
    fun aMeminfoWithoutTheFieldsWeNeedIsNotGuessedAt() {
        assertNull(MemoryPolicy.parseMeminfo(""))
        assertNull(MemoryPolicy.parseMeminfo("MemTotal: abc kB\nMemAvailable: 5 kB"))
        // No swap lines (some kernels): swap is simply zero.
        val m = MemoryPolicy.parseMeminfo("MemTotal: 1000 kB\nMemAvailable: 500 kB")!!
        assertEquals(0L, m.swapTotalBytes)
    }
}

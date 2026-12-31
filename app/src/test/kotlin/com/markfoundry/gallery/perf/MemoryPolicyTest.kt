package com.markfoundry.gallery.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun theLogSaysTheNumbersAPauseForMemoryWasDecidedOn() {
        // The owner's phone while Android was killing apps: 1,700 MB available, the system's line at 500 MB (ours at 1,000 MB), swap 93% full.
        assertEquals("availMb=1700 thresholdMb=500 lineMb=1000 swapUsedPct=93.0 systemLow=no trimLevel=0", MemoryPolicy.describe(swapMb(1_700, 3_720)))
        // A pause that came from Android's trim alone has healthy numbers and says which level it was.
        assertEquals("availMb=3000 thresholdMb=500 lineMb=1000 swapUsedPct=0.0 systemLow=no trimLevel=15", MemoryPolicy.describe(s24(availMb = 3_000), trimLevel = MemoryPolicy.TRIM_RUNNING_CRITICAL))
        // No swap to speak of reads 0%, and the system's own flag is said.
        val noSwap = MemoryPolicy.describe(s24(availMb = 300, low = true).copy(swapTotalBytes = 0, swapFreeBytes = 0))
        assertEquals("availMb=300 thresholdMb=500 lineMb=1000 swapUsedPct=0.0 systemLow=yes trimLevel=0", noSwap)
    }

    /** [s24] with [usedMb] of a 4,000 MB swap in use: 3,600 is 90% to the bit. */
    private fun swapMb(availMb: Long, usedMb: Long) = s24(availMb).copy(swapTotalBytes = 4_000 * mb, swapFreeBytes = (4_000 - usedMb) * mb)

    @Test
    fun theLogSaysSwapToATenthRoundedUpSoOverNinetyNeverReadsAsNinety() {
        // The rules ask "over 90%" (and "over 85%"): a whole number cut short said 90 for 90.4, on a line that says the uploads were narrowed for it.
        fun said(usedMb: Long) = Regex("swapUsedPct=(\\S+)").find(MemoryPolicy.describe(swapMb(1_500, usedMb)))!!.groupValues[1]
        assertEquals("exactly 90%: not over it", "90.0", said(3_600))
        assertEquals("a megabyte over 90% reads as over 90", "90.1", said(3_601))
        assertEquals("90.4", said(3_616))
        assertEquals("90.5", said(3_617))
        assertEquals("a megabyte under 90% does not read as over it", "90.0", said(3_599))
        assertEquals("85.0", said(3_400))
        assertEquals("85.1", said(3_401))
        assertEquals("100.0", said(4_000))
        assertEquals("0.0", said(0))
        // What is printed as over 90 is what narrows the uploads, and the other way round.
        for (used in listOf(3_590L, 3_599L, 3_600L, 3_601L, 3_640L)) {
            assertEquals("used $used MB", MemoryPolicy.swapSqueezed(swapMb(1_500, used)), said(used).toDouble() > 90.0)
        }
        assertEquals("a swap too small to mean anything reads 0, as the rule reads it", "0.0", Regex("swapUsedPct=(\\S+)").find(MemoryPolicy.describe(s24(1_500).copy(swapTotalBytes = 64 * mb, swapFreeBytes = 1 * mb)))!!.groupValues[1])
    }

    @Test
    fun plentyOfFreeMemoryIsNoPressure() {
        assertEquals(MemoryPressure.NONE, MemoryPolicy.pressure(s24(availMb = 3_000)))
    }

    @Test
    fun theSystemsOwnLowMemoryFlagPausesWhateverTheNumbersSay() {
        assertEquals(MemoryPressure.CRITICAL, MemoryPolicy.pressure(s24(availMb = 3_000, low = true)))
    }

    @Test
    fun underTwiceTheSystemsLineOrATenthOfTheRamIsCriticalAndTwiceThatIsSqueezed() {
        // Critical below max(2 x 500 MB, 10% of 7,100 MB) = 1,000 MB; squeezed below 2,000 MB.
        assertEquals(MemoryPressure.CRITICAL, MemoryPolicy.pressure(s24(availMb = 900)))
        assertEquals(MemoryPressure.ELEVATED, MemoryPolicy.pressure(s24(availMb = 1_000)))
        assertEquals(MemoryPressure.ELEVATED, MemoryPolicy.pressure(s24(availMb = 1_700)))
        assertEquals(MemoryPressure.NONE, MemoryPolicy.pressure(s24(availMb = 2_000)))
    }

    @Test
    fun theOwnersPhoneWhileAndroidKilledOtherAppsIsCriticalSoAScanStepsAside() {
        // 1.7 GB "available" with swap 93% full: there is no swap left to absorb the next page, so the kernel kills apps.
        assertEquals(MemoryPressure.CRITICAL, MemoryPolicy.pressure(s24(availMb = 1_700, swapUsedPercent = 93)))
    }

    @Test
    fun aSamsungThatLivesAtNinetyPercentSwapWithPlentyFreeIsNotSlowedForIt() {
        // Swap fullness alone is no signal: this phone sits there all day.
        assertEquals(MemoryPressure.NONE, MemoryPolicy.pressure(s24(availMb = 3_200, swapUsedPercent = 93)))
        assertEquals(MemoryPressure.NONE, MemoryPolicy.pressure(s24(availMb = 6_000, swapUsedPercent = 99)))
        assertEquals(MemoryPressure.NONE, MemoryPolicy.pressure(s24(availMb = 3_200, swapUsedPercent = 60)))
    }

    @Test
    fun aFullSwapWidensTheSqueezedBandButOnlyTogetherWithLessFreeMemory() {
        // Swap over 85%: squeezed below three times the line (3,000 MB) instead of two.
        assertEquals(MemoryPressure.ELEVATED, MemoryPolicy.pressure(s24(availMb = 2_500, swapUsedPercent = 88)))
        assertEquals(MemoryPressure.NONE, MemoryPolicy.pressure(s24(availMb = 2_500, swapUsedPercent = 70)))
        // A tiny swap file proves nothing.
        val tiny = s24(availMb = 2_500).copy(swapTotalBytes = 64 * mb, swapFreeBytes = 1 * mb)
        assertEquals(MemoryPressure.NONE, MemoryPolicy.pressure(tiny))
    }

    @Test
    fun aSmallPhoneUsesTenPercentOfItsRamWhenTheSystemsLineIsLower() {
        val small = MemorySample(totalBytes = 2_500 * mb, availBytes = 240 * mb, thresholdBytes = 100 * mb, lowMemory = false)
        assertEquals(MemoryPressure.CRITICAL, MemoryPolicy.pressure(small)) // < max(200, 250)
        assertEquals(MemoryPressure.ELEVATED, MemoryPolicy.pressure(small.copy(availBytes = 400 * mb)))
        assertEquals(MemoryPressure.NONE, MemoryPolicy.pressure(small.copy(availBytes = 1_100 * mb)))
    }

    // --- Trim levels: only the RUNNING_* ones are pressure, and Android 14+ no longer sends them ---

    @Test
    fun theRunningTrimSignalsOlderAndroidSendsRaiseThePressure() {
        val fine = s24(availMb = 3_200)
        assertEquals(MemoryPressure.NONE, MemoryPolicy.pressure(fine, trimLevel = 0))
        assertEquals(MemoryPressure.ELEVATED, MemoryPolicy.pressure(fine, trimLevel = MemoryPolicy.TRIM_RUNNING_MODERATE))
        assertEquals(MemoryPressure.CRITICAL, MemoryPolicy.pressure(fine, trimLevel = MemoryPolicy.TRIM_RUNNING_LOW))
        assertEquals(MemoryPressure.CRITICAL, MemoryPolicy.pressure(fine, trimLevel = MemoryPolicy.TRIM_RUNNING_CRITICAL))
    }

    @Test
    fun theUserLeavingTheAppOrTheProcessMovingDownTheCachedListIsNotAShortage() {
        // On Android 14 to 17 these two are the only trim levels delivered. They say what the user did, not what memory is.
        val fine = s24(availMb = 3_200)
        for (level in listOf(MemoryPolicy.TRIM_UI_HIDDEN, MemoryPolicy.TRIM_BACKGROUND, MemoryPolicy.TRIM_MODERATE, MemoryPolicy.TRIM_COMPLETE)) {
            assertEquals("level $level", MemoryPressure.NONE, MemoryPolicy.pressure(fine, trimLevel = level))
            assertEquals("level $level", 0, MemoryPolicy.rank(level))
            assertTrue("level $level", MemoryPolicy.isLifecycleTrim(level))
        }
        assertFalse(MemoryPolicy.isLifecycleTrim(MemoryPolicy.TRIM_RUNNING_LOW))
    }

    /**
     * Android 14 and later send only UI_HIDDEN and BACKGROUND, and a process a job keeps alive never gets BACKGROUND: the
     * thumbnail cache (18% of the memory class) and the face crops waited for it and stayed full for hours.
     */
    @Test
    fun thePictureCachesShrinkWhenTheAppLeavesTheScreenAndEmptyBeyondThat() {
        assertEquals(0.25, MemoryPolicy.cacheShare(MemoryPolicy.TRIM_UI_HIDDEN), 0.0)
        for (level in listOf(MemoryPolicy.TRIM_BACKGROUND, MemoryPolicy.TRIM_MODERATE, MemoryPolicy.TRIM_COMPLETE, MemoryPolicy.TRIM_RUNNING_LOW, MemoryPolicy.TRIM_RUNNING_CRITICAL)) {
            assertEquals("level $level", 0.0, MemoryPolicy.cacheShare(level), 0.0)
        }
        // No trim, and the mildest signal of older Android: the caches stay as they are.
        for (level in listOf(0, MemoryPolicy.TRIM_RUNNING_MODERATE)) assertEquals("level $level", 1.0, MemoryPolicy.cacheShare(level), 0.0)
    }

    @Test
    fun theAppTrimsBothPictureCachesByThatShare() {
        val app = java.io.File("src/main/kotlin/com/markfoundry/gallery/GalleryApp.kt").readText()
        val trim = app.substring(app.indexOf("override fun onTrimMemory(")).substringBefore("\n    }")
        assertTrue(trim, trim.contains("val share = MemoryPolicy.cacheShare(level)"))
        assertTrue(trim, trim.contains("FaceCrops.trim(share)"))
        assertTrue(trim, trim.contains("cache.clear()") && trim.contains("cache.trimToSize((cache.maxSize * share).toLong())"))
        // A process that never drew does not build an image loader just to empty it.
        assertTrue(trim, trim.contains("if (!loaderBuilt) return"))
    }

    @Test
    fun theWorstSignalWins() {
        assertEquals(MemoryPressure.CRITICAL, MemoryPolicy.pressure(s24(availMb = 1_700, swapUsedPercent = 95), trimLevel = MemoryPolicy.TRIM_RUNNING_LOW))
        assertEquals(MemoryPressure.ELEVATED, MemoryPolicy.pressure(s24(availMb = 3_200), trimLevel = MemoryPolicy.TRIM_RUNNING_MODERATE))
    }

    @Test
    fun trimIsRemembered_untilItIsOldAndAMilderOneDoesNotHideAWorseOne() {
        val t = TrimTracker(holdMs = 60_000)
        assertEquals(0, t.level(nowMs = 0))
        t.onTrim(MemoryPolicy.TRIM_RUNNING_LOW, nowMs = 1_000)
        assertEquals(MemoryPolicy.TRIM_RUNNING_LOW, t.level(nowMs = 30_000))
        t.onTrim(MemoryPolicy.TRIM_RUNNING_MODERATE, nowMs = 31_000)
        assertEquals(MemoryPolicy.TRIM_RUNNING_LOW, t.level(nowMs = 32_000))
        assertEquals(0, t.level(nowMs = 61_001))
        // After the hold, anything new is taken.
        t.onTrim(MemoryPolicy.TRIM_RUNNING_MODERATE, nowMs = 70_000)
        assertEquals(MemoryPolicy.TRIM_RUNNING_MODERATE, t.level(nowMs = 71_000))
    }

    @Test
    fun lifecycleTrimsAreNeverRecordedAsPressure() {
        val t = TrimTracker()
        for (level in listOf(MemoryPolicy.TRIM_UI_HIDDEN, MemoryPolicy.TRIM_BACKGROUND, MemoryPolicy.TRIM_MODERATE, MemoryPolicy.TRIM_COMPLETE)) t.onTrim(level, nowMs = 1_000)
        assertEquals(0, t.level(nowMs = 2_000))
    }

    @Test
    fun comingBackToTheAppForgetsTheOldTrim() {
        val t = TrimTracker()
        t.onTrim(MemoryPolicy.TRIM_RUNNING_CRITICAL, nowMs = 1_000)
        t.reset()
        assertEquals(0, t.level(nowMs = 2_000))
    }

    // --- Hysteresis (MemoryJudge): leaving CRITICAL takes 1.5 times the line twice in a row ---

    private val line = 1_000L // the s24() critical line in MB

    @Test
    fun onceCriticalItTakesOneAndAHalfTimesTheLineTwiceInARowToLetGo() {
        val j = MemoryJudge()
        assertEquals(MemoryPressure.CRITICAL, j.judge(s24(availMb = 900)))
        // Back over the line (raw: squeezed) but not far enough over: still critical.
        assertEquals(MemoryPressure.CRITICAL, j.judge(s24(availMb = 1_100)))
        assertEquals(MemoryPressure.CRITICAL, j.judge(s24(availMb = (line * 1.4).toLong())))
        // 1.5 times the line: the first sample is not enough, the second is.
        assertEquals(MemoryPressure.CRITICAL, j.judge(s24(availMb = (line * 1.5).toLong())))
        assertEquals(MemoryPressure.ELEVATED, j.judge(s24(availMb = (line * 1.5).toLong())))
    }

    @Test
    fun aDipBetweenTheTwoGoodSamplesStartsTheCountAgain() {
        val j = MemoryJudge()
        j.judge(s24(availMb = 900))
        assertEquals(MemoryPressure.CRITICAL, j.judge(s24(availMb = 1_600)))
        assertEquals(MemoryPressure.CRITICAL, j.judge(s24(availMb = 1_100)))
        assertEquals(MemoryPressure.CRITICAL, j.judge(s24(availMb = 1_600)))
        assertEquals(MemoryPressure.ELEVATED, j.judge(s24(availMb = 1_600)))
    }

    @Test
    fun aMemoryThatNeverDropsIsJudgedByTheNumbersAlone() {
        val j = MemoryJudge()
        assertEquals(MemoryPressure.NONE, j.judge(s24(availMb = 3_200)))
        assertEquals(MemoryPressure.ELEVATED, j.judge(s24(availMb = 1_500)))
        assertEquals(MemoryPressure.NONE, j.judge(s24(availMb = 3_200)))
    }

    @Test
    fun theSystemsLowMemoryFlagKeepsItCriticalWhateverTheNumbers() {
        val j = MemoryJudge()
        j.judge(s24(availMb = 900))
        repeat(5) { assertEquals(MemoryPressure.CRITICAL, j.judge(s24(availMb = 5_000, low = true))) }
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

    @Test
    fun theLogLineIsGivenTheTrimLevelTheLastReadingWasJudgedWith() {
        val perf = java.io.File("src/main/kotlin/com/markfoundry/gallery/perf/Perf.kt").readText()
        assertTrue(perf.contains("MemoryPolicy.describeLast(memory.lastSample, memory.lastTrim, memoryReadFailing)"))
        val guard = java.io.File("src/main/kotlin/com/markfoundry/gallery/perf/MemoryGuard.kt").readText()
        assertTrue(guard.contains("lastTrim = trim"))
    }
}

package com.markfoundry.gallery.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ScanBudget] for a light job (the backup's uploads) and for a scanner, fed the S24's logged memory samples through the same two judges the app
 * runs ([MemoryJudges], [DeviceState.withMemory]): uploads go on at swap-only pressure, stop for real shortage as before, and the scanners are
 * as strict as they were.
 */
class UploadBudgetTest {
    private val mb = 1024L * 1024
    private val gb = 1024L * mb

    private fun s24(availMb: Long, swapUsedPercent: Int = 0, low: Boolean = false) = MemorySample(
        totalBytes = 7_100 * mb, availBytes = availMb * mb, thresholdBytes = 390 * mb, lowMemory = low,
        swapTotalBytes = 4 * gb, swapFreeBytes = 4 * gb * (100 - swapUsedPercent) / 100,
    )

    private val uploads = ScanJob("Backup", JobPriority.MANUAL, unattended = true, light = true)
    private val autoUploads = ScanJob("Backup", JobPriority.AUTOMATIC, unattended = true, light = true)
    private val scan = ScanJob("Smart search", JobPriority.MANUAL, unattended = true)

    private fun device(judges: MemoryJudges, sample: MemorySample, trim: Int = 0) = DeviceState().withMemory(judges.judge(sample, trim))

    @Test
    fun aJobIsAScannerUnlessItSaysItIsLight() {
        assertFalse(ScanJob("Smart search", JobPriority.AUTOMATIC).light)
        assertTrue(uploads.light)
    }

    @Test
    fun uploadsGoOnAtEveryLoggedSampleAndTheScannersAreStillPaused() {
        val judges = MemoryJudges()
        for ((avail, swap) in listOf(1_482L to 94, 1_540L to 96, 1_551L to 97, 1_585L to 99, 1_540L to 92, 1_585L to 92)) {
            val state = device(judges, s24(avail, swap))
            for (job in listOf(uploads, autoUploads)) {
                val decision = ScanBudget.decide(state, job)
                assertTrue("${job.priority} at $avail MB, swap $swap%: $decision", decision.verdict != Verdict.PAUSE)
                assertNull(ScanBudget.pauseNow(state, job))
            }
            assertEquals("scan at $avail MB, swap $swap%", Decision(Verdict.PAUSE, Reason.LOW_MEMORY, 0f), ScanBudget.decide(state, scan))
        }
    }

    @Test
    fun aPhoneWithRoomAndABusySwapRunsUploadsAtTheFullBudget() {
        val state = device(MemoryJudges(), s24(3_000, 97))
        assertEquals(Decision(Verdict.RUN, null, ScanBudget.MANUAL_CORES), ScanBudget.decide(state, uploads))
        assertEquals(Decision(Verdict.RUN, null, ScanBudget.AUTOMATIC_CORES), ScanBudget.decide(state, autoUploads))
    }

    @Test
    fun uploadsRunUnnarrowedAtTheS24sNumbersOfThirtyDecemberAndNarrowOnlyOverNinetyPercentUnderTwoLines() {
        // The evening run of 30 Dec: swap 83 to 89%, 1,557 to 1,995 MB available, threshold 390 MB, line 780 MB.
        val judges = MemoryJudges()
        for (swap in 83..89) {
            for (avail in listOf(1_557L, 1_560L, 1_995L)) {
                val state = device(judges, s24(avail, swap))
                assertFalse("at $avail MB, swap $swap%", state.swapSqueezed)
                assertTrue(ScanBudget.decide(state, uploads).verdict != Verdict.PAUSE)
            }
        }
        assertTrue("swap 91%, a megabyte under two lines", device(judges, s24(1_559, 91)).swapSqueezed)
        assertFalse("swap 91%, two lines (1,560 MB) of room", device(judges, s24(1_560, 91)).swapSqueezed)
        val ninety = s24(1_559).copy(swapTotalBytes = 4_000 * mb, swapFreeBytes = 400 * mb)
        assertFalse("swap at 90%, not over it", device(judges, ninety).swapSqueezed)
        assertTrue("swap at 91%", device(judges, ninety.copy(swapFreeBytes = 360 * mb)).swapSqueezed)
        // Narrowed or not, the run goes on: the narrowing is never a pause.
        assertTrue(ScanBudget.decide(device(judges, s24(1_559, 91)), uploads).verdict != Verdict.PAUSE)
    }

    @Test
    fun realLowMemoryPausesUploadsForLowMemoryAsItAlwaysDid() {
        val paused = Decision(Verdict.PAUSE, Reason.LOW_MEMORY, 0f)
        assertEquals("the system's flag", paused, ScanBudget.decide(device(MemoryJudges(), s24(3_000, 0, low = true)), uploads))
        assertEquals("500 MB left", paused, ScanBudget.decide(device(MemoryJudges(), s24(500, 95)), uploads))
        assertEquals("500 MB left, unattended and automatic", paused, ScanBudget.decide(device(MemoryJudges(), s24(500, 0)), autoUploads))
        for (trim in listOf(MemoryPolicy.TRIM_RUNNING_LOW, MemoryPolicy.TRIM_RUNNING_CRITICAL)) {
            assertEquals("trim $trim", paused, ScanBudget.decide(device(MemoryJudges(), s24(3_000, 0), trim), uploads))
        }
        assertEquals(Reason.LOW_MEMORY, ScanBudget.pauseNow(device(MemoryJudges(), s24(500)), uploads)?.reason)
    }

    @Test
    fun aRunThatStoppedForRealLowMemoryGoesOnAsSoonAsTheLineAndItsMarginAreBack() {
        val judges = MemoryJudges()
        assertEquals(Verdict.PAUSE, ScanBudget.decide(device(judges, s24(500, 95)), uploads).verdict)
        assertEquals(Verdict.PAUSE, ScanBudget.decide(device(judges, s24(1_300, 95)), uploads).verdict)
        val back = device(judges, s24(1_300, 95))
        assertTrue(ScanBudget.decide(back, uploads).verdict != Verdict.PAUSE)
        assertEquals("the scanners are held: swap over 90% with under two lines free", Verdict.PAUSE, ScanBudget.decide(back, scan).verdict)
    }
}

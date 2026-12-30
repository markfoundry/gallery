package com.markfoundry.gallery.backup

import com.markfoundry.gallery.perf.DeviceState
import com.markfoundry.gallery.perf.JobPriority
import com.markfoundry.gallery.perf.MemoryJudges
import com.markfoundry.gallery.perf.MemoryPolicy
import com.markfoundry.gallery.perf.MemoryPressure
import com.markfoundry.gallery.perf.MemorySample
import com.markfoundry.gallery.perf.Reason
import com.markfoundry.gallery.perf.SavedPause
import com.markfoundry.gallery.perf.ScanBudget
import com.markfoundry.gallery.perf.ScanGate
import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.gallery.perf.ScanPacer
import com.markfoundry.gallery.perf.ScanRunner
import com.markfoundry.gallery.perf.ScanStatusHub
import com.markfoundry.gallery.perf.Thermal
import com.markfoundry.gallery.perf.Verdict
import com.markfoundry.sealedbucket.backup.PauseKind
import com.markfoundry.sealedbucket.backup.UploadSlots
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the owner's S24 log did to a cloud backup, through the real runner and pacer: `pause: why=memory detail=low_memory availMb=1482 thresholdMb=390
 * lineMb=780 swapUsedPct=94 systemLow=no trimLevel=0`, and `deferred: nothing was started, why=memory` at 1,540 to 1,585 MB with swap at 96 to 99%.
 * Swap alone no longer stops uploads or defers a run: they go on, with one upload at a time while swap is over 90% and under two lines (1,560 MB)
 * are available, and a real shortage stops them as before.
 */
class BackupMemoryTest {
    private val mb = 1024L * 1024
    private val gb = 1024L * mb

    private fun s24(availMb: Long, swapUsedPercent: Int = 0, low: Boolean = false) = MemorySample(
        totalBytes = 7_100 * mb, availBytes = availMb * mb, thresholdBytes = 390 * mb, lowMemory = low,
        swapTotalBytes = 4 * gb, swapFreeBytes = 4 * gb * (100 - swapUsedPercent) / 100,
    )

    private val logged = listOf(1_482L to 94, 1_540L to 96, 1_551L to 97, 1_585L to 99, 1_540L to 92, 1_585L to 92)

    private var device = DeviceState()
    private var judges = MemoryJudges()
    private val hub = ScanStatusHub(null as SavedPause?, { }, { 0L })
    private val runner = ScanRunner(ScanGate(), hub) { job, owner, stop ->
        ScanPacer(job, { device }, { 0L }, { 0L }, { }, stop, { c, b -> hub.report(job.name, c, b, owner) }).also { it.begin() }
    }
    private val auto = BackupPass.job(auto = true)
    private val now = BackupPass.job(auto = false)
    private val scanner = ScanJob("Smart search", JobPriority.AUTOMATIC)

    private fun phone(sample: MemorySample, trim: Int = 0) {
        device = DeviceState().withMemory(judges.judge(sample, trim))
    }

    private fun deferred(job: ScanJob) = BackupPass.deferred(runner, job, { false })

    private fun deferredFor(job: ScanJob): Reason? = runner.paced(job, { false }) { it.mayStart(); it.deferredFor }

    @Test
    fun theBackupJobsAreLightAndNoOtherJobIs() {
        assertTrue(auto.light)
        assertTrue(now.light)
        assertFalse(scanner.light)
        assertFalse("Free up space builds its own job and keeps the scanners' rule", File("src/main/kotlin/com/markfoundry/gallery/freeup/FreeUpWorker.kt").readText().contains("light = true"))
    }

    @Test
    fun noRunIsDeferredAtAnyLoggedSampleAndUploadsTakeOneAtATimeUnderTwoLines() {
        for ((avail, swap) in logged) {
            phone(s24(avail, swap))
            for (job in listOf(auto, now)) {
                assertFalse("${job.priority} at $avail MB, swap $swap%", deferred(job))
                assertNull(deferredFor(job))
            }
            // Swap is over 90% in each; the two samples at 1,585 MB have two lines (1,560 MB) of room.
            assertEquals("uploads at $avail MB, swap $swap%", if (avail < 1_560) 1 else UPLOADS_USUALLY, PacerPause.uploadsAllowed(device))
        }
    }

    @Test
    fun theS24sNumbersOfThirtyDecemberKeepEveryUploadLane() {
        // The evening run of 30 Dec: swap 83 to 89%, 1,557 to 1,995 MB available where the old band (over 85%, under three lines) flipped the limit 3 to 1.
        for (swap in 83..89) {
            for (avail in listOf(1_557L, 1_559L, 1_560L, 1_700L, 1_995L)) {
                phone(s24(avail, swap))
                assertEquals("uploads at $avail MB, swap $swap%", UPLOADS_USUALLY, PacerPause.uploadsAllowed(device))
                assertFalse(deferred(auto))
            }
        }
    }

    @Test
    fun theLimitTurnsAtNinetyPercentSwapAndAtTwoLines() {
        fun swapMb(availMb: Long, usedMb: Long) = s24(availMb).copy(swapTotalBytes = 4_000 * mb, swapFreeBytes = (4_000 - usedMb) * mb)
        phone(swapMb(1_559, 3_600))
        assertEquals("swap at 90%, not over it", UPLOADS_USUALLY, PacerPause.uploadsAllowed(device))
        phone(swapMb(1_559, 3_640))
        assertEquals("swap at 91%, a megabyte under two lines", 1, PacerPause.uploadsAllowed(device))
        phone(swapMb(1_560, 3_640))
        assertEquals("swap at 91%, two lines of room", UPLOADS_USUALLY, PacerPause.uploadsAllowed(device))
        phone(s24(1_559, 91))
        assertEquals(1, PacerPause.uploadsAllowed(device))
        phone(s24(1_560, 91))
        assertEquals(UPLOADS_USUALLY, PacerPause.uploadsAllowed(device))
        phone(s24(1_307, 96))
        assertEquals("23:41 on 30 Dec: swap full and under two lines still takes one at a time", 1, PacerPause.uploadsAllowed(device))
        assertFalse(deferred(auto))
    }

    @Test
    fun aRunUnderwayGoesOnAtTheLoggedSamplesAndEndsAtRealLowMemoryAtTheNextFile() {
        // The log's "pause: why=memory ... availMb=1482" came from the pacer's check after a file, not from the start of a run.
        for (job in listOf(auto, now)) {
            judges = MemoryJudges()
            runner.paced(job, { false }) { pacing ->
                for ((avail, swap) in logged) {
                    phone(s24(avail, swap))
                    assertTrue("${job.priority} goes on at $avail MB, swap $swap%", pacing.between())
                    assertNull(pacing.deferredFor)
                }
                phone(s24(500, 95))
                assertFalse("${job.priority} ends at the next file at 500 MB", pacing.between())
                assertEquals(Reason.LOW_MEMORY, pacing.deferredFor)
                assertEquals("the uploads in flight end with it", PauseKind.END_UPLOADS, pacing.deferredFor?.let(PacerPause::kind))
            }
        }
    }

    @Test
    fun theScannersAreStillDeferredAtTheSameSamples() {
        for ((avail, swap) in logged) {
            phone(s24(avail, swap))
            assertTrue("scan at $avail MB, swap $swap%", deferred(scanner))
            assertEquals(Reason.LOW_MEMORY, deferredFor(scanner))
        }
    }

    @Test
    fun uploadsTakeTheFullCountWhenSwapPressureEndsWhateverTheSwapStillIs() {
        phone(s24(1_482, 94))
        assertEquals(1, PacerPause.uploadsAllowed(device))
        phone(s24(1_559, 91))
        assertEquals("still under two lines", 1, PacerPause.uploadsAllowed(device))
        phone(s24(1_560, 99))
        assertEquals("room again, the swap as full as ever", UPLOADS_USUALLY, PacerPause.uploadsAllowed(device))
        phone(s24(2_339, 86))
        assertEquals("the band that narrowed before 30 Dec", UPLOADS_USUALLY, PacerPause.uploadsAllowed(device))
        phone(s24(1_500, 70))
        assertEquals("a swap that is not busy", UPLOADS_USUALLY, PacerPause.uploadsAllowed(device))
        phone(s24(1_482, 94))
        assertEquals("and it narrows again", 1, PacerPause.uploadsAllowed(device))
    }

    @Test
    fun realLowMemoryDefersARunAndEndsItsUploadsAsItAlwaysDid() {
        val real = listOf(
            "the system's flag" to (s24(3_000, 0, low = true) to 0),
            "500 MB left" to (s24(500, 0) to 0),
            "500 MB left, swap full" to (s24(500, 95) to 0),
            "RUNNING_LOW" to (s24(3_000, 0) to MemoryPolicy.TRIM_RUNNING_LOW),
            "RUNNING_CRITICAL" to (s24(3_000, 0) to MemoryPolicy.TRIM_RUNNING_CRITICAL),
        )
        for ((what, case) in real) {
            val (sample, trim) = case
            judges = MemoryJudges()
            phone(sample, trim)
            for (job in listOf(auto, now)) {
                assertTrue("$what, ${job.priority}", deferred(job))
                assertEquals(what, Reason.LOW_MEMORY, deferredFor(job))
            }
        }
        assertEquals(PauseKind.END_UPLOADS, PacerPause.kind(Reason.LOW_MEMORY))
    }

    @Test
    fun aRunThatStoppedForRealLowMemoryResumesAsSoonAsTheLineAndItsMarginAreBack() {
        phone(s24(500, 95))
        assertTrue(deferred(auto))
        phone(s24(1_300, 95))
        assertTrue("1,170 MB is 1.5 lines: once is not enough", deferred(auto))
        phone(s24(1_300, 95))
        assertFalse("twice: it goes on, with one upload at a time", deferred(auto))
        assertEquals(1, PacerPause.uploadsAllowed(device))
        assertTrue("the scanners are held: swap over 90% with under two lines free", deferred(scanner))
    }

    @Test
    fun aRealShortageIsSeenAtOnceByTheUrgentCheckAndSwapAloneIsNot() {
        for ((avail, swap) in logged) {
            phone(s24(avail, swap))
            assertFalse("at $avail MB, swap $swap%", PacerPause.memoryShort(device, auto))
        }
        val real = listOf(
            s24(3_000, 0, low = true) to 0,
            s24(500, 0) to 0,
            s24(500, 95) to 0,
            s24(3_000, 0) to MemoryPolicy.TRIM_RUNNING_LOW,
            s24(3_000, 0) to MemoryPolicy.TRIM_RUNNING_CRITICAL,
        )
        for ((sample, trim) in real) {
            judges = MemoryJudges()
            phone(sample, trim)
            assertTrue("avail ${sample.availBytes / mb} MB, low ${sample.lowMemory}, trim $trim", PacerPause.memoryShort(device, auto))
            assertTrue(PacerPause.memoryShort(device, now))
        }
        // The scanners' judge is not the uploads': a job that is not light reads its own.
        judges = MemoryJudges()
        phone(s24(1_482, 94))
        assertFalse(PacerPause.memoryShort(device, auto))
        assertTrue(device.memory == MemoryPressure.CRITICAL)
        assertTrue(PacerPause.memoryShort(device, scanner))
    }

    @Test
    fun theUrgentCheckLetsGoOnlyAtTheUploadsOwnRecoveryLine() {
        phone(s24(500, 95))
        assertTrue(PacerPause.memoryShort(device, auto))
        phone(s24(1_300, 95))
        assertTrue(PacerPause.memoryShort(device, auto))
        phone(s24(1_300, 95))
        assertFalse(PacerPause.memoryShort(device, auto))
    }

    @Test
    fun everyInputThatCanRaiseTheLimitWhileThePhoneSaysPauseIsOneThePacerCallsAPause() {
        // The limit says "the usual count" in each of these while the pacer says pause: only the engine's rule (a limit goes up only after a file end for
        // which the pacer said to go on, KeyedUploadsTest) keeps the rise from starting a file.
        val cases = listOf(
            "swap under 90% with 700 MB free" to DeviceState().withMemory(MemoryJudges().judge(s24(700, 50))),
            "the system's flag, swap fine" to DeviceState().withMemory(MemoryJudges().judge(s24(3_000, 0, low = true))),
            "RUNNING_LOW, 3 GB free, swap fine" to DeviceState().withMemory(MemoryJudges().judge(s24(3_000, 0), MemoryPolicy.TRIM_RUNNING_LOW)),
            "a hot phone, 3 GB free" to DeviceState(thermalStatus = Thermal.SEVERE).withMemory(MemoryJudges().judge(s24(3_000, 0))),
            "battery saver, 3 GB free" to DeviceState(batterySaver = true).withMemory(MemoryJudges().judge(s24(3_000, 97))),
            "a low battery, 3 GB free" to DeviceState(charging = false, batteryPercent = 12).withMemory(MemoryJudges().judge(s24(3_000, 97))),
        )
        for ((what, state) in cases) {
            assertEquals(what, Verdict.PAUSE, ScanBudget.decide(state, auto).verdict)
            assertEquals("$what: the host's limit alone is the usual count", UPLOADS_USUALLY, PacerPause.uploadsAllowed(state))
        }
        assertEquals(6, cases.size)
    }

    @Test
    fun aMemoryThatCannotBeReadNeverWidensTheLimit() {
        phone(s24(1_482, 94))
        assertEquals(1, PacerPause.uploadsAllowed(device))
        // The read failed (an exception, or /proc/meminfo unreadable): the narrowing stays until a reading says otherwise.
        assertEquals(1, PacerPause.uploadsAllowed(DeviceState().withMemory(judges.unreadable())))
        assertEquals(1, PacerPause.uploadsAllowed(DeviceState().withMemory(judges.judge(s24(3_000, 0), swapKnown = false))))
        assertEquals(UPLOADS_USUALLY, PacerPause.uploadsAllowed(DeviceState().withMemory(judges.judge(s24(3_000, 0)))))
    }

    @Test
    fun theWiringTakesEveryReadingFromTheTwoJudgesAndGivesTheUploadsTheirLimit() {
        val perf = File("src/main/kotlin/com/markfoundry/gallery/perf/Perf.kt").readText()
        assertTrue("the device state takes all three memory fields from one reading", perf.contains(".withMemory(reading)"))
        assertTrue(perf.contains("memory.read()"))
        val guard = File("src/main/kotlin/com/markfoundry/gallery/perf/MemoryGuard.kt").readText()
        assertTrue(guard.contains("MemoryJudges()"))
        assertTrue(guard.contains("judges.judge(sample, trim, swapKnown = proc != null)"))
        assertTrue("an unreadable memory keeps the narrowing", guard.contains("fun unreadable()") && perf.contains("memory.unreadable()"))
        assertFalse("the comment points at read()", guard.contains("[pressure]"))
        assertTrue("one stack trace per failing stretch, not one per sample", perf.contains("memoryReadFailing"))
        assertTrue("read on the main thread and the scan thread", perf.contains("@Volatile private var memoryReadFailing"))
        val worker = File("src/main/kotlin/com/markfoundry/gallery/backup/BackupWorker.kt").readText()
        assertTrue(worker.contains("uploadsAllowed = { if (Perf.isReady) PacerPause.uploadsAllowed(Perf.deviceState()) else UploadSlots.MAX }"))
        assertTrue("a real shortage is acted on at once", worker.contains("urgentPause = {") && worker.contains("PacerPause.memoryShort(Perf.deviceState(), job)"))
        val pass = File("src/main/kotlin/com/markfoundry/gallery/backup/BackupPass.kt").readText()
        assertTrue(pass.contains("unattended = true, light = true"))
    }

    private companion object {
        /** The most uploads the app asks for at once (the target's own count is never raised by it). */
        const val UPLOADS_USUALLY = UploadSlots.MAX
    }
}

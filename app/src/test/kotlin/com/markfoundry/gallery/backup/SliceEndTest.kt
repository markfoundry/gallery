package com.markfoundry.gallery.backup

import androidx.work.WorkInfo
import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a backup run that was stopped does next: nothing, the same work again, or a fresh request after Android's time limit. */
class SliceEndTest {
    @Test
    fun aStopOfTheUsersEndsItWhateverTheSystemSays() {
        for (code in listOf(null, WorkInfo.STOP_REASON_TIMEOUT, WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT, WorkInfo.STOP_REASON_CANCELLED_BY_APP)) {
            assertEquals("$code", SliceEnd.Next.DONE, SliceEnd.afterStop(byUser = true, stopCode = code))
        }
    }

    @Test
    fun androidsTimeLimitGoesOnInAFreshRequestAndEveryOtherStopIsRunAgainByWorkManager() {
        assertEquals(SliceEnd.Next.CONTINUE_FRESH, SliceEnd.afterStop(false, WorkInfo.STOP_REASON_TIMEOUT))
        assertEquals(SliceEnd.Next.CONTINUE_FRESH, SliceEnd.afterStop(false, WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT))
        for (code in listOf(null, WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY, WorkInfo.STOP_REASON_CONSTRAINT_CHARGING, WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW, WorkInfo.STOP_REASON_QUOTA, WorkInfo.STOP_REASON_DEVICE_STATE)) {
            assertEquals("$code", SliceEnd.Next.RUN_AGAIN, SliceEnd.afterStop(false, code))
        }
    }

    @Test
    fun theFreshRequestHasAShortFixedWaitAndPassesTheGateAStopHolds() {
        assertTrue("short: a long first backup runs in many slices", BackupScheduler.CONTINUE_SECONDS in 10..60)
        val worker = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        val fresh = worker.substringAfter("internal fun continueSoon(").substringBefore("internal const val CONTINUE_SECONDS")
        assertTrue("through the gate, so a Stop or a change of destination wins", fresh.contains("retryGate.enqueue(cancelsSeen, forTarget,"))
        assertTrue("a name of its own, a fixed wait, bound to its destination", fresh.contains("enqueueUniqueWork(UNIQUE_CONTINUE, ExistingWorkPolicy.REPLACE, request(app, auto, delaySeconds = CONTINUE_SECONDS, forTarget = forTarget))"))
        // The stopped work is taken out only once the fresh one is queued: a refused one leaves WorkManager's own re-run in place.
        val after = worker.substringAfter("SliceEnd.Next.CONTINUE_FRESH -> {").substringBefore("BackupEndings.RunAfter.RETRY_QUEUED")
        assertTrue(after.indexOf("BackupScheduler.continueSoon(") in 0 until after.indexOf("host.retire()"))
        assertTrue("the daily limit is said before the run goes on", after.indexOf("BackupLimits.reached(app, result.remaining)") in 0 until after.indexOf("BackupScheduler.continueSoon("))
        assertTrue(after.contains("RunNext.AGAIN"))
    }
}

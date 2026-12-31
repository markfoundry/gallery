package com.markfoundry.gallery.backup

import androidx.work.WorkInfo
import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Back up now" to a bucket as a user-initiated data transfer job (Android 14 and newer): when it is used, that WorkManager stays the way back,
 * and that the page, Stop and the checks for a run going see the job as they see the work.
 */
class BackupJobsTest {
    @Test
    fun onlyAPressForABucketOnAndroid14GoesAsAJob() {
        assertTrue(BackupJobs.usesJob(sdk = 34, cloud = true, auto = false))
        assertTrue(BackupJobs.usesJob(sdk = 36, cloud = true, auto = false))
        assertFalse("Android 13 has no such job", BackupJobs.usesJob(sdk = 33, cloud = true, auto = false))
        assertFalse("an automatic start is not the user's press: Android would refuse it", BackupJobs.usesJob(sdk = 36, cloud = true, auto = true))
        assertFalse("a drive needs no network, and such a job must name one", BackupJobs.usesJob(sdk = 36, cloud = false, auto = false))
    }

    @Test
    fun aRefusedJobFallsBackToWorkManagerAndAnAcceptedOneDoesNot() {
        val calls = mutableListOf<String>()
        fun start(uses: Boolean, active: Boolean, accepted: Boolean) = BackupJobs.route(uses, jobActive = { active }, schedule = { calls += "job"; accepted }, enqueue = { calls += "work" })
        start(uses = true, active = false, accepted = true)
        assertEquals(listOf("job"), calls)
        calls.clear()
        start(uses = true, active = false, accepted = false)
        assertEquals("Android refused the job (the app was not in front, a rule of the phone): the work is queued instead", listOf("job", "work"), calls)
        calls.clear()
        start(uses = false, active = false, accepted = true)
        assertEquals(listOf("work"), calls)
        calls.clear()
        // A press while a job waits or runs does nothing: scheduling the same id again would stop the one that is going.
        start(uses = true, active = true, accepted = true)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun thePageSeesAJobAsItSeesWork() {
        val idle = BackupWorkState()
        val job = BackupJobs.JobState(running = true, done = 3, total = 10, bytesDone = 30, bytesTotal = 100)
        assertEquals(BackupWorkState(running = true, done = 3, total = 10, bytesDone = 30, bytesTotal = 100), BackupJobs.merge(idle, job))
        // A job that waits (for the network, the charger) reads as queued work; work that is running is what is shown.
        assertEquals(BackupWorkState(queued = true), BackupJobs.merge(idle, BackupJobs.JobState(queued = true)))
        val working = BackupWorkState(running = true, done = 1, total = 2)
        assertEquals(working, BackupJobs.merge(working, BackupJobs.JobState(queued = true)))
        assertEquals(working, BackupJobs.merge(working, BackupJobs.JobState()))
        // Work that waits out a retry keeps its times while a job runs over it: the run is what is shown.
        assertEquals(BackupWorkState(running = true), BackupJobs.merge(BackupWorkState(queued = true, retryAtMs = 99, startsAtMs = 50), BackupJobs.JobState(running = true)))
    }

    @Test
    fun theSystemsStopReasonsAreWorkManagersNumbers() {
        // JobParameters' reasons 1 to 15 are the numbers WorkInfo uses: the run's log and its rules read either.
        // Compared with the platform's own constants, each by name (they are compile-time numbers, so this needs no phone).
        assertEquals(android.app.job.JobParameters.STOP_REASON_CANCELLED_BY_APP, WorkInfo.STOP_REASON_CANCELLED_BY_APP)
        assertEquals(android.app.job.JobParameters.STOP_REASON_PREEMPT, WorkInfo.STOP_REASON_PREEMPT)
        assertEquals(android.app.job.JobParameters.STOP_REASON_TIMEOUT, WorkInfo.STOP_REASON_TIMEOUT)
        assertEquals(android.app.job.JobParameters.STOP_REASON_DEVICE_STATE, WorkInfo.STOP_REASON_DEVICE_STATE)
        assertEquals(android.app.job.JobParameters.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW, WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW)
        assertEquals(android.app.job.JobParameters.STOP_REASON_CONSTRAINT_CHARGING, WorkInfo.STOP_REASON_CONSTRAINT_CHARGING)
        assertEquals(android.app.job.JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY, WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY)
        assertEquals(android.app.job.JobParameters.STOP_REASON_QUOTA, WorkInfo.STOP_REASON_QUOTA)
        assertEquals(android.app.job.JobParameters.STOP_REASON_USER, WorkInfo.STOP_REASON_USER)
        assertEquals(android.app.job.JobParameters.STOP_REASON_SYSTEM_PROCESSING, WorkInfo.STOP_REASON_SYSTEM_PROCESSING)
        assertEquals(3, WorkInfo.STOP_REASON_TIMEOUT)
        assertEquals(13, WorkInfo.STOP_REASON_USER)
        // A job that Android starts again while the run it stopped is still leaving asks to be run again: ended there, it would be gone.
        val jobs = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupJobs.kt" }.second)
        assertTrue(jobs.substringAfter("private class JobHost(").contains("override val keepsAsking: Boolean get() = true"))
        assertEquals(RunNext.AGAIN, RunGuard.whenBusy(restoreActive = false, ownFiles = true))
        assertTrue(BackupJobs.cancelled(WorkInfo.STOP_REASON_CANCELLED_BY_APP))
        assertTrue("Stop in Android's own list of running apps is the user's Stop", BackupJobs.cancelled(WorkInfo.STOP_REASON_USER))
        assertFalse(BackupJobs.cancelled(WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY))
        assertFalse(BackupJobs.cancelled(null))
    }

    @Test
    fun aStoppedJobIsRunAgainByAndroidUnlessTheUserStoppedItOrTheRunGoesOnAsWork() {
        assertFalse(BackupJobs.reschedulesAfterStop(WorkInfo.STOP_REASON_CANCELLED_BY_APP))
        assertFalse(BackupJobs.reschedulesAfterStop(WorkInfo.STOP_REASON_USER))
        // Android's time limit: the run goes on as WorkManager work (SliceEnd), so the job itself is not run again beside it.
        assertFalse(BackupJobs.reschedulesAfterStop(WorkInfo.STOP_REASON_TIMEOUT))
        for (code in listOf(WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY, WorkInfo.STOP_REASON_CONSTRAINT_CHARGING, WorkInfo.STOP_REASON_DEVICE_STATE, WorkInfo.STOP_REASON_PREEMPT)) {
            assertTrue("$code", BackupJobs.reschedulesAfterStop(code))
        }
    }

    @Test
    fun stopReachesTheJobAndTheChecksForARunGoingSeeIt() {
        val worker = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        val stop = worker.substringAfter("    fun stop(context: Context) {").substringBefore("\n    }")
        assertTrue("the page's and the notification's Stop cancel the job with the work", stop.contains("BackupJobs.cancel(context)"))
        val stopAndWait = worker.substringAfter("    fun stopAndWait(context: Context) {").substringBefore("\n    }")
        assertTrue(stopAndWait.contains("BackupJobs.cancel(context)"))
        assertTrue("the page's state is the work's and the job's", worker.contains("combine(workState(context), BackupJobs.state(context), BackupJobs::merge)"))
        fun src(rel: String) = SourceScan.code(SourceScan.files().first { it.first == rel }.second)
        assertTrue("a restore is refused while a job waits or runs", src("backup/cloud/restore/PhoneRestoreQueue.kt").contains("backupActive = { BackupScheduler.activeNow(app) }"))
        assertTrue("the open-time look starts nothing over a job", src("backup/BackupAutoLook.kt").contains("override fun running(): Boolean = BackupScheduler.runningNow(app)"))
        assertTrue("the check of Free up space gives way to a job", src("freeup/FreeUpWorker.kt").contains("BackupScheduler.runningNow(context.applicationContext)"))
    }

    @Test
    fun theManifestDeclaresTheJobServiceAndItsPermission() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android.permission.RUN_USER_INITIATED_JOBS"))
        val service = Regex("""<service[^>]*\.backup\.BackupJobService[^>]*>""", RegexOption.DOT_MATCHES_ALL).find(manifest)?.value ?: error("no job service")
        assertTrue(service.contains("android:permission=\"android.permission.BIND_JOB_SERVICE\""))
        assertTrue("only the system binds it", service.contains("android:exported=\"false\""))
    }
}

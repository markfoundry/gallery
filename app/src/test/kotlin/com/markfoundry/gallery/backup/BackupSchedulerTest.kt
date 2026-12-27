package com.markfoundry.gallery.backup

import androidx.work.NetworkType
import androidx.work.WorkInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Back up now" and an automatic start are two pieces of work under two names, both started with KEEP: neither can cancel
 * the other, so a press never ends a run that has just begun (the check of what is running and the replace could not be
 * one step). Only one run is ever inside its work at a time ([BackupRunning.tryEnter]); a second piece of work that finds
 * one going ends at once.
 */
class BackupSchedulerTest {
    @Test
    fun backUpNowAndAnAutomaticStartAreNotTheSameUniqueWork() {
        assertNotEquals(BackupScheduler.uniqueFor(auto = false), BackupScheduler.uniqueFor(auto = true))
    }

    @Test
    fun aRunToADriveWaitsForNothingButAnAutomaticOneForTheBatteryAndACloudRunForAnUnmeteredNetworkAndTheCharger() {
        val drive = BackupScheduler.constraints(auto = false, cloud = false, chargingOnly = true)
        assertEquals(NetworkType.NOT_REQUIRED, drive.requiredNetworkType)
        assertFalse(drive.requiresCharging())
        assertFalse(drive.requiresBatteryNotLow())
        assertTrue(BackupScheduler.constraints(auto = true, cloud = false, chargingOnly = true).requiresBatteryNotLow())
        val cloud = BackupScheduler.constraints(auto = false, cloud = true, chargingOnly = true)
        assertEquals("an unmetered network, never mobile data", NetworkType.UNMETERED, cloud.requiredNetworkType)
        assertTrue(cloud.requiresCharging())
        val onBattery = BackupScheduler.constraints(auto = false, cloud = true, chargingOnly = false)
        assertEquals(NetworkType.UNMETERED, onBattery.requiredNetworkType)
        assertFalse(onBattery.requiresCharging())
    }

    @Test
    fun theTagOfBothIsTheOneStopAndThePageFollow() {
        assertEquals("photo-backup-now", BackupScheduler.TAG)
        assertNotEquals(BackupScheduler.TAG, BackupScheduler.uniqueFor(auto = true))
    }

    @Test
    fun aStartIsWaitingWhileItIsQueuedOrBlockedAndNotWhileItRunsOrIsOver() {
        assertTrue(BackupScheduler.waiting(listOf(WorkInfo.State.ENQUEUED)))
        assertTrue(BackupScheduler.waiting(listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.BLOCKED)))
        assertFalse("a running copy is never cancelled by the switch", BackupScheduler.waiting(listOf(WorkInfo.State.RUNNING)))
        assertFalse(BackupScheduler.waiting(listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED, WorkInfo.State.FAILED)))
        assertFalse(BackupScheduler.waiting(emptyList()))
    }

    @Test
    fun theSharedPausedLineGoesWithACancelledStartOnlyWhenNoBackUpNowIsQueuedOrRunning() {
        assertTrue(BackupScheduler.clearsLine(emptyList()))
        assertTrue(BackupScheduler.clearsLine(listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED)))
        // A queued "Back up now" that was deferred owns the line as much as the start that was cancelled.
        assertFalse(BackupScheduler.clearsLine(listOf(WorkInfo.State.ENQUEUED)))
        assertFalse(BackupScheduler.clearsLine(listOf(WorkInfo.State.BLOCKED)))
        assertFalse(BackupScheduler.clearsLine(listOf(WorkInfo.State.RUNNING)))
    }

    @Test
    fun workIsActiveWhileItIsQueuedBlockedOrRunningAndNotOtherwise() {
        assertTrue(BackupScheduler.anyActive(listOf(WorkInfo.State.ENQUEUED)))
        assertTrue(BackupScheduler.anyActive(listOf(WorkInfo.State.BLOCKED)))
        assertTrue("a running run is restarted too: it began under the old rule", BackupScheduler.anyActive(listOf(WorkInfo.State.RUNNING)))
        assertFalse(BackupScheduler.anyActive(listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED, WorkInfo.State.FAILED)))
        assertFalse(BackupScheduler.anyActive(emptyList()))
    }

    @Test
    fun aLooserChargerRuleLeavesARunningUploadAloneAndOnlyRequeuesWhatWaitsAStricterOneStopsEverything() {
        val running = listOf(WorkInfo.State.RUNNING)
        val waiting = listOf(WorkInfo.State.ENQUEUED)
        assertEquals(BackupScheduler.ReapplyPlan.STOP_ALL, BackupScheduler.reapplyPlan(running, stricter = true))
        assertEquals(BackupScheduler.ReapplyPlan.STOP_ALL, BackupScheduler.reapplyPlan(waiting, stricter = true))
        assertEquals("a run that began on the battery is not killed because the user now allows the battery", BackupScheduler.ReapplyPlan.NOTHING, BackupScheduler.reapplyPlan(running, stricter = false))
        assertEquals(BackupScheduler.ReapplyPlan.CANCEL_WAITING, BackupScheduler.reapplyPlan(waiting, stricter = false))
        assertEquals(BackupScheduler.ReapplyPlan.CANCEL_WAITING, BackupScheduler.reapplyPlan(listOf(WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED), stricter = false))
        for (stricter in listOf(true, false)) {
            assertEquals(BackupScheduler.ReapplyPlan.NOTHING, BackupScheduler.reapplyPlan(emptyList(), stricter))
            assertEquals(BackupScheduler.ReapplyPlan.NOTHING, BackupScheduler.reapplyPlan(listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED), stricter))
        }
    }

    @Test
    fun nothingIsStartedAfterAReapplyThatAStopOrAChangeOfDestinationOvertook() {
        assertTrue(BackupScheduler.startsAfterReapply(3, 3, "cloud:a", "cloud:a"))
        assertFalse("Stop was pressed between", BackupScheduler.startsAfterReapply(3, 4, "cloud:a", "cloud:a"))
        assertFalse("a drive was chosen between", BackupScheduler.startsAfterReapply(3, 3, "cloud:a", null))
        assertFalse("another bucket was chosen between", BackupScheduler.startsAfterReapply(3, 3, "cloud:a", "cloud:b"))
        assertFalse(BackupScheduler.startsAfterReapply(3, 3, null, null))
    }

    @Test
    fun aStartAskedForABucketDoesNothingWhenAnotherDestinationIsChosenAndStopCountsAsAStop() {
        val worker = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        val check = worker.substringAfter("inputData.getString(KEY_FOR_TARGET)?.let { asked ->").substringBefore("val auto = ")
        assertTrue(check.contains("asked != (cloud ?: tree?.let(BackupTargetIds::saf))") && check.contains("return Result.success()"))
        assertTrue("the re-application's start is bound to the bucket it was asked for", worker.contains("start(app, forTarget = target)"))
        assertTrue("a Stop is counted before the work is cancelled", worker.substringAfter("fun stop(context: Context) {").take(120).contains("stops.incrementAndGet()"))
        assertTrue("the check after the stop looks at the stop count and the target again", worker.contains("startsAfterReapply(stopsSeen, stops.get(), target, BackupStores.config(app).flow.value.cloudTarget)"))
    }

    @Test
    fun theChargerSwitchAndTheDrivePickerUseTheSchedulerAsTheyMust() {
        val page = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        val toggle = page.substringAfter("it.copy(chargingOnly = !it.chargingOnly)")
        assertTrue("the charger switch starts waiting work again under the new rule", toggle.take(500).contains("BackupScheduler.reapplyRules(context, stricter = !cloud.chargingOnly)"))
        assertTrue("a new drive ends work that waited for the cloud", page.contains("store.flow.value.endsWorkWhenChangedTo(chosen)"))
    }

    @Test
    fun aCloudRunsSliceBackOffIsShortSoTheTwentiethRestartDoesNotWaitFortyMinutes() {
        assertEquals("a drive keeps the scan policy's two minutes", 120L, BackupScheduler.backoffSeconds(cloud = false))
        val cloudBase = BackupScheduler.backoffSeconds(cloud = true)
        assertTrue("linear: base x start count, so the twentieth start waits ${cloudBase * 20 / 60} minutes", cloudBase * 20 <= 10 * 60)
    }

    @Test
    fun theWorkerRunsAgainACloudRunThatLostItsConnectionWithAFreshWaitOfItsOwnAndShowsNothingUntilTheLastTry() {
        val worker = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        val retry = worker.substringAfter("else if (retryIn != null && !changed) {")
        assertTrue("a new request with its own delay, not WorkManager's back-off", retry.take(400).contains("BackupScheduler.retryIn(app, auto, retryIn)"))
        assertFalse("nothing is shown while it will be tried again", retry.take(400).substringBefore("Result.success()").contains("ended("))
        assertFalse("WorkManager's attempt count (it grows with every start, whatever ended it) decides nothing about the connection", worker.substringAfter("BackupEndings.cloudRetryMinutes").substringBefore("return if (result.end").contains("runAttemptCount"))
        assertTrue("the count is the destination's own", worker.contains("keyed?.noteEnd(result)"))
        assertFalse(worker.contains("retriesLater"))
    }

    @Test
    fun aRetryUsesItsOwnNameSoBackUpNowRunsAtOnceDuringItsWaitAndAnEndingDropsAWaitingOne() {
        val worker = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        val scheduler = worker.substringAfter("object BackupScheduler")
        val retryIn = scheduler.substringAfter("internal fun retryIn(").substringBefore("\n    }\n")
        assertTrue(retryIn.contains("UNIQUE_RETRY") && retryIn.contains("ExistingWorkPolicy.REPLACE"))
        assertFalse("a press is not queued behind the retry", scheduler.substringAfter("fun start(").substringBefore("private fun request").contains("UNIQUE_RETRY"))
        assertTrue("the retry is tagged for Stop and for the page", scheduler.substringAfter("private fun request(").substringBefore("internal fun retryIn").let { it.contains("addTag(TAG)") && it.contains("addTag(TAG_RETRY)") })
        assertTrue("an ending drops a retry that still waits", worker.substringAfter("fun ended(").take(400).contains("BackupScheduler.dropWaitingRetry(app)"))
    }
}

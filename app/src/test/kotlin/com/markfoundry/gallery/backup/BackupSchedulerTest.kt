package com.markfoundry.gallery.backup

import androidx.work.NetworkType
import androidx.work.WorkInfo
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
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
        assertEquals("an unmetered network", NetworkType.UNMETERED, cloud.requiredNetworkType)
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
    fun aStopIsCountedTwiceOverSoARetryAndAReapplicationThatBeganBeforeItStartNothingAfterIt() {
        val stopsBefore = BackupScheduler.stopsCount()
        val cancelsBefore = BackupScheduler.cancelsSeen()
        var cancelled = 0
        BackupScheduler.stopCounted { cancelled++ }
        assertEquals(1, cancelled)
        assertEquals("counted for a re-application", stopsBefore + 1, BackupScheduler.stopsCount())
        assertEquals("counted for a retry", cancelsBefore + 1, BackupScheduler.cancelsSeen())
        assertFalse(BackupScheduler.startsAfterReapply(stopsBefore, BackupScheduler.stopsCount(), "cloud:a", "cloud:a"))
        assertFalse("a retry noted before the stop is refused", BackupScheduler.retryGate.enqueue(cancelsBefore, "cloud:a", { "cloud:a" }) { error("queued after a stop") })
    }

    @Test
    fun aStartIsBoundToTheDestinationItWasAskedForAndOneAskedForNothingToTheDestinationChosenNow() {
        val tree = "content://com.android.externalstorage.documents/tree/1234-ABCD%3A"
        assertEquals("cloud:a", BackupScheduler.destinationOf(BackupConfig(cloudTarget = "cloud:a")))
        assertEquals(BackupTargetIds.saf(tree), BackupScheduler.destinationOf(BackupConfig(treeUri = tree)))
        assertNull("no destination: nothing to bind to", BackupScheduler.destinationOf(BackupConfig()))
        assertTrue(BackupScheduler.isAskedFor("cloud:a", "cloud:a"))
        assertFalse("an automatic start for the drive finds a bucket chosen", BackupScheduler.isAskedFor(BackupTargetIds.saf(tree), "cloud:a"))
        assertFalse("a start for the bucket finds a drive chosen", BackupScheduler.isAskedFor("cloud:a", BackupTargetIds.saf(tree)))
        assertFalse("a start for the bucket finds nothing chosen", BackupScheduler.isAskedFor("cloud:a", null))
        assertTrue("a start that was asked for nothing in particular runs for what is chosen", BackupScheduler.isAskedFor(null, "cloud:a"))
    }

    @Test
    fun aStartAskedForABucketDoesNothingWhenAnotherDestinationIsChosenAndStopCountsAsAStop() {
        val worker = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        val ask = "if (!BackupScheduler.isAskedFor(host.forTarget, BackupScheduler.destinationOf(config))) {"
        assertTrue("what was asked for is the work's own input", worker.contains("override val forTarget: String? get() = inputData.getString(KEY_FOR_TARGET)"))
        assertTrue("the worker asks before it does anything", worker.contains(ask))
        assertTrue("a start for another destination ends without a run", worker.substringAfter(ask).substringBefore("val auto = ").contains("return RunNext.DONE"))
        assertTrue("the re-application's start is bound to the bucket it was asked for", worker.contains("start(app, auto = auto, forTarget = target)"))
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
        val retry = worker.substringAfter("BackupEndings.afterRun(result, retryIn, changed, host.stopped)")
        assertTrue("a new request with its own delay, not WorkManager's back-off, bound to this destination", retry.take(900).contains("BackupScheduler.retryIn(app, auto, minutes, forTarget = targetId, cancelsSeen = cancelsAtStart)"))
        assertFalse("nothing is shown while it will be tried again", retry.substringAfter("RunAfter.RETRY_QUEUED ->").substringBefore("RunAfter.RETRY_REFUSED").contains("ended("))
        assertFalse("WorkManager's attempt count (it grows with every start, whatever ended it) decides nothing about the connection", worker.substringAfter("BackupEndings.cloudRetryMinutes").substringBefore("return when (after)").contains("runAttemptCount"))
        assertTrue("the count is the run's own, asked and never counted a second time here", worker.contains("val unreachable = keyed?.unreachable() ?: 0") && !worker.contains("noteEnd("))
    }

    /**
     * The race itself is pinned by behaviour in [RetryRaceTest]; this only pins that the app's scheduler is wired through the gate that test uses (WorkManager cannot
     * run in a unit test): every cancel is issued through it, a retry is queued through it, and a run notes the count before it begins.
     */
    @Test
    fun everyCancelOfTheWorkAndTheRetryGoThroughTheGateTheRaceTestUses() {
        val worker = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        val scheduler = worker.substringAfter("object BackupScheduler")
        for (fn in listOf("fun stopAndWait(context: Context) {", "fun cancelRetries(context: Context) {")) {
            assertTrue("$fn cancels through the gate", scheduler.substringAfter(fn).substringBefore("\n    }\n").contains("retryGate.cancelling {"))
        }
        assertTrue("Stop cancels through the counted stop", scheduler.substringAfter("fun stop(context: Context) {").substringBefore("\n    }\n").contains("cancelWork = { WorkManager.getInstance(context).cancelAllWorkByTag(TAG) }") && scheduler.substringAfter("internal fun stopWith(").substringBefore("\n    }\n").contains("stopCounted(cancelWork)"))
        assertTrue("the retry is queued through the gate with the count the run noted and the destination it was asked for", scheduler.substringAfter("internal fun retryIn(").substringBefore("\n    }\n").contains("retryGate.enqueue(cancelsSeen, forTarget"))
        assertTrue("the count is noted before the run begins", worker.indexOf("val cancelsAtStart = BackupScheduler.cancelsSeen()") in 1 until worker.indexOf("BackupPass.run("))
        assertFalse("no other cancel of the work", scheduler.replace("retryGate.cancelling { WorkManager.getInstance(context).cancelAllWorkByTag(TAG) }", "").replace("cancelWork = { WorkManager.getInstance(context).cancelAllWorkByTag(TAG) }", "").replace("retryGate.cancelling { wm.cancelAllWorkByTag(TAG_AUTO) }", "").replace("mobileGate.cancelling { WorkManager.getInstance(app).cancelAllWorkByTag(TAG_MOBILE) }", "").contains("cancelAllWorkByTag"))
    }

    /**
     * What the page does when the destination changes (a bucket set up, a drive chosen, "Stop using"): the choice is written and **then** the retry that waited for the old
     * one is cancelled, never before (a retry asked for in between would be queued after the cancel). The page is a composable, so this reads its source; the behaviour of the
     * gate it relies on is [RetryRaceTest].
     */
    @Test
    fun everyChangeOfDestinationCancelsTheWaitingRetryAfterTheChoiceIsWritten() {
        val page = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        val cancel = "BackupScheduler.cancelRetries(context)"
        // A bucket set up: the setup keeps the choices inside its commit (so a page that is gone cannot skip them), and cancels the old retry after them.
        val setup = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/backup/CloudSetupPage.kt" }.second)
        val stores = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "backup/cloud/CloudStores.kt" }.second)
        val kept = stores.substringAfter("fun keepNewDestination(").substringBefore("\n    }\n")
        assertTrue("a bucket set up", kept.indexOf("backup.update { it.withCloud(") in 0 until kept.indexOf("BackupScheduler.cancelRetries(app)"))
        assertTrue("and the page hands it to the commit", setup.contains("keepChoices = { done -> CloudStores.keepNewDestination(context, done) }"))
        val pick = page.substringAfter("val chosen = uri.toString()").substringBefore("BackupOutcomes.consumed(context)")
        assertTrue("a drive chosen", pick.indexOf("store.update { it.withDestination(chosen, name) }") in 0 until pick.indexOf(cancel))
        val stopUsing = page.substringAfter("if (wasCloud) {").substringBefore("BackupOutcomes.consumed(context)")
        assertTrue("Stop using", stopUsing.indexOf("configState?.update { it.withoutDestination() }") in 0 until stopUsing.indexOf(cancel))
    }

    @Test
    fun aRetryUsesItsOwnNameSoBackUpNowRunsAtOnceDuringItsWaitAndAnEndingDropsAWaitingOne() {
        val worker = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        val scheduler = worker.substringAfter("object BackupScheduler")
        val retryIn = scheduler.substringAfter("internal fun retryIn(").substringBefore("\n    }\n")
        assertTrue(retryIn.contains("UNIQUE_RETRY") && retryIn.contains("ExistingWorkPolicy.REPLACE"))
        assertTrue("it carries the destination it is for", retryIn.contains("forTarget = forTarget"))
        assertFalse("a press is not queued behind the retry", scheduler.substringAfter("fun start(").substringBefore("private fun request").contains("UNIQUE_RETRY"))
        assertTrue("the retry is tagged for Stop and for the page", scheduler.substringAfter("private fun request(").substringBefore("internal fun retryIn").let { it.contains("addTag(TAG)") && it.contains("addTag(TAG_RETRY)") })
        assertTrue("an ending drops a retry that still waits", worker.substringAfter("fun ended(").take(400).contains("BackupScheduler.dropWaitingRetry(app)"))
    }
}

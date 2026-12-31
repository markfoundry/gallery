package com.markfoundry.gallery.backup.selected

import androidx.work.NetworkType
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.backup.BackupScheduler
import com.markfoundry.gallery.backup.BackupWatchState
import com.markfoundry.gallery.backup.BigFiles
import com.markfoundry.gallery.backup.RunGuard
import com.markfoundry.gallery.backup.RunNext
import com.markfoundry.gallery.backup.SliceEnd
import com.markfoundry.gallery.ui.privacy.CoveredPage
import com.markfoundry.gallery.ui.privacy.PageAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How "Back up" for a selection is tied into the backup worker and the screens (docs/BACKUP_SELECTED.md): the pieces that need Android to run are
 * read as source, as BackupSchedulerTest reads the worker.
 */
class SelectedWiringTest {
    private fun code(path: String) = SourceScan.code(SourceScan.files().first { it.first == path }.second)

    private val worker by lazy { code("backup/BackupWorker.kt") }
    private val doWork by lazy { worker.substringAfter("suspend fun guarded(): RunNext {").substringBefore("private suspend fun runBackup()") }
    private val runBackup by lazy { worker.substringAfter("private suspend fun runBackup()").substringBefore("internal object SliceEnd") }
    private val scheduler by lazy { worker.substringAfter("object BackupScheduler") }

    @Test
    fun onlyASelectionThatMayUseMobileDataRunsOnAnyNetwork() {
        assertEquals(NetworkType.UNMETERED, BackupScheduler.constraints(auto = false, cloud = true, chargingOnly = false).requiredNetworkType)
        val mobile = BackupScheduler.constraints(auto = false, cloud = true, chargingOnly = true, anyNetwork = true)
        assertEquals(NetworkType.CONNECTED, mobile.requiredNetworkType)
        assertTrue("the charger rule is the same as for Back up now", mobile.requiresCharging())
        assertEquals("a drive needs no network either way", NetworkType.NOT_REQUIRED, BackupScheduler.constraints(auto = false, cloud = false, chargingOnly = false, anyNetwork = true).requiredNetworkType)
        assertTrue("and only the work for the requests that were allowed it asks for any network", scheduler.contains("anyNetwork = selected == SelectedWork.MOBILE"))
    }

    @Test
    fun theSelectionsWorkHasNamesOfItsOwnAndIsAppendedNeverReplacingARun() {
        val names = setOf(
            BackupScheduler.uniqueFor(auto = false), BackupScheduler.uniqueFor(auto = true),
            BackupScheduler.uniqueSelected(SelectedWork.WIFI), BackupScheduler.uniqueSelected(SelectedWork.MOBILE),
            BackupScheduler.selectedRetry(SelectedWork.WIFI), BackupScheduler.selectedRetry(SelectedWork.MOBILE),
        )
        assertEquals(6, names.size)
        assertNotEquals(SelectedWork.kindOf(mobileData = true), SelectedWork.kindOf(mobileData = false))
        val start = scheduler.substringAfter("fun startSelected(").substringBefore("internal fun uniqueSelected")
        assertTrue(start.contains("ExistingWorkPolicy.APPEND_OR_REPLACE"))
        assertTrue("its work carries the tag Stop and the page follow", scheduler.contains("if (selected != null) it.addTag(TAG_SELECTED)") && scheduler.contains(".addTag(TAG)"))
    }

    @Test
    fun aSelectionThatFindsARunGoingWaitsItsTurnAndIsNotDropped() {
        val busy = doWork.substringAfter("if (!BackupRunning.global.tryEnter())").substringBefore("try {")
        assertTrue("the rule is RunGuard's: a run with files of its own is always run again", busy.contains("return RunGuard.whenBusy(restoreActive = RestoreScheduler.active(app), ownFiles = host.keepsAsking || host.selected != null)"))
        assertEquals(RunNext.AGAIN, RunGuard.whenBusy(restoreActive = false, ownFiles = true))
        assertTrue("and the worker answers that with a retry", worker.contains("RunNext.AGAIN -> Result.retry()"))
        assertTrue("the work says which kind it is", worker.contains("override val selected: String? get() = inputData.getString(SelectedWork.KEY)"))
        assertFalse(busy.contains("RunNext.DONE"))
        assertTrue("one run at a time, for a selection too: it enters the same latch", doWork.contains("BackupRunning.global.tryEnter()"))
    }

    @Test
    fun theWorkerRunsTheSetThroughTheSameEngineTargetAndLedgerAsEveryRun() {
        assertTrue(runBackup.contains("val picked = SelectedWork.runFor(app, host.selected, cloud ?: BackupTargetIds.saf(tree!!), bucket = cloud != null)"))
        assertTrue("work with nothing waiting leaves no trace", runBackup.contains("if (picked != null && picked.isEmpty()) return RunNext.DONE"))
        assertTrue(
            "the set's files in place of the folders', and the Vault hold for both",
            runBackup.contains("(if (picked != null) SelectedWork.sources(picked, config, items, vaultDir, BackupStores.ledger(app)) else BackupPreflight.sources(config, items, vaultDir)) ?: run {"),
        )
        assertEquals("one engine for both kinds of run", 1, Regex("BackupEngine\\(").findAll(runBackup).count())
        assertTrue(runBackup.contains("BackupEngine(target, picked?.ledger(BackupStores.ledger(app)) ?: BackupStores.ledger(app), MediaStoreReader(app), config.arrangement)"))
        assertTrue("the set is told how the run ended, right after it", runBackup.substringAfter("engine.run(").substringBefore("val changed =").contains("picked?.ended(result, keyed?.let { it::isThere } ?: DrivePresence(target)::isThere, listed = { keyed?.listed() ?: true })"))
        assertTrue("its ending is saved and shown as any run's", runBackup.contains("ended(result, free)"))
    }

    @Test
    fun aSelectionsRetryIsWorkForTheSelectionAgainNeverARunOverTheFolders() {
        assertTrue(runBackup.contains("if (kind != null) BackupScheduler.retrySelectedIn(app, kind, minutes, targetId, cancelsAtStart) else"))
        // A slice Android ended for its time: the selection's own work is run again, no fresh request (that one is a run over the folders).
        assertTrue(runBackup.contains("if (wholePlan && BackupScheduler.continueSoon(app, auto, forTarget = targetId, cancelsSeen = cancelsAtStart)) {"))
        val retry = scheduler.substringAfter("internal fun retrySelectedIn(").substringBefore("\n    }\n")
        assertTrue(retry.contains("retryGate.enqueue(cancelsSeen, forTarget"))
        assertTrue(retry.contains("selectedRetry(kind), ExistingWorkPolicy.REPLACE") && retry.contains("selected = kind"))
        val cancel = scheduler.substringAfter("fun cancelRetries(").substringBefore("\n    }\n")
        assertTrue("a change of destination cancels it too", cancel.contains("wm.cancelUniqueWork(selectedRetry(kind))"))
    }

    @Test
    fun stopKeepsTheSetStoppedAndTheAppStartsAnOrphanedOneAgainWhenItOpens() {
        val stop = scheduler.substringAfter("    fun stop(context: Context) {").substringBefore("\n    }\n")
        assertTrue("the page's and the notification's Stop both go through here", stop.contains("cancelAllWorkByTag(TAG)") && stop.contains("SelectedBackups.stopped(context.applicationContext)"))
        assertFalse("the stop is written down before Stop returns, not some time after", stop.contains("launch"))
        // Stopped in Android's own list of running apps: the set is marked as by the page's Stop.
        assertTrue(runBackup.substringAfter("if (BackupStops.isUsers(stoppedBy)) {").substringBefore("}").contains("if (picked != null) SelectedBackups.stopped(app)"))
        val facade = code("backup/selected/SelectedBackups.kt")
        val opened = facade.substringAfter("fun onAppOpened(context: Context) {").substringBefore("\n    }\n")
        assertTrue("the rule is SelectedQueue's, tested in SelectedQueueTest", opened.contains("queue(app).onAppOpened(target, BackupScheduler.anyActive(workStates(app, BackupScheduler.TAG_SELECTED)))"))
        assertTrue("Back up on the card lets a stopped set go on", facade.substringAfter("fun resume(context: Context) {").substringBefore("\n    }\n").contains("queue(app).resume(target)"))
        assertTrue(facade.substringAfter("fun retry(context: Context) {").substringBefore("\n    }\n").contains("queue(app).retry(target)"))
        assertTrue("and the queue starts the selection's own work", facade.contains("SelectedQueue(store(app), { target, mobileData -> BackupScheduler.startSelected(app, target, mobileData) })"))
        val root = code("ui/AppRoot.kt")
        assertTrue(root.substringAfter("LifecycleResumeEffect(backUpSelected) {").substringBefore("onPauseOrDispose").contains("backUpSelected.onAppOpened()"))
    }

    @Test
    fun aSelectionsEndingLeavesTheFoldersWaitingRetryAlone() {
        val ended = runBackup.substringAfter("fun ended(").substringBefore("fun nothing(")
        assertTrue(ended.contains("if (wholePlan) BackupScheduler.dropWaitingRetry(app)"))
        assertEquals("and it is dropped nowhere else in a run", 1, Regex("dropWaitingRetry\\(").findAll(runBackup).count())
        assertTrue("the set is known before the first ending can be written", runBackup.indexOf("val picked = SelectedWork.runFor(") < runBackup.indexOf("fun ended("))
    }

    @Test
    fun aSelectionsRunTellsTheLibrarysWatchNothingAndTheLargeFileRuleLeavesItAlone() {
        // One value says which kind of run it is (docs/BACKUP_UNATTENDED.md section 11).
        assertTrue(runBackup.contains("val wholePlan = picked == null"))
        // The library's failed reads are counted in one place for both kinds, by the run itself (RunGuardTest): not by the work's attempt
        // count, which for a selection also grows with every wait behind a run.
        val read = runBackup.substringAfter("if (items == null) {").substringBefore("val vaultDir")
        assertTrue(read.contains("RunGuard.libraryFailed(s)"))
        assertFalse(runBackup.contains("runAttemptCount") || runBackup.contains("host.attempt"))
        // A file the user chose is never left out for its size, no cut of it is counted, and its slice that copied nothing never holds the
        // automatic backup nor ends the set's work.
        assertTrue(runBackup.contains("val taken = BigFiles.forRun(sources, watch.flow.value, background && wholePlan, System.currentTimeMillis())"))
        assertTrue(runBackup.contains("if (wholePlan && (watch.flow.value.cuts.isNotEmpty() || (background && BackupWhy.isTimeLimit(stoppedBy) && runLog.cut.isNotEmpty()))) {"))
        assertTrue(runBackup.contains("when (SliceEnd.afterStop(byUser, stoppedBy, background && wholePlan, result.copied, cutCounted)) {"))
        for (copied in listOf(0, 3)) {
            assertEquals("never HOLD without the background flag", SliceEnd.Next.CONTINUE_FRESH, SliceEnd.afterStop(byUser = false, stopCode = androidx.work.WorkInfo.STOP_REASON_TIMEOUT, background = false, copied = copied))
        }
        val big = BackupWatchState(bigFromBytes = 1, bigAtMs = 10)
        val file = com.markfoundry.sealedbucket.domain.BackupSource("DCIM/Camera/a", "a", "DCIM/Camera/", 900L * 1024 * 1024, 5, 5, 7, "video/mp4")
        assertEquals("with the flag off every file is taken", listOf(file), BigFiles.forRun(listOf(file), big, background = false, nowMs = 20))
        assertEquals(emptyList<Any>(), BigFiles.forRun(listOf(file), big, background = true, nowMs = 20))
        // The daily limit's line and notice are the library's.
        assertTrue(runBackup.contains("if (wholePlan && BackupWhy.isForegroundLimit(stoppedBy)) BackupLimits.reached(app, result.remaining)"))
    }

    @Test
    fun changedRulesStartEachKindOfWorkAgainOnlyIfItWasActive() {
        val reapply = scheduler.substringAfter("fun reapplyRules(").substringBefore("internal class ReapplyStarts")
        assertTrue(reapply.contains("val again = reapplyStarts(plan, infos.filterNot { TAG_SELECTED in it.tags }.map { it.state } + listOfNotNull(job), infos.filter { TAG_SELECTED in it.tags }.map { it.state })"))
        assertTrue("read before anything is cancelled", reapply.indexOf("val again = reapplyStarts(") < reapply.indexOf("stopAndWait(app)"))
        val after = reapply.substringAfter("if (!startsAfterReapply(")
        assertTrue(after.substringAfter("if (again.folders) {").substringBefore("SelectedBackups.afterRulesChanged").contains("start(app, auto = auto, forTarget = target)"))
        assertTrue("a selection's work is never put back as an automatic run", after.contains("&& TAG_SELECTED !in it.tags }.map { TAG_AUTO in it.tags }"))
        assertTrue(after.contains("SelectedBackups.afterRulesChanged(app, target, again.selection)"))
        assertEquals("no start of a run over the folders that is not asked for", 1, Regex("[^a-zA-Z]start\\(app").findAll(reapply).count())
    }

    @Test
    fun stopUsingADestinationForgetsItsSelections() {
        val forget = code("backup/cloud/CloudStores.kt").substringAfter("fun forgetNow(context: Context, targetId: String?)").substringBefore("\n    }\n")
        val gone = forget.indexOf("targetId?.let { SelectedBackups.forgetDestination(app, it) }")
        assertTrue("a bucket's, after its ledger rows", gone > forget.indexOf("BackupStores.ledger(app).clear(it)"))
        assertTrue("and before its key and its journal: a kill in between leaves no file marked as sent without a journal", gone < forget.indexOf("forgetKeys()") && gone < forget.indexOf("clearLocal(app)"))
        assertTrue("a setup of the same place tells the set too", code("ui/backup/CloudSetupPage.kt").contains("forgetSelections = { id -> SelectedBackups.forgetDestination(context, id) }"))
        val page = code("ui/backup/BackupEntry.kt")
        assertTrue(page.contains("val oldTarget = targetId"))
        assertTrue("a drive's", page.substringAfter("configState?.update { it.withoutDestination() }").substringBefore("BackupOutcomes.consumed(context)").contains("if (oldTarget != null) withContext(Dispatchers.IO) { SelectedBackups.forgetDestination(context, oldTarget) }"))
        assertTrue(code("backup/selected/SelectedBackups.kt").contains("fun forgetDestination(context: Context, target: String) = store(context).forget(target)"))
    }

    @Test
    fun aChangedDestinationDropsTheOldOnesSelectionsAtOnce() {
        val cancel = scheduler.substringAfter("fun cancelRetries(").substringBefore("\n    }\n")
        assertTrue("every change of destination ends here, after the change", cancel.contains("SelectedBackups.destinationChanged(context)"))
        val changed = code("backup/selected/SelectedBackups.kt").substringAfter("fun destinationChanged(context: Context) {").substringBefore("\n    }\n")
        assertTrue(changed.contains("store(app).keepOnly(BackupScheduler.destinationOf(BackupStores.config(app).flow.value) ?: NO_DESTINATION)"))
        assertTrue("a drive chosen", code("ui/backup/BackupEntry.kt").substringAfter("store.update { it.withDestination(chosen, name) }").take(120).contains("BackupScheduler.cancelRetries(context)"))
        assertTrue("a bucket set up", code("backup/cloud/CloudStores.kt").substringAfter("backup.update { it.withCloud(").take(400).contains("BackupScheduler.cancelRetries(app)"))
    }

    @Test
    fun stopWritesOneLineOnTheThreadThatPressedIt() {
        val store = code("backup/selected/SelectedStore.kt")
        assertTrue(store.contains("change(JSONObject().put(EVENT, STOP).put(TARGET, target), light = true) { it.stopped(target) }"))
        assertTrue(store.contains("if (rewrite || (written && !light && lines >= compactEvery)) compact()"))
    }

    @Test
    fun theWorkerIsHandedTheVaultHoldBeforeTheSet() {
        val seam = code("backup/selected/SelectedQueue.kt").substringAfter("fun sources(run: SelectedRun")
        assertTrue(seam.contains("if (VaultImportHold.isOpen(vaultDir)) null else run.sources(items, config.folderOnThisPhone, ledger)"))
    }

    @Test
    fun aCoveredViewerPageDoesNotOfferBackUp() {
        assertFalse(CoveredPage.offers(PageAction.BACK_UP, covered = true))
        assertTrue(CoveredPage.offers(PageAction.BACK_UP, covered = false))
        val viewer = code("ui/viewer/ViewerScreen.kt")
        assertTrue(viewer.contains("if (onBackUp != null && item.id >= 0 && item.source == null && CoveredPage.offers(PageAction.BACK_UP, covered))"))
        assertTrue("an item in the Trash has no Back up", viewer.substringAfter("private fun moreMenu(").substringBefore("return buildList").contains("if (item.expiresSec > 0)"))
    }

    @Test
    fun theSelectionBarAndTheBackUpPageUseTheSameWords() {
        val bar = code("ui/components/SelectionBar.kt")
        assertTrue(bar.contains("MenuAction(SelectedText.MENU, Icons.Outlined.Backup)") && bar.contains("backUp(selection.selected(items))"))
        val page = code("ui/backup/BackupEntry.kt")
        assertTrue(page.contains("SelectedText.card(selected, it, running = work.selectedRunning, queued = work.active && !work.selectedRunning)"))
        assertTrue(page.contains("if (failed) SelectedBackups.retry(context) else SelectedBackups.resume(context)"))
        assertTrue(page.contains("BannerAction(SelectedText.FORGET) { scope.launch(Dispatchers.IO) { SelectedBackups.forget(context) } }"))
        val host = code("ui/backup/BackUpSelected.kt")
        assertTrue("the snackbar links to the Back up page", host.contains("say(SelectedText.started(plan), open = true)") && host.contains("if (r == SnackbarResult.ActionPerformed) openBackup()"))
        assertTrue("mobile data is asked in a dialog, once, and nothing else is", host.contains("is AskPlan.MobileData -> asking = Asking(chosen, covered, plan.sorted)") && Regex("AlertDialog\\(").findAll(host).count() == 1)
    }
}

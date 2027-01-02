package com.markfoundry.gallery.backup

import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.gallery.SourceScan
import com.markfoundry.sealedbucket.domain.BackupSource
import com.markfoundry.gallery.perf.DeviceState
import com.markfoundry.gallery.perf.JobPriority
import com.markfoundry.gallery.perf.Reason
import com.markfoundry.gallery.perf.SavedPause
import com.markfoundry.gallery.perf.ScanCondition
import com.markfoundry.gallery.perf.ScanGate
import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.gallery.perf.ScanPacer
import com.markfoundry.gallery.perf.ScanRunner
import com.markfoundry.gallery.perf.ScanStatusHub
import com.markfoundry.gallery.perf.Thermal
import com.markfoundry.sealedbucket.backup.BackupControl
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEndings
import com.markfoundry.sealedbucket.backup.BackupProgress
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.BackupTarget
import com.markfoundry.sealedbucket.backup.DriveEngine
import com.markfoundry.sealedbucket.backup.FileBackupTarget
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import java.io.File
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A backup behind the pacer and not the gate (docs/EFFICIENCY.md), through a real [ScanRunner], [ScanPacer] and
 * [BackupEngine]: what a run does on a phone that is to be left alone ("Back up now" too: it ends, it never waits), that a stop
 * for the phone's sake ends the run at a file boundary with every file so far in the ledger and none counted as failed, that the
 * Vault-import hold still wins while the pacer sleeps, and that the worker asks before it reads, lists or shows anything.
 */
open class BackupPassTest {
    /** The engine these cases run on: each runs on both. */
    internal open val on = DriveEngine.KOTLIN

    @get:Rule val tmp = TemporaryFolder()

    private val phone = MemoryPhone()
    private val ledger = MemoryLedger()
    private var clock = 1_800_000_000_000L
    private val hub = ScanStatusHub(null as SavedPause?, { }, { 0L })
    private var device = DeviceState()
    private var cpu = 0L
    private var sleeps = 0
    private var onSleep: (Int) -> Unit = {}

    /** A run never waits out a pause in the process: a pacer that does would sleep for ever on a fixed phone, so it fails here instead of hanging. */
    private fun sleep() {
        sleeps++
        if (sleeps > 1_000) throw AssertionError("the run waited in the process for the phone to recover")
        onSleep(sleeps)
    }
    private var stopped = false

    /** An unfinished import into the Vault (its journal file exists). */
    private var vault = false
    private val runner = ScanRunner(ScanGate(), hub) { job, owner, stop ->
        ScanPacer(job, { device }, { 0L }, { cpu }, { sleep() }, stop, { c, b -> hub.report(job.name, c, b, owner) }).also { it.begin() }
    }

    private val auto = BackupPass.job(auto = true)
    private val now = BackupPass.job(auto = false)
    private val stop = { stopped }

    private fun root(): File = File(tmp.root, "drive").also { it.mkdirs() }

    private fun filesAt(root: File): List<String> = root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).invariantSeparatorsPath }.sorted().toList()

    private fun line() = hub.conditions.value[BackupPass.JOB]

    private fun files(n: Int): List<BackupSource> = (1..n).map { phone.add(it.toLong()) }

    private fun engine(target: BackupTarget) = on.of(target, ledger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }

    /** What the worker does: ask first, then run with the pacer, whose stop test includes the Vault hold. Null: it was deferred. */
    private fun worker(job: ScanJob, target: BackupTarget, sources: List<BackupSource>, between: (() -> Boolean) -> () -> Boolean = { it }, progress: (BackupProgress) -> Unit = {}): BackupResult? {
        if (BackupPass.deferred(runner, job, stop)) return null
        return BackupPass.run(runner, job, { stop() || vault }) { pacing ->
            engine(target).run(sources, BackupControl(stop = stop, progress = progress, hold = { vault }, between = between { pacing.between() }, pausedFor = { pacing.deferredFor?.let(PacerPause::kind) }))
        }
    }

    // --- The job ---

    @Test
    fun theJobHasItsOwnNameAnAutomaticStartIsAutomaticAndBackUpNowIsManualAndBothAreUnattended() {
        assertEquals("Backup", BackupPass.JOB)
        assertEquals(JobPriority.AUTOMATIC, auto.priority)
        assertEquals(JobPriority.MANUAL, now.priority)
        assertTrue(auto.unattended)
        assertTrue("Back up now ends at a file boundary on a paused phone instead of waiting in the process", now.unattended)
    }

    // --- An automatic start on a phone that is to be left alone ---

    @Test
    fun anAutomaticStartOnBatterySaverIsDeferredBeforeAnythingIsReadAndItsLineStaysUp() {
        device = DeviceState(batterySaver = true)
        val other = runner.gate.tryAcquire(ScanJob("Smart search", JobPriority.MANUAL))!!
        val sources = files(3)
        val target = FileBackupTarget(root())
        assertNull("deferred: the engine never ran", worker(auto, target, sources))
        assertTrue("nothing was opened or listed", phone.opens.isEmpty())
        assertTrue(ledger.records(target.id).isEmpty())
        assertEquals(ScanCondition.Paused(Reason.BATTERY_SAVER), line())
        assertTrue("another scan holds the gate: the backup neither waited for it nor pushed it out", !other.shouldYield())
        other.close()
        // Battery saver went off: the next try runs, copies everything and the line goes.
        device = DeviceState()
        val result = worker(auto, target, sources)!!
        assertEquals(BackupEnd.Complete, result.end)
        assertEquals(3, result.copied)
        assertNull(line())
    }

    @Test
    fun anAutomaticStartOnALowBatteryOrAHotPhoneIsDeferredToo() {
        val target = FileBackupTarget(root())
        device = DeviceState(charging = false, batteryPercent = 12)
        assertNull(worker(auto, target, files(1)))
        assertEquals(ScanCondition.Paused(Reason.LOW_BATTERY), line())
        device = DeviceState(thermalStatus = Thermal.SEVERE)
        assertNull(worker(auto, target, files(1)))
        assertEquals(ScanCondition.Paused(Reason.THERMAL), line())
        assertTrue(phone.opens.isEmpty())
    }

    @Test
    fun backUpNowOnBatterySaverIsDeferredLikeAnAutomaticStartAndRetriedWhenTheBatteryIsFine() {
        device = DeviceState(batterySaver = true)
        val target = FileBackupTarget(root())
        assertNull(worker(now, target, files(2)))
        assertTrue(phone.opens.isEmpty())
        assertEquals(ScanCondition.Paused(Reason.BATTERY_SAVER), line())
        assertEquals("nothing waited in the process", 0, sleeps)
        device = DeviceState()
        val result = worker(now, target, files(2))!!
        assertEquals(BackupEnd.Complete, result.end)
        assertEquals(2, result.copied)
        assertNull(line())
    }

    // --- A run that is stopped for the phone's sake ---

    @Test
    fun aRunTheBudgetStopsMidWayKeepsEveryFileSoFarCountsNoFailureAndGoesOnLater() {
        val sources = files(5)
        val target = FileBackupTarget(root())
        // The phone gets hot while the second file is finished.
        val result = worker(auto, target, sources, progress = { if (it.done == 2) device = DeviceState(thermalStatus = Thermal.SEVERE) })!!
        assertEquals("stopped, not failed", BackupEnd.Stopped, result.end)
        assertEquals(2, result.copied)
        assertEquals(0, result.failed)
        assertEquals(3, result.remaining)
        assertEquals("both copies are in the ledger", 2, ledger.records(target.id).size)
        assertEquals(listOf("2026/12/IMG_1.jpg", "2026/12/IMG_2.jpg"), filesAt(root()))
        assertEquals("no half-written file is left", 0, filesAt(root()).count { it.endsWith(".photos-part") })
        assertEquals(ScanCondition.Paused(Reason.THERMAL), line())
        assertNull(runner.gate.state.value.holder)
        // It cooled: the next run does the other three.
        device = DeviceState()
        val again = worker(auto, target, sources)!!
        assertEquals(BackupEnd.Complete, again.end)
        assertEquals(3, again.copied)
        assertEquals(5, ledger.records(target.id).size)
        assertNull(line())
    }

    @Test
    fun aBackUpNowOnAPhoneThatGetsHotEndsAtAFileBoundaryAndNeverWaitsInTheProcess() {
        val sources = files(4)
        val target = FileBackupTarget(root())
        val result = worker(now, target, sources, progress = { if (it.done == 2) device = DeviceState(thermalStatus = Thermal.SEVERE) })!!
        assertEquals(BackupEnd.Stopped, result.end)
        assertEquals(2, result.copied)
        assertEquals(0, result.failed)
        assertEquals("it did not sleep to wait the pause out", 0, sleeps)
        assertEquals(ScanCondition.Paused(Reason.THERMAL), line())
        device = DeviceState()
        assertEquals(BackupEnd.Complete, worker(now, target, sources)!!.end)
        assertEquals(4, ledger.records(target.id).size)
    }

    @Test
    fun theSystemEndingARunMidWayIsAStoppedRunNotAFailureAndNothingIsShown() {
        val sources = files(5)
        val target = FileBackupTarget(root())
        // A background run is cut after about ten minutes (no foreground service when it was retried from the background).
        val result = worker(auto, target, sources, progress = { if (it.done == 2) stopped = true })!!
        assertEquals(BackupEnd.Stopped, result.end)
        assertEquals(0, result.failed)
        assertEquals(2, ledger.records(target.id).size)
        assertNull("a stop the user did not ask for is not shown: WorkManager runs it again", BackupEndings.toShow(result, cancelledByUser = false))
        assertEquals("the line is not a pause", null, line())
        stopped = false
        assertEquals("and the next slice goes on", BackupEnd.Complete, worker(auto, target, sources)!!.end)
        assertEquals(5, ledger.records(target.id).size)
    }

    // --- The Vault hold wins while the pacer sleeps ---

    @Test
    fun anImportIntoTheVaultThatBeginsWhileThePacerSleepsEndsTheRunAsHeldAndCopiesNoMore() {
        val sources = files(4)
        val target = FileBackupTarget(root())
        // CPU per file makes the duty cycle sleep (in slices of 100 ms); the journal appears during the first sleep.
        onSleep = { if (it == 1) vault = true }
        val result = worker(now, target, sources, progress = { cpu += 1_000 })!!
        assertEquals(BackupEnd.Held, result.end)
        assertEquals(1, result.copied)
        assertEquals(0, result.failed)
        assertEquals("the photos moved into the Vault are not copied from the stale list", listOf("2026/12/IMG_1.jpg"), filesAt(root()))
        assertTrue("it stopped sleeping at once: the pacer's stop test looks at the hold", sleeps <= 2)
    }

    // --- Nothing is left to wait for after the last file ---

    @Test
    fun aPhoneThatGetsHotAfterTheLastFileDoesNotTurnACompleteRunIntoAStoppedOne() {
        val sources = files(3)
        val target = FileBackupTarget(root())
        val result = worker(auto, target, sources, progress = { if (it.done == 3) device = DeviceState(thermalStatus = Thermal.SEVERE) })!!
        assertEquals(BackupEnd.Complete, result.end)
        assertEquals(3, result.copied)
        assertNull("no stale Paused line", line())
    }

    // --- The pacer is asked after every file ---

    @Test
    fun everyFileAsksThePacerIncludingOnesThatWereAlreadyOnTheDrive() {
        val sources = files(3)
        val target = FileBackupTarget(root())
        var asked = 0
        worker(auto, target, sources, between = { next -> { asked++; next() } })!!
        assertEquals("after each of the three copies but the last", 2, asked)
        // The ledger is lost; the drive still has the files: each is compared (read twice), found there, and still paced.
        ledger.clear(target.id)
        asked = 0
        val result = worker(auto, target, sources, between = { next -> { asked++; next() } })!!
        assertEquals(3, result.alreadyThere)
        assertEquals("after each of the three files found already there but the last", 2, asked)
    }

    @Test
    fun aPacerThatSaysStopOnAFileAlreadyThereEndsTheRunWithThatFileRecorded() {
        val sources = files(3)
        val target = FileBackupTarget(root())
        worker(auto, target, sources)!!
        ledger.clear(target.id)
        val result = worker(auto, target, sources, between = { { false } })!!
        assertEquals(BackupEnd.Stopped, result.end)
        assertEquals(1, result.alreadyThere)
        assertEquals(1, ledger.records(target.id).size)
        assertEquals(0, result.failed)
    }

    // --- The worker's order, and that it never takes the gate ---

    private val workerSource = File("src/main/kotlin/com/markfoundry/gallery/backup/BackupWorker.kt").readText()
    private fun code(text: String) = text.lines().filterNot { it.trim().startsWith("//") || it.trim().startsWith("*") || it.trim().startsWith("/*") }.joinToString("\n")

    /** The text of the function whose declaration starts with [signature]: from its `{` to the matching `}`. */
    private fun body(src: String, signature: String): String {
        val at = src.indexOf(signature)
        assertTrue("$signature not found", at >= 0)
        val open = src.indexOf('{', at)
        return src.substring(open, SourceScan.close(src, open) + 1)
    }

    @Test
    fun theWorkerAsksTheBudgetBeforeItReadsTheLibraryListsTheDriveOrShowsANotificationThenRunsPaced() {
        val src = code(workerSource)
        val asks = src.indexOf("BackupPass.deferral(")
        val library = src.indexOf("MediaSource.read(")
        val foreground = src.indexOf("host.show(BackupNotices.of(null))")
        val run = src.indexOf("BackupPass.run(")
        assertTrue("the worker asks", asks > 0)
        assertTrue("before the library is read", asks < library)
        assertTrue("before the notification", asks < foreground)
        assertTrue("and the paced run comes after the foreground", foreground < run)
        assertTrue("the engine's pacer is the one the run was given", src.contains("between = { pacing.between() }"))
        assertTrue("and so is the reason of its pause, which decides whether uploads in flight finish", src.contains("pausedFor = { pacing.deferredFor?.let(PacerPause::kind) },"))
        assertTrue("the pacer's stop test is the run's own and the Vault hold", src.contains("BackupPass.run(Perf.runner, job, { stop() || vaultOpen() })"))
        assertTrue("and the engine's own hold is the same watcher", src.contains("hold = vaultOpen,") && src.contains("stop = stop,"))
    }

    @Test
    fun aDeferredRunIsRetriedNotSucceededAndAnAutomaticStartChecksItsSettingFirst() {
        val src = code(workerSource)
        assertTrue("a deferred run asks WorkManager to run it again", src.contains("val deferral = BackupPass.deferral(Perf.runner, job, stop)") && src.substringAfter("if (deferral.deferred) {").take(400).contains("return if (stop()) RunNext.DONE else RunNext.AGAIN"))
        assertTrue("and that is a retry of the work", src.contains("RunNext.AGAIN -> Result.retry()") && src.contains("RunNext.DONE -> Result.success()"))
        assertTrue("the job is built from the run's own auto flag", src.contains("val job = BackupPass.job(auto)"))
        val check = src.indexOf("if (auto && !BackupScheduler.autoStillOn(config.isCloud, config.autoOnOpen) { CloudStores.config(app).flow.value.autoBackup })")
        assertTrue("an automatic start whose setting was turned off ends at once", check > 0 && check < src.indexOf("BackupPass.deferral("))
        assertTrue("a run the system stopped is retried, never reported", src.substringAfter("SliceEnd.Next.RUN_AGAIN -> {").take(300).contains("RunNext.AGAIN") && src.contains("when (val next = SliceEnd.afterStop(byUser, stoppedBy, background, result.copied, cutCounted || mobileCut))"))
    }

    @Test
    fun theLineIsClearedWhereNothingWillRunAndTurningAutomaticOffCancelsAWaitingStart() {
        val src = code(workerSource)
        assertTrue(body(src, "fun stop(context: Context)").contains("Perf.status.clear(BackupPass.JOB)"))
        assertTrue(body(src, "fun stopAndWait(context: Context)").contains("Perf.status.clear(BackupPass.JOB)"))
        val cancel = body(src, "fun cancelWaitingAutomatic(context: Context)")
        assertTrue(cancel.contains("cancelUniqueWork(UNIQUE_AUTO)"))
        assertTrue("only a queued start is cancelled", cancel.contains("if (!waiting(wm.getWorkInfosForUniqueWork(UNIQUE_AUTO).get().map { it.state })) return@launch"))
        assertTrue(
            "the shared line goes only when no Back up now is queued or running",
            cancel.contains("if (clearsLine(wm.getWorkInfosForUniqueWork(UNIQUE_NOW).get().map { it.state })) Perf.status.clear(BackupPass.JOB)"),
        )
        val page = code(File("src/main/kotlin/com/markfoundry/gallery/ui/backup/BackupEntry.kt").readText())
        assertTrue("the switch cancels the waiting start when it goes off", page.contains("if (!turnOn) BackupScheduler.cancelWaitingAutomatic(context)"))
        assertTrue("the page words a pause with what the user can do about it", page.contains("rememberScanCondition(BackupPass.JOB)?.let(BackupPageText::pausedLine)"))
        assertTrue(
            "and, after a restart, shows what the phone says now for a run that is queued",
            page.contains("Perf.pauseNow(BackupPass.job(auto = true))?.let { Perf.status.showIfAbsent(BackupPass.JOB, it) }"),
        )
        val perf = code(File("src/main/kotlin/com/markfoundry/gallery/perf/Perf.kt").readText())
        assertTrue("the pause comes from the phone's state, by the budget's own rules", perf.contains("fun pauseNow(job: ScanJob): ScanCondition.Paused? = if (ready) ScanBudget.pauseNow(deviceState(), job) else null"))
    }

    @Test
    fun aBackupIsNeverBehindTheGate() {
        // The run is the engine's (cloud/CloudBackup.kt, cloud/engine/EngineDriveOf.kt): read by its path under the package.
        for (f in listOf("BackupWorker.kt", "BackupPass.kt", "cloud/CloudBackup.kt", "cloud/engine/EngineDriveOf.kt")) {
            val src = code(SourceScan.files().first { it.first == "backup/$f" }.second.readText())
            assertFalse("$f takes the gate", Regex("""\bgated\(|gate\.|tryAcquire|acquireWithin""").containsMatchIn(src))
        }
    }

    @Test
    fun theRetryRequestCarriesTheShortLinearBackoffAndNeedsNoIdlePhone() {
        val src = code(workerSource)
        val request = Regex("""OneTimeWorkRequestBuilder<BackupWorker>\(\)[\s\S]*?\.addTag\(TAG\)""").find(src)!!.value
        // Linear, with the base of BackupScheduler.backoffSeconds (the scan policy's two minutes for a drive, a shorter one for a cloud run: BackupSchedulerTest).
        assertTrue(request.contains("setBackoffCriteria(BackoffPolicy.LINEAR, backoffSeconds(cloud), TimeUnit.SECONDS)"))
        assertFalse("WorkManager throws for a back-off on work that needs an idle phone", request.contains("setRequiresDeviceIdle"))
    }
}

class BackupPassRustTest : BackupPassTest() {
    override val on = DriveEngine.RUST
}

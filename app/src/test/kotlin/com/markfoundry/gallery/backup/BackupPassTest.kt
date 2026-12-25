package com.markfoundry.gallery.backup

import com.markfoundry.gallery.domain.BackupArrangement
import com.markfoundry.gallery.domain.BackupSource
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
 * [BackupEngine]: what an automatic start does on a phone that is to be left alone, what "Back up now" does, that a stop for
 * the phone's sake ends the run at a file boundary with every file so far in the ledger and none counted as failed, and
 * that the worker asks before it reads, lists or shows anything.
 */
class BackupPassTest {
    @get:Rule val tmp = TemporaryFolder()

    private val phone = Phone()
    private val ledger = MemoryLedger()
    private var clock = 1_800_000_000_000L
    private val hub = ScanStatusHub(null as SavedPause?, { }, { 0L })
    private var device = DeviceState()
    private var sleeps = 0
    private var onSleep: (Int) -> Unit = {}
    private var stopped = false
    private val runner = ScanRunner(ScanGate(), hub) { job, owner, stop ->
        ScanPacer(job, { device }, { 0L }, { 0L }, { sleeps++; onSleep(sleeps) }, stop, { c, b -> hub.report(job.name, c, b, owner) }).also { it.begin() }
    }

    private val auto = BackupPass.job(auto = true)
    private val now = BackupPass.job(auto = false)
    private val stop = { stopped }

    private fun root(): File = File(tmp.root, "drive").also { it.mkdirs() }

    private fun filesAt(root: File): List<String> = root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).invariantSeparatorsPath }.sorted().toList()

    private fun line() = hub.conditions.value[BackupPass.JOB]

    private fun files(n: Int): List<BackupSource> = (1..n).map { phone.add(it.toLong()) }

    private fun engine(target: BackupTarget) = BackupEngine(target, ledger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }

    /** What the worker does: ask first, then run with the pacer. Null: it was deferred. */
    private fun worker(job: ScanJob, target: BackupTarget, sources: List<BackupSource>, between: (() -> Boolean) -> () -> Boolean = { it }, progress: (BackupProgress) -> Unit = {}): BackupResult? {
        if (BackupPass.deferred(runner, job, stop)) return null
        return BackupPass.run(runner, job, stop) { pacing ->
            engine(target).run(sources, BackupControl(stop = stop, progress = progress, between = between { pacing.between() }))
        }
    }

    // --- The job ---

    @Test
    fun theJobHasItsOwnNameAnAutomaticStartIsAutomaticAndBackUpNowIsManual() {
        assertEquals("Backup", BackupPass.JOB)
        assertEquals(JobPriority.AUTOMATIC, auto.priority)
        assertTrue(auto.unattended)
        assertEquals(JobPriority.MANUAL, now.priority)
        assertFalse("Back up now never waits for the charger", now.unattended)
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
    fun backUpNowRunsOnBatterySaverBecauseTheUserAsked() {
        device = DeviceState(batterySaver = true)
        val result = worker(now, FileBackupTarget(root()), files(2))!!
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
    fun aRunTheUserStartedWaitsOutAPauseInTheProcessAndGoesOnWhenThePhoneRecovers() {
        val sources = files(3)
        val target = FileBackupTarget(root())
        // Hot after the first file; cool again after a few waits. Nothing in the engine sleeps: the pacer does.
        onSleep = { if (it == 4) device = DeviceState() }
        val result = worker(now, target, sources, progress = { if (it.done == 1) device = DeviceState(thermalStatus = Thermal.SEVERE) })!!
        assertEquals(BackupEnd.Complete, result.end)
        assertEquals(3, result.copied)
        assertTrue("it waited", sleeps >= 4)
        assertNull(line())
    }

    @Test
    fun stopEndsAWaitForAPauseAtOnceAndKeepsWhatWasCopied() {
        val sources = files(3)
        val target = FileBackupTarget(root())
        onSleep = { if (it == 3) stopped = true }
        val result = worker(now, target, sources, progress = { if (it.done == 1) device = DeviceState(thermalStatus = Thermal.SEVERE) })!!
        assertEquals(BackupEnd.Stopped, result.end)
        assertEquals(1, result.copied)
        assertEquals(0, result.failed)
        assertEquals(1, ledger.records(target.id).size)
        assertNull("a stop that is not a deferral leaves no 'Paused' line", line())
    }

    // --- The pacer is asked after every file ---

    @Test
    fun everyFileAsksThePacerIncludingOnesThatWereAlreadyOnTheDrive() {
        val sources = files(3)
        val target = FileBackupTarget(root())
        var asked = 0
        worker(auto, target, sources, between = { next -> { asked++; next() } })!!
        assertEquals("three copies", 3, asked)
        // The ledger is lost; the drive still has the files: each is compared (read twice), found there, and still paced.
        ledger.clear(target.id)
        asked = 0
        val result = worker(auto, target, sources, between = { next -> { asked++; next() } })!!
        assertEquals(3, result.alreadyThere)
        assertEquals("three files found already there", 3, asked)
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

    @Test
    fun theWorkerAsksTheBudgetBeforeItReadsTheLibraryListsTheDriveOrShowsANotificationThenRunsPaced() {
        val src = code(workerSource)
        val asks = src.indexOf("BackupPass.deferred(")
        val library = src.indexOf("MediaSource.read(")
        val foreground = src.indexOf("goForeground(notifier)")
        val run = src.indexOf("BackupPass.run(")
        assertTrue("the worker asks", asks > 0)
        assertTrue("before the library is read", asks < library)
        assertTrue("before the notification", asks < foreground)
        assertTrue("and the paced run comes after the foreground", foreground < run)
        assertTrue("the engine's pacer is the one the run was given", src.contains("between = { pacing.between() }"))
        assertTrue("the run's stop test is the pacer's", src.contains("BackupPass.run(Perf.runner, job, stop)") && src.contains("stop = stop"))
    }

    @Test
    fun aBackupIsNeverBehindTheGate() {
        for (f in listOf("BackupWorker.kt", "BackupPass.kt", "BackupEngine.kt")) {
            val src = code(File("src/main/kotlin/com/markfoundry/gallery/backup/$f").readText())
            assertFalse("$f takes the gate", Regex("""\bgated\(|gate\.|tryAcquire|acquireWithin""").containsMatchIn(src))
        }
    }

    @Test
    fun theRetryRequestCarriesTheShortLinearBackoffAndNeedsNoIdlePhone() {
        val src = code(workerSource)
        val request = Regex("""OneTimeWorkRequestBuilder<BackupWorker>\(\)[\s\S]*?\.addTag\(TAG\)""").find(src)!!.value
        assertTrue(request.contains("setBackoffCriteria(BackoffPolicy.LINEAR, ScanPolicy.RETRY_MINUTES, TimeUnit.MINUTES)"))
        assertFalse("WorkManager throws for a back-off on work that needs an idle phone", request.contains("setRequiresDeviceIdle"))
    }
}

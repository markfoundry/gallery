package com.markfoundry.gallery.ml

import com.markfoundry.gallery.backup.BackupPass
import com.markfoundry.gallery.data.CleanupEngine
import com.markfoundry.gallery.data.PlaceIndex
import com.markfoundry.gallery.ml.ocr.LiveTextRuntime
import com.markfoundry.gallery.ml.smart.SmartRuntime
import com.markfoundry.gallery.perf.DeviceState
import com.markfoundry.gallery.perf.JobPriority
import com.markfoundry.gallery.perf.Pacing
import com.markfoundry.gallery.perf.Reason
import com.markfoundry.gallery.perf.SavedPause
import com.markfoundry.gallery.perf.ScanCondition
import com.markfoundry.gallery.perf.ScanGate
import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.gallery.perf.ScanPacer
import com.markfoundry.gallery.perf.ScanRunner
import com.markfoundry.gallery.perf.ScanStatusHub
import com.markfoundry.gallery.perf.Thermal
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The order of events in a scan worker: gate first, notification second, and a hot phone costs nothing. */
class WorkerPassTest {
    private val auto = ScanJob("People", JobPriority.AUTOMATIC)
    private val manual = ScanJob("People", JobPriority.MANUAL)

    private val hub = ScanStatusHub(null as SavedPause?, { }, { 0L })
    private var device = DeviceState()
    private val runner = ScanRunner(ScanGate(), hub) { job, owner, stop ->
        ScanPacer(job, { device }, { 0L }, { 0L }, { }, stop, { c, b -> hub.report(job.name, c, b, owner) }).also { it.begin() }
    }

    private fun run(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking { withTimeout(10_000) { block() } }

    @Test
    fun aScanNowIsManualOnlyOnItsFirstTryWithAScreenShowing() {
        assertTrue(WorkerPass.manual(asked = true, attempt = 0, appVisible = true))
        // It waited for the charger and starts with nobody there: no notification can be shown, so it is an automatic pass.
        assertFalse(WorkerPass.manual(asked = true, attempt = 0, appVisible = false))
        // Run again by WorkManager (a busy gate, a stop by the system): the same.
        assertFalse(WorkerPass.manual(asked = true, attempt = 1, appVisible = true))
        assertFalse(WorkerPass.manual(asked = false, attempt = 0, appVisible = true))
    }

    @Test
    fun theScanWorkersAskTheRuleAndSayWhyTheyWereStopped() {
        for (rel in listOf("ml/ScanWorker.kt", "ml/smart/SmartScanWorker.kt", "ml/ocr/LiveTextWorker.kt")) {
            val src = java.io.File("src/main/kotlin/com/markfoundry/gallery/$rel").readText()
            assertTrue(rel, "val manual = WorkerPass.manual(inputData.getBoolean(KEY_MANUAL, false), runAttemptCount, Perf.appVisible)" in src)
            assertTrue(rel, Regex("""override suspend fun doWork\(\): Result = try \{\s+pass\(\)\s+\} finally \{\s+logStop\(TAG\)\s+\}""").containsMatchIn(src))
        }
    }

    @Test
    fun aScanNowGoesForegroundOnlyAfterItHoldsTheGate() = run {
        var holderWhenForeground: Any? = null
        val v = WorkerPass.run(runner, manual, goForeground = { holderWhenForeground = runner.gate.state.value.holder; true }, scan = { _, fg -> fg }, retry = { !it })
        assertEquals(WorkerVerdict.SUCCESS, v)
        assertEquals(manual, holderWhenForeground)
        assertNull(runner.gate.state.value.holder)
        assertNull(hub.conditions.value["People"])
    }

    @Test
    fun aScanNowThatCannotGetTheGateInTimeNeverShowsANotificationAndIsRetried() = run {
        val holder = runner.gate.acquire(ScanJob("Smart search", JobPriority.MANUAL))
        var foreground = false
        var scanned = false
        val v = WorkerPass.run(runner, manual, goForeground = { foreground = true; true }, scan = { _, _ -> scanned = true }, retry = { false }, manualWaitMs = 30)
        assertEquals(WorkerVerdict.RETRY, v)
        assertTrue("no notification was asked for", !foreground)
        assertTrue(!scanned)
        assertNull("no 'waiting' line is left once it gave up", hub.conditions.value["People"])
        holder.close()
        assertEquals(20_000L, ScanRunner.MANUAL_WORKER_WAIT_MS)
    }

    @Test
    fun anAutomaticPassNeverGoesForeground() = run {
        var asked = false
        val v = WorkerPass.run(runner, auto, goForeground = { asked = true; true }, scan = { _, _ -> "ok" }, retry = { false })
        assertEquals(WorkerVerdict.SUCCESS, v)
        assertTrue(!asked)
    }

    @Test
    fun aStoppedPassOrAnUnreadableLibraryIsRetriedAndTheRestIsNot() {
        assertTrue(WorkerPass.retryPeople(ScanOutcome.STOPPED))
        assertTrue(WorkerPass.retryPeople(ScanOutcome.LIBRARY_UNREADABLE))
        for (o in listOf(ScanOutcome.DONE, ScanOutcome.NOT_ENABLED, ScanOutcome.NO_ACCESS, ScanOutcome.MODEL_MISSING, ScanOutcome.MODEL_FAILED, ScanOutcome.WIPED)) {
            assertTrue("$o", !WorkerPass.retryPeople(o))
        }
    }

    @Test
    fun aHotPhoneDefersAnAutomaticPassBeforeAnythingIsOpenedAndTheWorkerRetriesWithThePausedLineLeftUp() = run {
        device = DeviceState(thermalStatus = Thermal.SEVERE)
        var opened = false
        val v = WorkerPass.run(runner, auto, goForeground = { false }, scan = { r, _ ->
            val pacing = r.pacing { false }
            if (!pacing.mayStart()) ScanOutcome.STOPPED else { opened = true; ScanOutcome.DONE }
        }, retry = WorkerPass::retryPeople)
        assertEquals(WorkerVerdict.RETRY, v)
        assertTrue("no model was opened", !opened)
        assertNull(runner.gate.state.value.holder)
        assertEquals(ScanCondition.Paused(Reason.THERMAL), hub.conditions.value["People"])
        // The phone cooled: the next try runs and the line goes.
        device = DeviceState()
        val again = WorkerPass.run(runner, auto, goForeground = { false }, scan = { r, _ -> if (r.pacing { false }.mayStart()) ScanOutcome.DONE else ScanOutcome.STOPPED }, retry = WorkerPass::retryPeople)
        assertEquals(WorkerVerdict.SUCCESS, again)
        assertNull(hub.conditions.value["People"])
    }

    @Test
    fun everyScanHasItsOwnName_soOneScansLineNeverClearsAnothers() {
        val names = listOf(ScanWorker.JOB, SmartRuntime.JOB, CleanupEngine.JOB, PlaceIndex.JOB_NAME, LiveTextRuntime.JOB, BackupPass.JOB)
        assertEquals(names.toString(), names.toSet().size, names.size)
    }

    @Test
    fun anIdleConstrainedDailyPassCannotHaveABackoffSoItEndsNormallyAndStartsACatchUpInstead() = run {
        assertEquals(WorkerVerdict.RETRY, WorkerPass.retrySoon(periodic = false))
        assertEquals(WorkerVerdict.CATCH_UP, WorkerPass.retrySoon(periodic = true))
        device = DeviceState(thermalStatus = Thermal.SEVERE)
        val daily = WorkerPass.run(runner, auto, goForeground = { false }, scan = { r, _ -> if (r.pacing { false }.mayStart()) ScanOutcome.DONE else ScanOutcome.STOPPED }, retry = WorkerPass::retryPeople, periodic = true)
        assertEquals(WorkerVerdict.CATCH_UP, daily)
        val holder = runner.gate.acquire(ScanJob("Smart search", JobPriority.MANUAL))
        device = DeviceState()
        val busy = WorkerPass.run(runner, manual, goForeground = { false }, scan = { _, _ -> ScanOutcome.DONE }, retry = WorkerPass::retryPeople, periodic = true, manualWaitMs = 20)
        holder.close()
        assertEquals("a periodic pass that never got the gate also goes on later", WorkerVerdict.CATCH_UP, busy)
        val done = WorkerPass.run(runner, auto, goForeground = { false }, scan = { _, _ -> ScanOutcome.DONE }, retry = WorkerPass::retryPeople, periodic = true)
        assertEquals(WorkerVerdict.SUCCESS, done)
    }
}

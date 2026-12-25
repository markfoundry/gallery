package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.ScanItem
import com.markfoundry.gallery.ml.WorkerVerdict
import com.markfoundry.gallery.ml.smart.SmartPassControl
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
import java.util.concurrent.Executors
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Live Text's pass behind the gate and the pacer, through a real [ScanRunner] and [ScanPacer]: the lease, the status line and
 * the order of events (gate, foreground, scan thread, `mayStart`, the scan), the same as `WorkerPassTest` and
 * `SmartPassControlTest` for the other scans.
 */
class TextPassTest {
    private val auto = TextPass.job(manual = false, onlyWhileCharging = false)
    private val now = TextPass.job(manual = true, onlyWhileCharging = false)
    private val people = ScanJob("People", JobPriority.AUTOMATIC)

    private val hub = ScanStatusHub(null as SavedPause?, { }, { 0L })
    private var device = DeviceState()
    private val runner = ScanRunner(ScanGate(), hub) { job, owner, stop ->
        ScanPacer(job, { device }, { 0L }, { 0L }, { }, stop, { c, b -> hub.report(job.name, c, b, owner) }).also { it.begin() }
    }
    private val control = SmartPassControl()
    private var paused = false
    private var lifted = 0
    private val events = ArrayList<String>()
    private var closed = 0

    private fun run(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking { withTimeout(10_000) { block() } }

    private fun line() = hub.conditions.value[LiveTextRuntime.JOB]

    private suspend fun pass(
        job: ScanJob,
        waitMs: Long? = null,
        isStopped: () -> Boolean = { false },
        scanContext: kotlin.coroutines.CoroutineContext = EmptyCoroutineContext,
        scan: (Pacing, () -> Boolean) -> String = { _, _ -> "ran" },
    ): String = TextPass.run(
        control, runner, job,
        paused = { paused },
        waitMs = waitMs,
        onManualStart = { lifted++ },
        isStopped = isStopped,
        onStart = { events += "start:${runner.gate.state.value.holder?.name}" },
        scanContext = scanContext,
        skipped = { "skipped" },
        gateBusy = { "busy" },
        stopped = { "stopped" },
        closeModels = { closed++ },
        scan = scan,
    )

    // --- The job ---

    @Test
    fun theJobHasItsOwnNameAndItsPriorityFollowsWhoAsked() {
        assertEquals("Live text", LiveTextRuntime.JOB)
        assertEquals(JobPriority.AUTOMATIC, auto.priority)
        assertTrue(auto.unattended)
        assertEquals(JobPriority.MANUAL, now.priority)
        assertFalse("a Scan now never waits for the charger", now.unattended)
        assertTrue(TextPass.job(manual = false, onlyWhileCharging = true).onlyWhileCharging)
        assertEquals(LiveTextRuntime.JOB, auto.name)
    }

    // --- The order of events ---

    @Test
    fun theWorkerGoesToTheForegroundOnlyOnceTheGateIsHeldAndTheScanRunsOnTheScanThreadAfterThePacerSaidGo() = run {
        val scanThread = Executors.newSingleThreadExecutor { Thread(it, "test-scan") }
        try {
            val out = pass(now, scanContext = scanThread.asCoroutineDispatcher()) { pacing, _ ->
                events += "scan on ${Thread.currentThread().name.substringBefore(' ')} holder=${runner.gate.state.value.holder?.name}"
                assertTrue(pacing.mayStart())
                "ran"
            }
            assertEquals("ran", out)
            assertEquals(listOf("start:${LiveTextRuntime.JOB}", "scan on test-scan holder=${LiveTextRuntime.JOB}"), events)
            assertNull("the gate is given back", runner.gate.state.value.holder)
            assertNull("and the line is gone", line())
            assertEquals("the pause was lifted for a Scan now", 1, lifted)
        } finally {
            scanThread.shutdown()
        }
    }

    @Test
    fun theLineSaysRunningWhileItRunsAndTheLockIsFreeAfterwards() = run {
        var inside: ScanCondition? = null
        pass(auto) { _, _ ->
            inside = line()
            "ran"
        }
        assertEquals(ScanCondition.Running, inside)
        assertTrue(control.scanLock.tryLock())
    }

    // --- A phone that is to be left alone ---

    @Test
    fun aHotPhoneDefersAnAutomaticPassBeforeAnythingIsOpenedAndTheWorkerIsToldToRetry() = run {
        device = DeviceState(thermalStatus = Thermal.SEVERE)
        var scanned = false
        val out = pass(auto) { _, _ ->
            scanned = true
            "ran"
        }
        assertEquals("stopped", out)
        assertFalse("nothing was opened or read", scanned)
        assertEquals("nothing was open, so nothing is closed", 0, closed)
        assertNull("the gate is not kept for a pass that did not run", runner.gate.state.value.holder)
        assertEquals("the line says why, until the next try", ScanCondition.Paused(Reason.THERMAL), line())
        assertEquals(WorkerVerdict.RETRY, TextPass.verdict(TextOutcome.STOPPED, periodic = false))
        // The phone cooled: the next pass runs and the line goes.
        device = DeviceState()
        assertEquals("ran", pass(auto))
        assertNull(line())
    }

    @Test
    fun batterySaverAndAnUnpluggedLowBatteryDeferAnAutomaticPassButNotAScanNow() = run {
        device = DeviceState(batterySaver = true)
        assertEquals("stopped", pass(auto))
        assertEquals(ScanCondition.Paused(Reason.BATTERY_SAVER), line())
        assertEquals("a Scan now runs on battery saver", "ran", pass(now))
        assertNull(line())
        device = DeviceState(charging = false, batteryPercent = 15)
        assertEquals("stopped", pass(auto))
        assertEquals(ScanCondition.Paused(Reason.LOW_BATTERY), line())
    }

    @Test
    fun theUsersChargingSwitchPausesAnAutomaticPassOffTheCharger() = run {
        device = DeviceState(charging = false, batteryPercent = 80)
        assertEquals("ran", pass(auto))
        assertEquals("stopped", pass(TextPass.job(manual = false, onlyWhileCharging = true)))
        assertEquals(ScanCondition.Paused(Reason.NOT_CHARGING), line())
    }

    @Test
    fun aScanNowOnAHotPhoneStillStartsAndWaitsInTheProcessInsteadOfEnding() = run {
        device = DeviceState(thermalStatus = Thermal.SEVERE)
        var scanned = false
        val out = pass(now) { pacing, _ ->
            scanned = pacing.mayStart()
            "ran"
        }
        assertEquals("ran", out)
        assertTrue(scanned)
    }

    // --- Who goes first, and what is given back ---

    @Test
    fun anAutomaticPassOnAPausedIndexTakesNothingAndShowsNothing() = run {
        paused = true
        assertEquals("skipped", pass(auto))
        assertNull(runner.gate.state.value.holder)
        assertNull(line())
        assertEquals(WorkerVerdict.SUCCESS, TextPass.verdict(TextOutcome.DONE, periodic = false))
    }

    @Test
    fun aPassThatCannotGetTheGateInTimeIsBusyAndNeverGoesToTheForeground() = run {
        val holder = runner.gate.acquire(people)
        assertEquals("busy", pass(auto, waitMs = 30))
        assertTrue("the worker was not asked to show a notification", events.isEmpty())
        assertNull("no 'Waiting' line is left", line())
        holder.close()
    }

    @Test
    fun aScanNowStopsARunningAutomaticPassAtItsNextPhotoAndTakesOver() = run {
        val inside = CompletableDeferred<Unit>()
        val automatic = async(Dispatchers.Default) {
            pass(auto) { _, stop ->
                inside.complete(Unit)
                while (!stop()) Thread.sleep(2)
                "yielded"
            }
        }
        inside.await()
        val manual = async(Dispatchers.Default) { pass(now) { _, _ -> "manual ran" } }
        assertEquals("yielded", automatic.await())
        assertEquals("manual ran", manual.await())
        assertNull(runner.gate.state.value.holder)
        assertEquals(1, lifted)
    }

    @Test
    fun aPassThatThrowsGivesTheGateTheLockAndTheLineBack() = run {
        try {
            pass(auto) { _, _ -> error("boom") }
        } catch (_: IllegalStateException) {
        }
        assertNull(runner.gate.state.value.holder)
        assertNull(line())
        assertTrue(control.scanLock.tryLock())
    }

    @Test
    fun theWorkersOwnStopAndDeleteIndexEndThePassAtItsNextPhoto() = run {
        var stopped = false
        pass(auto, isStopped = { stopped }) { _, stop ->
            assertFalse(stop())
            stopped = true
            assertTrue("WorkManager stopped the work", stop())
            stopped = false
            control.halt = true
            assertTrue("Delete the text index", stop())
            "ran"
        }
    }

    // --- What the worker tells WorkManager ---

    @Test
    fun aStoppedPassOrAnUnreadableLibraryIsRetriedSoonAndTheRestWaitForSomethingToChange() {
        for (o in listOf(TextOutcome.STOPPED, TextOutcome.LIBRARY_UNREADABLE)) {
            assertEquals("$o", WorkerVerdict.RETRY, TextPass.verdict(o, periodic = false))
            assertEquals("$o: the daily pass needs an idle phone, so no back-off: a catch-up pass", WorkerVerdict.CATCH_UP, TextPass.verdict(o, periodic = true))
        }
        for (o in listOf(TextOutcome.DONE, TextOutcome.NOT_ENABLED, TextOutcome.NO_ACCESS, TextOutcome.MODEL_FAILED)) {
            assertEquals("$o", WorkerVerdict.SUCCESS, TextPass.verdict(o, periodic = true))
        }
    }

    // --- The scanner itself, through the real pacer ---

    @Test
    fun aPhoneThatGetsHotMidPassStopsItAtAPhotoWithWhatWasReadSavedAndTheNextPassGoesOn() = run {
        val store = InMemoryTextStore()
        val library = FakeLibrary((6L downTo 1L).map { ScanItem(it, 100 + it) })
        val recognizer = FakeRecognizer { n ->
            // The phone gets hot while the third photo is read.
            if (n == 2) device = DeviceState(thermalStatus = Thermal.SEVERE)
            "text $n"
        }
        val progress = ArrayList<TextProgress>()
        val out = pass(auto) { pacing, stop ->
            TextScanner({ true }, library, FakeDecoder(), { recognizer }, store, checkpoint = 4, pacing = pacing)
                .run(false, stop) { progress += it }.name
        }
        assertEquals("STOPPED", out)
        assertEquals("three photos, kept", setOf(6L, 5L, 4L), store.records.keys)
        assertTrue("none marked failed", store.records.values.none { it.failed })
        assertEquals(TextPhase.IDLE, progress.last().phase)
        assertEquals(ScanCondition.Paused(Reason.THERMAL), line())
        assertNull(runner.gate.state.value.holder)
        assertEquals("the models were open and the pass was told to leave the phone alone: they are let go of now, not in a minute", 1, closed)

        device = DeviceState()
        val rest = FakeDecoder()
        val again = pass(auto) { pacing, stop ->
            TextScanner({ true }, library, rest, { FakeRecognizer { "text" } }, store, checkpoint = 4, pacing = pacing).run(false, stop).name
        }
        assertEquals("DONE", again)
        assertEquals("only what was left", listOf(3L, 2L, 1L), rest.decoded)
        assertNull(line())
        assertEquals("a pass that ran to the end leaves the models to the idle timer (the viewer may want them next)", 1, closed)
    }
}

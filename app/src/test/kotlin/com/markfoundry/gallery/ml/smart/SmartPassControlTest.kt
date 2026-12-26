package com.markfoundry.gallery.ml.smart

import com.markfoundry.gallery.perf.JobPriority
import com.markfoundry.gallery.perf.Pacing
import com.markfoundry.gallery.perf.SavedPause
import com.markfoundry.gallery.perf.ScanCondition
import com.markfoundry.gallery.perf.ScanGate
import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.gallery.perf.ScanRunner
import com.markfoundry.gallery.perf.ScanStatusHub
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Smart search's lock and flags around the shared gate: the lease and status leaks of `runScan` were here. */
class SmartPassControlTest {
    private val auto = ScanJob("Smart search", JobPriority.AUTOMATIC)
    private val now = ScanJob("Smart search", JobPriority.MANUAL)
    private val people = ScanJob("People", JobPriority.AUTOMATIC)

    private val hub = ScanStatusHub(null as SavedPause?, { }, { 0L })
    private val runner = ScanRunner(ScanGate(), hub) { _, _, _ -> Pacing.NONE }
    private val control = SmartPassControl()
    private var paused = false
    private var lifted = 0

    private fun run(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking { withTimeout(10_000) { block() } }

    private suspend fun pass(job: ScanJob, waitMs: Long? = null, body: suspend (ScanRunner.Run) -> String = { "ran" }): String =
        control.pass(runner, job, manual = job.priority == JobPriority.MANUAL, paused = { paused }, waitMs = waitMs, onManualStart = { lifted++ }, skipped = { "skipped" }, gateBusy = { "busy" }, body = body)

    private fun line() = hub.conditions.value["Smart search"]

    @Test
    fun anAutomaticPassOnAPausedIndexTakesNothingAndShowsNothing() = run {
        paused = true
        assertEquals("skipped", pass(auto))
        assertNull(runner.gate.state.value.holder)
        assertNull(line())
        assertTrue(control.scanLock.tryLock())
    }

    @Test
    fun anAutomaticPassThatFindsAnotherPassRunningGivesTheGateBackAndClearsItsLine() = run {
        assertTrue(control.scanLock.tryLock()) // "Delete the index" holds it
        assertEquals("skipped", pass(auto))
        assertNull("the gate is free again", runner.gate.state.value.holder)
        assertNull(line())
        assertNotNull(runner.gate.tryAcquire(people))
    }

    @Test
    fun anAutomaticPassThatFindsAnotherPassRunningDoesNothingAtOnceWithoutQueueingForTheGate() = run {
        assertTrue(control.scanLock.tryLock()) // a pass is running
        val holder = runner.gate.acquire(people) // and another scan holds the gate: waiting for it (here: forever) would hang
        assertEquals("skipped", pass(auto, waitMs = null))
        assertNull("it did not take the status line", line())
        assertFalse("and did not ask the running pass to stop", control.preempt)
        holder.close()
    }

    @Test
    fun aPassThatCannotGetTheGateInTimeIsBusyAndLeavesNoTrace() = run {
        val holder = runner.gate.acquire(people)
        assertEquals("busy", pass(auto, waitMs = 30))
        assertNull(line())
        assertFalse("preempt is not left set", control.preempt)
        assertTrue(control.scanLock.tryLock())
        holder.close()
    }

    @Test
    fun aScanNowAsksARunningPassToStopAndTheFlagIsGoneOnceItHasTheGate() = run {
        val holder = runner.gate.acquire(people)
        val job = async(start = CoroutineStart.UNDISPATCHED) { pass(now) { "ran" } }
        assertTrue("waiting for the gate: an automatic Smart search pass would be told to stop", control.shouldStop(manual = false, paused = false))
        assertFalse("the manual pass itself never stops for it", control.shouldStop(manual = true, paused = false))
        holder.close()
        assertEquals("ran", job.await())
        assertFalse(control.preempt)
        assertEquals(1, lifted)
        assertNull(runner.gate.state.value.holder)
        assertTrue("the lock was released", control.scanLock.tryLock())
    }

    @Test
    fun aScanNowCancelledWhileItWaitsForTheLockGivesTheGateBackAndNeverTakesTheLock() = run {
        assertTrue(control.scanLock.tryLock()) // an automatic pass still winding down
        val entered = CompletableDeferred<Unit>()
        val job = async(start = CoroutineStart.UNDISPATCHED) { pass(now) { entered.complete(Unit); "never" } }
        assertEquals("it holds the gate while it waits for the lock", now, runner.gate.state.value.holder)
        job.cancelAndJoin()
        assertNull(runner.gate.state.value.holder)
        assertNull(line())
        assertFalse(control.preempt)
        assertEquals(0, lifted)
        assertFalse("the lock is still the other pass's", control.scanLock.tryLock())
        control.scanLock.unlock()
        assertFalse(entered.isCompleted)
    }

    @Test
    fun aPassThatThrowsReleasesTheLockTheGateAndTheLine() = run {
        try {
            pass(auto) { error("boom") }
        } catch (_: IllegalStateException) {
        }
        assertNull(runner.gate.state.value.holder)
        assertNull(line())
        assertTrue(control.scanLock.tryLock())
    }

    @Test
    fun theLineSaysRunningWhileItRunsAndDeleteIndexStopsEverySortOfPass() = run {
        var inside: ScanCondition? = null
        assertEquals("ran", pass(auto) { inside = line(); "ran" })
        assertEquals(ScanCondition.Running, inside)
        control.halt = true
        assertTrue(control.shouldStop(manual = true, paused = false))
        assertTrue(control.shouldStop(manual = false, paused = false))
    }
}

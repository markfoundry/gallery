package com.markfoundry.gallery.perf

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wiring every heavy scan shares (Smart search, People, Cleanup): taking the gate, the extra locks, the pacer, the
 * status line, and letting go again whatever happens. The lease and status bugs of the first version lived here.
 */
class ScanRunnerTest {
    private val smart = ScanJob("Smart search", JobPriority.AUTOMATIC)
    private val smartNow = ScanJob("Smart search", JobPriority.MANUAL)
    private val people = ScanJob("People", JobPriority.AUTOMATIC)
    private val cleanup = ScanJob("Cleanup", JobPriority.USER)

    private class FakePacing(var deferred: Reason? = null) : Pacing {
        override fun between(whenPaused: (Reason, Long) -> Unit) = deferred == null
        override val deferredFor: Reason? get() = deferred
    }

    private val saved = ArrayList<SavedPause?>()
    private val hub = ScanStatusHub(null as SavedPause?, { saved += it }, { 0L })
    private val pacings = ArrayList<FakePacing>()
    private var nextDeferral: Reason? = null
    private val runner = ScanRunner(ScanGate(), hub) { _, _, _ -> FakePacing(nextDeferral).also { pacings += it } }
    private val gate get() = runner.gate

    private fun run(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking { withTimeout(10_000) { block() } }

    private fun line(name: String) = hub.conditions.value[name]

    // --- Taking and letting go ---

    @Test
    fun aFreeGateIsTakenAtOnceAndTheLineSaysItRunsThenGoesWhenTheRunEnds() = run {
        var inside: ScanCondition? = null
        val result = runner.gated(smart, busy = { "busy" }) { run ->
            inside = line("Smart search")
            assertEquals(smart, gate.state.value.holder)
            assertNotNull(run.lease)
            "done"
        }
        assertEquals("done", result)
        assertEquals(ScanCondition.Running, inside)
        assertNull(line("Smart search"))
        assertNull(gate.state.value.holder)
    }

    @Test
    fun aBusyGateShowsWhoWeWaitForAndALimitedWaitGivesUpWithNothingLeftBehind() = run {
        val holder = gate.acquire(people)
        var seen: ScanCondition? = null
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            runner.gated(smart, waitMs = 40, busy = { "busy" }) { "never" }
        }
        seen = line("Smart search")
        assertEquals(ScanCondition.Waiting("People"), seen)
        assertEquals("busy", job.await())
        assertNull("the waiting line is gone", line("Smart search"))
        assertTrue(gate.state.value.waiting.isEmpty())
        holder.close()
        assertNotNull(gate.tryAcquire(smart))
    }

    @Test
    fun aRunThatIsCancelledWhileItWaitsInLineLeavesNoLineAndNoLease() = run {
        val holder = gate.acquire(people)
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { runner.gated(smartNow, busy = { "busy" }) { "never" } }
        assertEquals(ScanCondition.Waiting("People"), line("Smart search"))
        waiting.cancelAndJoin()
        assertNull(line("Smart search"))
        assertTrue(gate.state.value.waiting.isEmpty())
        holder.close()
        assertNull(gate.state.value.holder)
        assertNotNull(gate.tryAcquire(smart))
    }

    // --- The extra lock taken after the gate (Smart search's scanLock) ---

    @Test
    fun aRunCancelledWhileItWaitsForTheExtraLockGivesTheGateBack() = run {
        val entering = CompletableDeferred<Unit>()
        val left = AtomicInteger(0)
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            runner.gated(smartNow, busy = { "busy" }, enter = {
                entering.complete(Unit)
                awaitCancellation() // the lock is held by "Delete the index" and is not coming back
            }, leave = { left.incrementAndGet() }) { "never" }
        }
        entering.await()
        assertEquals("the gate is held while it waits for the lock", smartNow, gate.state.value.holder)
        job.cancelAndJoin()
        assertNull("and given back when it is cancelled there", gate.state.value.holder)
        assertEquals("the lock was never taken, so it is not released", 0, left.get())
        assertNull(line("Smart search"))
        assertNotNull(gate.tryAcquire(people))
    }

    @Test
    fun aRunTurnedAwayByTheExtraLockGivesTheGateBackAndReturnsBusy() = run {
        val left = AtomicInteger(0)
        val r = runner.gated(smart, busy = { "busy" }, enter = { false }, leave = { left.incrementAndGet() }) { "never" }
        assertEquals("busy", r)
        assertEquals(0, left.get())
        assertNull(gate.state.value.holder)
        assertNull(line("Smart search"))
    }

    @Test
    fun theExtraLockIsReleasedAndTheGateFreedWhenTheScanThrows() = run {
        val left = AtomicInteger(0)
        try {
            runner.gated(smart, busy = { "busy" }, enter = { true }, leave = { left.incrementAndGet() }) { error("boom") }
        } catch (_: IllegalStateException) {
        }
        assertEquals(1, left.get())
        assertNull(gate.state.value.holder)
        assertNull(line("Smart search"))
    }

    // --- Two runs under one name ---

    @Test
    fun anAutomaticPassThatMadeWayForAScanNowDoesNotWipeTheScanNowsLine() = run {
        val auto = async(start = CoroutineStart.UNDISPATCHED) {
            runner.gated(smart, busy = { "busy" }) { run ->
                // Yields: the manual job is waiting, so the body ends and the run's lease closes.
                while (!run.shouldYield()) kotlinx.coroutines.yield()
                "yielded"
            }
        }
        // The Scan now arrives while the automatic pass runs and queues behind it.
        val now = async(start = CoroutineStart.UNDISPATCHED) {
            runner.gated(smartNow, busy = { "busy" }) { run ->
                assertEquals(ScanCondition.Running, line("Smart search"))
                kotlinx.coroutines.yield()
                // The automatic pass has finished meanwhile: its cleanup must not have cleared this line.
                assertEquals(ScanCondition.Running, line("Smart search"))
                assertNotNull(run.lease)
                "manual"
            }
        }
        assertEquals("yielded", auto.await())
        assertEquals("manual", now.await())
        assertNull(line("Smart search"))
    }

    // --- Deferral: an automatic pass told to pause leaves its reason on the line ---

    @Test
    fun aDeferredPassKeepsItsPausedLineAndTheNextRunReplacesIt() = run {
        nextDeferral = Reason.LOW_BATTERY
        runner.gated(smart, busy = { "busy" }) { run ->
            val pacing = run.pacing { false }
            assertFalse(pacing.between())
            // The real pacer reports before it returns false.
            hub.report("Smart search", ScanCondition.Paused(Reason.LOW_BATTERY), backoffMs = 5_000, owner = run.owner)
        }
        assertEquals("the reason stays on the line until the next try", ScanCondition.Paused(Reason.LOW_BATTERY), line("Smart search"))
        assertNull(gate.state.value.holder)
        nextDeferral = null
        runner.gated(smart, busy = { "busy" }) { assertEquals(ScanCondition.Running, line("Smart search")) }
        assertNull(line("Smart search"))
    }

    @Test
    fun aRunThatWasNotDeferredClearsItsLine() = run {
        nextDeferral = null
        runner.gated(smart, busy = { "busy" }) { run ->
            run.pacing { false }
            hub.report("Smart search", ScanCondition.Slowed(Reason.USING_APP), owner = run.owner)
        }
        assertNull(line("Smart search"))
    }

    @Test
    fun theLeaseOfAnotherScanIsNeverTheOneThatEndsThisRun() = run {
        // Cleanup waits behind Smart search; when Smart search ends, Cleanup's own run starts clean.
        val holder = gate.acquire(smart)
        val c = async(start = CoroutineStart.UNDISPATCHED) { runner.gated(cleanup, busy = { "busy" }) { "cleaned" } }
        assertEquals(ScanCondition.Waiting("Smart search"), line("Cleanup"))
        holder.close()
        assertEquals("cleaned", c.await())
        assertNull(line("Cleanup"))
        assertNull(gate.state.value.holder)
    }
}

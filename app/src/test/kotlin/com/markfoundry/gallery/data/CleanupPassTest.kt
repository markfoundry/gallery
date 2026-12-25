package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.CleanupKind
import com.markfoundry.gallery.perf.JobPriority
import com.markfoundry.gallery.perf.Pacing
import com.markfoundry.gallery.perf.SavedPause
import com.markfoundry.gallery.perf.ScanCondition
import com.markfoundry.gallery.perf.ScanGate
import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.gallery.perf.ScanRunner
import com.markfoundry.gallery.perf.ScanStatusHub
import com.markfoundry.gallery.perf.ScanYielded
import com.markfoundry.gallery.testItem
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the Cleanup screen's analysis takes the gate: waiting, yielding to a "Scan now", and what it shows meanwhile. */
class CleanupPassTest {
    private val cleanup = ScanJob("Cleanup", JobPriority.USER)
    private val people = ScanJob("People", JobPriority.AUTOMATIC)
    private val smartNow = ScanJob("Smart search", JobPriority.MANUAL)
    private val hub = ScanStatusHub(null as SavedPause?, { }, { 0L })
    private val runner = ScanRunner(ScanGate(), hub) { _, _, _ -> Pacing.NONE }
    private val finished = CleanupReport()

    private fun run(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking { withTimeout(10_000) { block() } }

    @Test
    fun screenshotsAndLargeFilesAreReadyFromMetadataAloneBeforeAnyGateIsTaken() {
        val shot = testItem(1, sizeBytes = 2_000).copy(relativePath = "Pictures/Screenshots/")
        val big = testItem(2, sizeBytes = 300L * 1024 * 1024)
        val first = CleanupReport.metadataOnly(listOf(shot, big, testItem(3, sizeBytes = 10)))
        assertEquals(setOf(CleanupKind.SCREENSHOTS, CleanupKind.LARGE), first.ready)
        assertEquals(listOf(1L), first.screenshots.map { it.id })
        assertEquals(listOf(2L), first.large.map { it.id })
        assertTrue(first.duplicates.isEmpty() && first.similar.isEmpty() && first.blurry.isEmpty())
        assertTrue(!first.complete)
    }

    @Test
    fun aScanThatYieldsGivesTheGateBackAndGoesOnWhenItsTurnComes() = run {
        val attempts = AtomicInteger(0)
        val between = ArrayList<Any?>()
        val report = CleanupPass.untilDone(runner, cleanup) {
            if (attempts.incrementAndGet() == 1) {
                between += runner.gate.state.value.holder
                throw ScanYielded()
            }
            between += runner.gate.state.value.holder
            finished
        }
        assertSame(finished, report)
        assertEquals(2, attempts.get())
        assertEquals(listOf<Any?>(cleanup, cleanup), between)
        assertNull(runner.gate.state.value.holder)
        assertNull(hub.conditions.value["Cleanup"])
    }

    @Test
    fun whileAnotherScanHoldsTheGateTheLineSaysWhoItWaitsForAndItRunsAfterwards() = run {
        val holder = runner.gate.acquire(people)
        val job = async(start = CoroutineStart.UNDISPATCHED) { CleanupPass.untilDone(runner, cleanup) { finished } }
        assertEquals(ScanCondition.Waiting("People"), hub.conditions.value["Cleanup"])
        holder.close()
        assertSame(finished, job.await())
        assertNull(hub.conditions.value["Cleanup"])
    }

    @Test
    fun aScanNowThatTakesTheGateMakesTheScreenScanYieldAndThenWait() = run {
        val started = CompletableDeferred<Unit>()
        val resumed = CompletableDeferred<Unit>()
        val attempts = AtomicInteger(0)
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            CleanupPass.untilDone(runner, cleanup) { r ->
                if (attempts.incrementAndGet() == 1) {
                    started.complete(Unit)
                    while (!r.shouldYield()) kotlinx.coroutines.yield()
                    throw ScanYielded()
                }
                resumed.complete(Unit)
                finished
            }
        }
        started.await()
        val now = async(start = CoroutineStart.UNDISPATCHED) { runner.gated(smartNow, busy = { "busy" }) { "ran" } }
        assertEquals("ran", now.await())
        assertSame(finished, job.await())
        assertTrue(resumed.isCompleted)
        assertEquals(2, attempts.get())
        assertNull(runner.gate.state.value.holder)
    }

    @Test
    fun leavingTheScreenWhileTheScanRunsFreesTheGateAndTheLine() = run {
        val inside = CompletableDeferred<Unit>()
        val job = async(start = CoroutineStart.UNDISPATCHED) { CleanupPass.untilDone(runner, cleanup) { inside.complete(Unit); awaitCancellation() } }
        inside.await()
        assertEquals(cleanup, runner.gate.state.value.holder)
        job.cancelAndJoin()
        assertNull(runner.gate.state.value.holder)
        assertNull(hub.conditions.value["Cleanup"])
        assertNotNull(runner.gate.tryAcquire(people))
    }
}

package com.markfoundry.gallery.perf

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanGateTest {
    private val smart = ScanJob("Smart search", JobPriority.AUTOMATIC)
    private val people = ScanJob("People", JobPriority.AUTOMATIC)
    private val cleanup = ScanJob("Cleanup", JobPriority.USER)
    private val smartNow = ScanJob("Smart search", JobPriority.MANUAL)
    private val peopleNow = ScanJob("People", JobPriority.MANUAL)

    private fun run(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking { withTimeout(10_000) { block() } }

    @Test
    fun aFreeGateIsTakenAtOnceAndFreedByClosing() = run {
        val gate = ScanGate()
        val lease = gate.acquire(smart)
        assertEquals(smart, gate.state.value.holder)
        assertNull(gate.tryAcquire(people))
        lease.close()
        assertNull(gate.state.value.holder)
        assertNotNull(gate.tryAcquire(people))
    }

    @Test
    fun closingTwiceIsHarmless() = run {
        val gate = ScanGate()
        val a = gate.acquire(smart)
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(people) }
        a.close()
        val b = waiting.await()
        a.close()
        assertEquals(people, gate.state.value.holder)
        b.close()
        assertNull(gate.state.value.holder)
    }

    @Test
    fun onlyOneScanRunsAndTheNextStartsWhenItEnds() = run {
        val gate = ScanGate()
        val first = gate.acquire(smart)
        val second = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(people) }
        assertFalse(second.isCompleted)
        assertEquals(listOf(people), gate.state.value.waiting)
        first.close()
        val lease = second.await()
        assertEquals(people, lease.job)
        assertEquals(people, gate.state.value.holder)
        assertTrue(gate.state.value.waiting.isEmpty())
    }

    @Test
    fun equalJobsWaitInTheOrderTheyArrived() = run {
        val gate = ScanGate()
        val first = gate.acquire(smart)
        val order = ArrayList<String>()
        val a = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(ScanJob("A", JobPriority.AUTOMATIC)).also { order += "A" } }
        val b = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(ScanJob("B", JobPriority.AUTOMATIC)).also { order += "B" } }
        val c = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(ScanJob("C", JobPriority.AUTOMATIC)).also { order += "C" } }
        first.close()
        a.await().close()
        b.await().close()
        c.await().close()
        assertEquals(listOf("A", "B", "C"), order)
    }

    @Test
    fun aScanNowJumpsTheQueueAndAskstheRunningAutomaticScanToYield() = run {
        val gate = ScanGate()
        val running = gate.acquire(smart)
        val queuedAuto = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(people) }
        assertFalse("an equal job waiting is no reason to yield", running.shouldYield())
        val queuedUser = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(cleanup) }
        assertTrue("a screen the user opened outranks an automatic pass", running.shouldYield())
        val manual = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(peopleNow) }
        assertTrue(running.shouldYield())
        assertEquals(listOf("People", "Cleanup", "People"), gate.state.value.waiting.map { it.name })
        assertEquals(JobPriority.MANUAL, gate.state.value.waiting.first().priority)
        running.close()
        val m = manual.await()
        assertEquals(peopleNow, m.job)
        assertFalse(queuedUser.isCompleted)
        assertFalse(queuedAuto.isCompleted)
        m.close()
        // Then the user's own screen scan, then the automatic one.
        queuedUser.await().close()
        queuedAuto.await().close()
    }

    @Test
    fun aScanNowDoesNotPushOutAnotherScanNow() = run {
        val gate = ScanGate()
        val running = gate.acquire(smartNow)
        val other = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(peopleNow) }
        assertFalse(running.shouldYield())
        assertFalse(other.isCompleted)
        running.close()
        other.await().close()
    }

    @Test
    fun aLowerOrEqualJobWaitingNeverMakesTheRunningOneYield() = run {
        val gate = ScanGate()
        val running = gate.acquire(cleanup)
        val a = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(smart) }
        val u = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(ScanJob("Places", JobPriority.USER)) }
        assertFalse(running.shouldYield())
        running.close()
        u.await().close()
        a.await().close()
    }

    @Test
    fun aLeaseThatIsClosedNeverAsksToYield() = run {
        val gate = ScanGate()
        val running = gate.acquire(smart)
        val manual = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(smartNow) }
        running.close()
        assertFalse(running.shouldYield())
        manual.await().close()
    }

    @Test
    fun aWaiterThatIsCancelledLeavesTheQueueAndBlocksNobody() = run {
        val gate = ScanGate()
        val first = gate.acquire(smart)
        val gone = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(people) }
        val stays = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(cleanup) }
        gone.cancelAndJoin()
        assertEquals(listOf(cleanup), gate.state.value.waiting)
        first.close()
        stays.await().close()
        assertNull(gate.state.value.holder)
    }

    @Test
    fun aLeaseHandedToAWaiterCancelledAtTheSameMomentIsNotLost() = run {
        val gate = ScanGate()
        val first = gate.acquire(smart)
        val doomed = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(people) }
        first.close() // hands the gate to `doomed`
        doomed.cancelAndJoin() // but it was cancelled before it could use it
        assertNull(gate.state.value.holder)
        assertNotNull(gate.tryAcquire(smart))
    }

    // --- A time limit inside the gate: a lease handed over as the limit passes is never lost ---

    @Test
    fun aWaiterThatTimesOutLeavesTheLineAndTheGateIsFreeWhenTheHolderEnds() = run {
        val gate = ScanGate()
        val first = gate.acquire(smart)
        assertNull(gate.acquireWithin(people, 30))
        assertTrue(gate.state.value.waiting.isEmpty())
        first.close()
        assertNull(gate.state.value.holder)
        assertNotNull(gate.tryAcquire(smart))
    }

    @Test
    fun aLimitIsNotUsedUpWhenTheGateIsFree() = run {
        val gate = ScanGate()
        val lease = gate.acquireWithin(people, 1)
        assertNotNull(lease)
        assertEquals(people, gate.state.value.holder)
    }

    @Test
    fun noLeaseIsLostWhenTheHolderEndsJustAsTheLimitPasses() = run {
        // Many tries with the end of the holder and the limit a hair apart: whichever wins, exactly one side ends up holding
        // the gate and nothing stays held that nobody has.
        val gate = ScanGate()
        repeat(300) { i ->
            val holder = gate.acquire(smart)
            val waiter = async(Dispatchers.Default) { gate.acquireWithin(people, 3) }
            val closer = async(Dispatchers.Default) {
                delay(1L + (i % 5))
                holder.close()
            }
            val lease = waiter.await()
            closer.await()
            if (lease != null) {
                assertEquals("try $i", people, gate.state.value.holder)
                lease.close()
            }
            assertNull("try $i: the gate is held by nobody", gate.state.value.holder)
            assertTrue("try $i", gate.state.value.waiting.isEmpty())
        }
    }

    @Test
    fun aWaiterWithALimitThatIsCancelledPassesAHandedLeaseOn() = run {
        val gate = ScanGate()
        val first = gate.acquire(smart)
        val doomed = async(start = CoroutineStart.UNDISPATCHED) { gate.acquireWithin(people, 60_000) }
        first.close()
        doomed.cancelAndJoin()
        assertNull(gate.state.value.holder)
        assertNotNull(gate.tryAcquire(smart))
    }
}

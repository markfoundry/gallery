package com.markfoundry.gallery.convert

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleGateTest {
    private val single = RunGate.Who.SINGLE
    private val bulk = RunGate.Who.BULK

    @Test
    fun oneSingleRunAtATime() {
        val gate = RunGate()
        assertEquals(RunGate.Entry.ENTERED, gate.tryEnter(single))
        assertTrue(gate.busy)
        assertEquals(RunGate.Entry.ALREADY_RUNNING, gate.tryEnter(single))
        gate.leave(single)
        assertFalse(gate.busy)
        assertEquals(RunGate.Entry.ENTERED, gate.tryEnter(single))
    }

    @Test
    fun aSingleRunKeepsTheBulkSideOut() {
        // The bulk estimate, run and Undo all take the same gate: a refused try holds nothing.
        val gate = RunGate()
        assertEquals(RunGate.Entry.ENTERED, gate.tryEnter(single))
        assertEquals(RunGate.Entry.ALREADY_RUNNING, gate.tryEnter(bulk))
        assertEquals(single, gate.heldBy)
        gate.leave(single)
        assertEquals(RunGate.Entry.ENTERED, gate.tryEnter(bulk))
    }

    @Test
    fun aBulkJobKeepsTheSingleSideOutWithTheBulkWords() {
        val gate = RunGate()
        assertEquals(RunGate.Entry.ENTERED, gate.tryEnter(bulk))
        val refused = gate.tryEnter(single)
        assertEquals(RunGate.Entry.BULK_RUNNING, refused)
        assertEquals("A bulk conversion is running.", refused.text)
        assertEquals(bulk, gate.heldBy)
    }

    @Test
    fun theBulkToolsOwnJobsShareTheGateAsTheyAlwaysDid() {
        // Its estimate can overlap its worker or an Undo all; only when the last of them leaves is the single side let in.
        val gate = RunGate()
        assertEquals(RunGate.Entry.ENTERED, gate.tryEnter(bulk))
        assertEquals(RunGate.Entry.ENTERED, gate.tryEnter(bulk))
        gate.leave(bulk)
        assertEquals(RunGate.Entry.BULK_RUNNING, gate.tryEnter(single))
        gate.leave(bulk)
        assertEquals(RunGate.Entry.ENTERED, gate.tryEnter(single))
    }

    @Test
    fun aSideThatNeverEnteredCannotFreeTheOthersHold() {
        val gate = RunGate()
        gate.tryEnter(single)
        gate.leave(bulk)
        assertTrue(gate.busy)
        assertEquals(single, gate.heldBy)
        val empty = RunGate()
        empty.leave(single)
        assertNull(empty.heldBy)
        assertEquals(RunGate.Entry.ENTERED, empty.tryEnter(bulk))
    }

    @Test
    fun theBulkWorkerWaitsForASingleRunAndTakesTheGateWhenItEnds() {
        val gate = RunGate()
        gate.tryEnter(single)
        var polls = 0
        val entered = gate.enterBlocking(bulk, pause = { polls++; if (polls == 3) gate.leave(single) })
        assertTrue(entered)
        assertEquals(3, polls)
        assertEquals(bulk, gate.heldBy)
    }

    @Test
    fun aPauseWhileWaitingEndsTheWaitWithoutTakingTheGate() {
        val gate = RunGate()
        gate.tryEnter(single)
        var polls = 0
        assertFalse(gate.enterBlocking(bulk, shouldStop = { polls >= 2 }, pause = { polls++ }))
        assertEquals(single, gate.heldBy)
    }

    @Test
    fun theSuspendingWaitGivesUpAfterItsLimit() = runBlocking {
        val gate = RunGate()
        gate.tryEnter(bulk)
        assertFalse(gate.enter(single, maxWaitMs = 5, pauseMs = 1))
        gate.leave(bulk)
        assertTrue(gate.enter(single, maxWaitMs = 5, pauseMs = 1))
        assertEquals(single, gate.heldBy)
    }

    @Test
    fun theRefusalsHaveWords() {
        assertEquals("A bulk conversion is running.", RunGate.Entry.BULK_RUNNING.text)
        assertEquals("Another conversion is running.", RunGate.Entry.ALREADY_RUNNING.text)
        assertEquals(null, RunGate.Entry.ENTERED.text)
    }
}

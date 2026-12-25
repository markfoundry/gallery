package com.markfoundry.gallery.convert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleGateTest {
    @Test
    fun oneRunAtATime() {
        val gate = RunGate()
        assertEquals(RunGate.Entry.ENTERED, gate.tryEnter(bulkBusy = false))
        assertTrue(gate.busy)
        assertEquals(RunGate.Entry.ALREADY_RUNNING, gate.tryEnter(bulkBusy = false))
        gate.leave()
        assertFalse(gate.busy)
        assertEquals(RunGate.Entry.ENTERED, gate.tryEnter(bulkBusy = false))
    }

    @Test
    fun aBulkConversionKeepsASingleOneOut() {
        val gate = RunGate()
        assertEquals(RunGate.Entry.BULK_RUNNING, gate.tryEnter(bulkBusy = true))
        // Refused, so nothing is held: the next try after the bulk run ends goes through.
        assertFalse(gate.busy)
        assertEquals(RunGate.Entry.ENTERED, gate.tryEnter(bulkBusy = false))
    }

    @Test
    fun leavingAnEmptyGateChangesNothing() {
        val gate = RunGate()
        gate.leave()
        assertFalse(gate.busy)
        assertEquals(RunGate.Entry.ENTERED, gate.tryEnter(false))
    }

    @Test
    fun theRefusalsHaveWords() {
        assertEquals("A bulk conversion is running.", RunGate.Entry.BULK_RUNNING.text)
        assertEquals("Another conversion is running.", RunGate.Entry.ALREADY_RUNNING.text)
        assertEquals(null, RunGate.Entry.ENTERED.text)
    }

    @Test
    fun theBulkToolIsBusyWhileItsWorkerRunsOrItsSamplesAreMadeOrItUndoes() {
        assertFalse(RunGate.bulkBusy(running = false, estimating = false, undoing = false))
        assertTrue(RunGate.bulkBusy(running = true, estimating = false, undoing = false))
        assertTrue(RunGate.bulkBusy(running = false, estimating = true, undoing = false))
        assertTrue(RunGate.bulkBusy(running = false, estimating = false, undoing = true))
    }
}

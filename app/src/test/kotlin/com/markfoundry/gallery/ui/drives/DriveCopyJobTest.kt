package com.markfoundry.gallery.ui.drives

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Copy to phone" belongs to the app, not to the folder screen: nothing here is tied to a screen at all. */
class DriveCopyJobTest {
    @After
    fun clean() = runBlocking<Unit> {
        withTimeout(5_000) { DriveCopyJob.state.first { it == null } }
        DriveCopyJob.resultShown()
    }

    @Test
    fun aCopyRunsWithNoScreenAndLeavesItsResultForTheNextOne() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        assertTrue(DriveCopyJob.begin(3) { _, progress ->
            progress(1, 3)
            gate.await()
            CopyOutcome(3, 0, 0, "Pictures/Trips/", false)
        })
        assertEquals(3, DriveCopyJob.state.value!!.total)
        gate.complete(Unit)
        withTimeout(5_000) { DriveCopyJob.state.first { it == null } }
        assertEquals("Copied 3 files to Pictures/Trips", withTimeout(5_000) { DriveCopyJob.result.first { it != null } })
        DriveCopyJob.resultShown()
        assertNull(DriveCopyJob.result.value)
    }

    @Test
    fun aSecondCopyDoesNotStartWhileOneRuns() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        assertTrue(DriveCopyJob.begin(1) { _, _ -> gate.await(); CopyOutcome(1, 0, 0, "Pictures/A/", false) })
        assertFalse(DriveCopyJob.begin(1) { _, _ -> CopyOutcome(0, 0, 0, "Pictures/B/", false) })
        gate.complete(Unit)
    }

    @Test
    fun cancelReachesTheCopyAsAStopRequestAndTheResultSaysStopped() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        assertTrue(DriveCopyJob.begin(5) { stopped, _ ->
            started.complete(Unit)
            while (!stopped()) Thread.sleep(2)
            CopyOutcome(2, 0, 0, "Pictures/Trips/", true)
        })
        started.await()
        assertFalse(DriveCopyJob.state.value!!.stopping)
        DriveCopyJob.stop()
        assertTrue(DriveCopyJob.state.value?.stopping ?: true)
        val note = withTimeout(5_000) { DriveCopyJob.result.first { it != null } }
        assertEquals("Stopped. Copied 2 files to Pictures/Trips", note)
        assertNotNull(note)
    }

    @Test
    fun aCopyThatThrowsStillFreesTheJob() = runBlocking<Unit> {
        DriveCopyJob.begin(2) { _, _ -> error("boom") }
        assertEquals("Could not copy 2 files", withTimeout(5_000) { DriveCopyJob.result.first { it != null } })
        DriveCopyJob.resultShown()
        withTimeout(5_000) { DriveCopyJob.state.first { it == null } }
        assertTrue(DriveCopyJob.begin(1) { _, _ -> CopyOutcome(1, 0, 0, "Pictures/A/", false) })
    }
}

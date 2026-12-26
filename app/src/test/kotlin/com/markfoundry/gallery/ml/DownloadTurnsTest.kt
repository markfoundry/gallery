package com.markfoundry.gallery.ml

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadTurnsTest {
    private val ids = SmartSetup.queueOrder().map { it.id }

    /** A turn that never comes fails the test instead of hanging it. */
    private fun run(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(5_000, block) }

    @Test
    fun theFirstQueuedGoesAtOnceAndTheOthersWaitTheirTurn() = run {
        val turns = DownloadTurns()
        turns.queue(ids)
        val started = mutableListOf<String>()
        // The workers start in any order (here: the reverse); they still go smallest first.
        val jobs = ids.reversed().map { id -> launch(start = CoroutineStart.UNDISPATCHED) { turns.await(id); started += id } }
        yield()
        assertEquals(listOf(ids[0]), started)
        turns.done(ids[0])
        yield()
        assertEquals(ids.take(2), started)
        turns.done(ids[1])
        yield()
        assertEquals(ids, started)
        jobs.forEach(Job::cancel)
        assertEquals(listOf(ids[2]), turns.order)
    }

    @Test
    fun aModelThatWasNeverQueuedDoesNotWait() = run {
        val turns = DownloadTurns()
        turns.queue(listOf("a", "b"))
        turns.await("other")
        turns.await("a")
        assertTrue("the queue is untouched", turns.order == listOf("a", "b"))
    }

    @Test
    fun leavingTheQueueLetsTheNextGo() = run {
        val turns = DownloadTurns()
        turns.queue(listOf("a", "b", "c"))
        var bStarted = false
        val b = launch(start = CoroutineStart.UNDISPATCHED) { turns.await("b"); bStarted = true }
        yield()
        assertFalse(bStarted)
        turns.drop("a")
        yield()
        assertTrue("a cancelled model does not hold the rest back", bStarted)
        b.cancel()
    }

    @Test
    fun aModelAheadThatIsDroppedWhileWaitingMovesTheLineUp() = run {
        val turns = DownloadTurns()
        turns.queue(listOf("a", "b", "c"))
        var cStarted = false
        val c = launch(start = CoroutineStart.UNDISPATCHED) { turns.await("c"); cStarted = true }
        yield()
        turns.drop("b")
        yield()
        assertFalse("a is still ahead", cStarted)
        turns.done("a")
        yield()
        assertTrue(cStarted)
        c.cancel()
    }

    @Test
    fun queueingTwiceKeepsTheFirstPlaceAndNeverDuplicates() {
        val turns = DownloadTurns()
        turns.queue(listOf("a", "b"))
        turns.queue(listOf("b", "c", "a", "c"))
        assertEquals(listOf("a", "b", "c"), turns.order)
    }

    @Test
    fun aWorkerThatIsStoppedKeepsItsPlace() = run {
        // WorkManager stopping a worker (Wi-Fi gone) cancels its coroutine; nothing calls done, so the order holds.
        val turns = DownloadTurns()
        turns.queue(listOf("a", "b"))
        val b = launch(start = CoroutineStart.UNDISPATCHED) { turns.await("b") }
        yield()
        b.cancel()
        assertEquals(listOf("a", "b"), turns.order)
    }

    @Test
    fun doneForAModelThatIsNotQueuedChangesNothing() {
        val turns = DownloadTurns()
        turns.queue(listOf("a"))
        turns.done("zzz")
        assertEquals(listOf("a"), turns.order)
    }
}

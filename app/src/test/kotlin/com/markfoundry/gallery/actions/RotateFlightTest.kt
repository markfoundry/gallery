package com.markfoundry.gallery.actions

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What [MediaActions] does with a rotate: one at a time for the whole app, and a rotate whose screen is closed still
 * finishes (and puts back what it wrote), because it runs on the app's scope, not the screen's.
 */
class RotateFlightTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val flight = RotateFlight(scope, Dispatchers.Default)

    @After
    fun cleanUp() {
        scope.coroutineContext[Job]!!.cancel()
    }

    @Test
    fun aSecondRotateWhileOneRunsIsSkippedForAnyPhotoAndTheFlightIsFreeAfterwards() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val first = CompletableDeferred<String?>()
        launch { first.complete(flight.run { started.complete(Unit); gate.await(); "first" }) }
        started.await()
        assertNull(flight.run { "other photo" })
        gate.complete(Unit)
        assertEquals("first", first.await())
        assertEquals("next", flight.run { "next" })
    }

    @Test
    fun aRotateWhoseScreenWentAwayRunsToTheEndAndHoldsTheFlightUntilThen() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val screen = launch {
            flight.run {
                started.complete(Unit)
                gate.await()
                finished.complete(Unit)
                "done"
            }
        }
        started.await()
        screen.cancelAndJoin()
        assertTrue(screen.isCancelled)
        assertFalse("the rotate is still running", finished.isCompleted)
        // Still one at a time: the abandoned rotate has not finished.
        assertNull(flight.run { "too early" })
        gate.complete(Unit)
        finished.await()
        // The flight frees once the abandoned rotate is over.
        var again: String? = null
        for (i in 0 until 200) {
            again = flight.run { "free" }
            if (again != null) break
            kotlinx.coroutines.delay(10)
        }
        assertEquals("free", again)
    }

    @Test
    fun aRotateThatThrowsFreesTheFlightAndTheCallerSeesTheError() = runBlocking {
        try {
            flight.run<String> { throw IllegalStateException("boom") }
        } catch (e: IllegalStateException) {
            assertEquals("boom", e.message)
        }
        assertEquals("again", flight.run { "again" })
    }
}

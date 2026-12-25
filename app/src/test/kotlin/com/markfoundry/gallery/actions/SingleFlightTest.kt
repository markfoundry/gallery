package com.markfoundry.gallery.actions

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A double tap on Rotate is one turn: the second call while the first runs does nothing. */
class SingleFlightTest {
    @Test
    fun aSecondCallWhileOneRunsIsSkippedAndTheFlightIsFreeAfterwards() = runBlocking {
        val flight = SingleFlight()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val first = async {
            flight.runOrSkip {
                started.complete(Unit)
                gate.await()
                "first"
            }
        }
        started.await()
        assertNull(flight.runOrSkip { "second" })
        gate.complete(Unit)
        assertEquals("first", first.await())
        assertEquals("third", flight.runOrSkip { "third" })
    }

    @Test
    fun aBlockThatThrowsFreesTheFlight() = runBlocking {
        val flight = SingleFlight()
        try {
            flight.runOrSkip { throw IllegalStateException("boom") }
        } catch (_: IllegalStateException) {
        }
        assertEquals("again", flight.runOrSkip { "again" })
    }
}

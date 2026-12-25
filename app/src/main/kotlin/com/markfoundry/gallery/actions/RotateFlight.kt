package com.markfoundry.gallery.actions

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async

/**
 * One rotate at a time for the whole app, run on the app's own [scope] and not on the screen's: a rotate that has begun
 * writing into a photo is finished (or put back) even when the viewer that asked for it is closed mid-way. The caller
 * waits for the result; if the caller goes away the rotate carries on, and the flight stays taken until it is over.
 * A call while another rotate runs gets null at once.
 */
class RotateFlight(private val scope: CoroutineScope, private val dispatcher: CoroutineDispatcher) {
    private val flight = SingleFlight()

    suspend fun <T> run(block: suspend () -> T): T? = scope.async(dispatcher) { flight.runOrSkip(block) }.await()
}

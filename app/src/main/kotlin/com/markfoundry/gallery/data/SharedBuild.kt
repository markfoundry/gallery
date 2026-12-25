package com.markfoundry.gallery.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * Something slow that is made once for the whole app, not for the screen that asked: the work runs in [scope] (which
 * outlives every screen), so closing the screen that asked only stops that screen from waiting, never the work. Askers at
 * the same time share one run; a result is kept; a run that made nothing (null) is tried again by the next asker.
 */
class SharedBuild<T : Any>(private val scope: CoroutineScope, private val build: suspend () -> T?) {
    private val gate = Any()
    @Volatile private var made: T? = null
    private var running: Deferred<T?>? = null

    /** The result, waiting for the shared run if there is one. Cancelling the caller never cancels the run. */
    suspend fun get(): T? {
        made?.let { return it }
        val started = synchronized(gate) {
            made?.let { return it }
            running ?: scope.async(start = CoroutineStart.LAZY) { runOnce() }.also { running = it }
        }
        started.start()
        return started.await()
    }

    private suspend fun runOnce(): T? {
        var result: T? = null
        try {
            result = build()
        } finally {
            synchronized(gate) {
                if (result != null) made = result
                running = null
            }
        }
        return result
    }
}

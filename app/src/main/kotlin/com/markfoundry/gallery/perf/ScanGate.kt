package com.markfoundry.gallery.perf

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Who holds the gate and who waits, first in line first. */
data class GateState(val holder: ScanJob?, val waiting: List<ScanJob>)

/**
 * Lets ONE heavy scan run at a time across Smart search, People, Cleanup, Places and whatever is added later, so their
 * CPU never stacks (the owner's phone ran several at once). The waiting line is ordered by [JobPriority], then by
 * arrival: a "Scan now" ([JobPriority.MANUAL]) goes ahead of everything that waits, and asks a running automatic or
 * screen scan to stop at its next photo ([Lease.shouldYield]); it never pushes out another "Scan now".
 *
 * Usage: `gate.acquire(job).use { lease -> scan(shouldStop = { lease.shouldYield() || ... }) }`. A scan that yielded is
 * resumed later from its checkpoint (WorkManager retries it), so yielding loses nothing.
 */
class ScanGate {
    class Lease internal constructor(private val gate: ScanGate, val job: ScanJob) : AutoCloseable {
        private val closed = AtomicBoolean(false)

        /** A job with a higher priority is waiting: finish the photo in hand, save the checkpoint and let go. */
        fun shouldYield(): Boolean = !closed.get() && gate.higherWaiting(job.priority)

        override fun close() {
            if (closed.compareAndSet(false, true)) gate.release(this)
        }
    }

    private class Waiter(val job: ScanJob, val seq: Long) {
        val turn = CompletableDeferred<Lease>()

        /** The lease handed over (set under the gate's lock), so a cancelled waiter can pass it on. */
        var handed: Lease? = null
    }

    private val lock = Any()
    private var holder: Lease? = null
    private val line = ArrayList<Waiter>()
    private var seq = 0L
    private val _state = MutableStateFlow(GateState(null, emptyList()))
    val state: StateFlow<GateState> = _state.asStateFlow()

    /** The gate at once, or null when a scan holds it or others are waiting. */
    fun tryAcquire(job: ScanJob): Lease? = synchronized(lock) {
        if (holder != null || line.isNotEmpty()) return null
        Lease(this, job).also {
            holder = it
            publish()
        }
    }

    /** Suspends until it is [job]'s turn. Cancelling leaves the line; a turn handed over at that moment is passed on. */
    suspend fun acquire(job: ScanJob): Lease {
        val waiter: Waiter
        synchronized(lock) {
            if (holder == null && line.isEmpty()) {
                return Lease(this, job).also {
                    holder = it
                    publish()
                }
            }
            waiter = Waiter(job, seq++)
            line += waiter
            line.sortWith(compareByDescending<Waiter> { it.job.priority }.thenBy { it.seq })
            publish()
        }
        try {
            return waiter.turn.await()
        } catch (e: CancellationException) {
            val handed = synchronized(lock) {
                line.remove(waiter)
                publish()
                waiter.handed
            }
            // The turn may have been handed over just before the cancel arrived: give it straight on.
            handed?.close()
            throw e
        }
    }

    private fun higherWaiting(priority: JobPriority): Boolean = synchronized(lock) { line.any { it.job.priority > priority } }

    private fun release(lease: Lease) {
        synchronized(lock) {
            if (holder !== lease) return
            holder = null
            val next = line.removeFirstOrNull()
            if (next != null) {
                val handed = Lease(this, next.job)
                holder = handed
                next.handed = handed
                next.turn.complete(handed)
            }
            publish()
        }
    }

    private fun publish() {
        _state.value = GateState(holder?.job, line.map { it.job })
    }
}

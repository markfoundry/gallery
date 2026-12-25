package com.markfoundry.gallery.perf

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * The wiring every heavy scan shares, in one place so the lease and the status line cannot leak differently in each
 * scan: take the [gate], then anything else the scan needs ([gated]'s `enter`), run, and always give everything back,
 * whether the scan ended, was cancelled at any point, or threw. Pure (the pacer comes from [pacingFactory]), so the
 * leaks that lived in the first version's hand-written copies are unit tests.
 */
class ScanRunner(
    val gate: ScanGate,
    val status: ScanStatusHub,
    private val pacingFactory: (job: ScanJob, owner: Any, shouldStop: () -> Boolean) -> Pacing,
) {
    /** One run that holds the gate. */
    class Run internal constructor(val lease: ScanGate.Lease, val job: ScanJob, private val runner: ScanRunner) {
        internal var pacing: Pacing? = null

        /** Who owns this run's line under [ScanJob.name] (see [ScanStatusHub]). */
        val owner: Any get() = lease.tag ?: lease

        /** A job with a higher priority is waiting: finish the unit in hand, save the checkpoint and stop. */
        fun shouldYield(): Boolean = lease.shouldYield()

        /** The pacer of this run; [shouldStop] is asked between units. At most one per run. */
        fun pacing(shouldStop: () -> Boolean): Pacing = runner.pacingFactory(job, owner, shouldStop).also { pacing = it }
    }

    /**
     * The gate for [job], or null when it could not be had within [waitMs] (null: as long as it takes). The status line
     * says who it waits for. A cancelled wait leaves neither a place in line nor a line of text.
     */
    suspend fun acquire(job: ScanJob, waitMs: Long? = BY_PRIORITY): ScanGate.Lease? {
        val limit = if (waitMs == BY_PRIORITY) defaultWait(job) else waitMs
        val token = Any()
        gate.tryAcquire(job)?.let {
            it.tag = token
            status.take(job.name, token, ScanCondition.Running)
            return it
        }
        status.take(job.name, token, ScanCondition.Waiting(gate.state.value.holder?.name ?: "Another scan"))
        val lease = try {
            gate.acquireWithin(job, limit)
        } catch (e: CancellationException) {
            status.clear(job.name, token)
            throw e
        }
        if (lease == null) {
            status.clear(job.name, token)
        } else {
            lease.tag = token
            status.report(job.name, ScanCondition.Running, owner = token)
        }
        return lease
    }

    /**
     * Runs [body] holding the gate for [job]. Returns [busy] when the gate could not be had within [waitMs], or when
     * [enter] said no. [enter] is whatever else the scan must hold first (Smart search's own lock): it runs with the gate
     * already held, so a cancel while it waits gives the gate back, and [leave] runs only if [enter] said yes. A pass that
     * ended because the phone said pause (the pacer's `deferredFor`) leaves its "Paused: ..." line up until the next try.
     */
    suspend fun <R> gated(
        job: ScanJob,
        waitMs: Long? = BY_PRIORITY,
        busy: () -> R,
        enter: suspend () -> Boolean = { true },
        leave: suspend () -> Unit = {},
        body: suspend (Run) -> R,
    ): R {
        // Waiting here, on the thread the scan that holds the gate runs on, would never end.
        check(!ScanThreads.isScanThread()) { "ScanRunner.gated: called on the scan thread" }
        val lease = acquire(job, waitMs) ?: return busy()
        val run = Run(lease, job, this)
        var entered = false
        try {
            if (!enter()) return busy()
            entered = true
            return body(run)
        } finally {
            withContext(NonCancellable) {
                if (entered) leave()
                lease.close()
                if (run.pacing?.deferredFor == null) status.clear(job.name, run.owner)
            }
        }
    }

    /**
     * For a scan that needs no gate (Places: input and output bound, on its own thread) but still obeys the budget: runs
     * [body] with a pacer and a status line. Blocking; call it off the main thread. Like [gated], a pass the pacer
     * deferred keeps its "Paused: ..." line.
     */
    fun <R> paced(job: ScanJob, shouldStop: () -> Boolean, body: (Pacing) -> R): R {
        val token = Any()
        status.take(job.name, token, ScanCondition.Running)
        val pacing = pacingFactory(job, token, shouldStop)
        try {
            return body(pacing)
        } finally {
            if (pacing.deferredFor == null) status.clear(job.name, token)
        }
    }

    private fun defaultWait(job: ScanJob): Long? = if (job.priority == JobPriority.AUTOMATIC) AUTOMATIC_WAIT_MS else null

    companion object {
        /** `waitMs` meaning "by who asked": an automatic scan gives up after [AUTOMATIC_WAIT_MS], any other waits as long as it takes (null). */
        const val BY_PRIORITY = -1L

        /** An automatic scan queued behind another gives up after this long and is tried again later (WorkManager). */
        const val AUTOMATIC_WAIT_MS = 60_000L

        /** A "Scan now" worker waits this long for the gate before it shows its notification; then WorkManager tries again soon. */
        const val MANUAL_WORKER_WAIT_MS = 20_000L
    }
}

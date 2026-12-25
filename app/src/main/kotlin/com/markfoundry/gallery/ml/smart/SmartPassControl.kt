package com.markfoundry.gallery.ml.smart

import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.gallery.perf.ScanRunner
import kotlinx.coroutines.sync.Mutex

/**
 * The locks and flags around one Smart search pass, apart from Android so the lease and status bugs that lived in
 * `SmartRuntime.runScan` are unit tests ([SmartPassControlTest]). One pass at a time ([scanLock]), on top of the app-wide
 * gate ([ScanRunner]): a "Scan now" stops an automatic pass and takes over, an automatic pass that finds another pass
 * running does nothing (at once: it does not wait for the gate first), and "Delete the index" stops any pass ([halt]).
 */
class SmartPassControl {
    /** One pass at a time, so one image model in memory at a time. */
    val scanLock = Mutex()

    /** Set while a "Scan now" waits for an automatic pass to stop and hand over. */
    @Volatile var preempt = false
        private set

    /** Set while "Delete the index" waits for any pass to stop. */
    @Volatile var halt = false

    /** Whether the pass should stop at its next photo for a reason of its own (the caller adds WorkManager's stop and the gate's yield). */
    fun shouldStop(manual: Boolean, paused: Boolean): Boolean = halt || (!manual && (preempt || paused))

    /**
     * Runs [body] as the one pass. [skipped] is the result for an automatic pass that finds the index paused or a pass already
     * running; [gateBusy] when the gate could not be had within [waitMs]. [onManualStart] runs for a "Scan now" once it holds
     * both (it lifts the Pause). Everything taken is given back in every case: a cancel while waiting for the gate or for the
     * lock, a throw, and the end.
     */
    suspend fun <R> pass(
        runner: ScanRunner,
        job: ScanJob,
        manual: Boolean,
        paused: () -> Boolean,
        waitMs: Long?,
        onManualStart: () -> Unit,
        skipped: () -> R,
        gateBusy: () -> R,
        body: suspend (ScanRunner.Run) -> R,
    ): R {
        if (manual) {
            // Asks a running Smart search pass (and, through the gate, any other automatic scan) to hand over.
            preempt = true
        } else if (paused() || scanLock.isLocked) {
            // Another pass is running (or the index is being deleted): an automatic pass has nothing to do, so it does not queue for
            // the gate (up to a minute), take over the status line or ask to be retried for as long as the other one runs.
            return skipped()
        }
        var turnedAway = false
        try {
            return runner.gated(
                job,
                waitMs = waitMs,
                busy = { if (turnedAway) skipped() else gateBusy() },
                enter = {
                    preempt = false
                    if (manual) {
                        scanLock.lock()
                        onManualStart()
                        true
                    } else if (paused() || !scanLock.tryLock()) {
                        turnedAway = true
                        false
                    } else {
                        true
                    }
                },
                leave = { scanLock.unlock() },
                body = body,
            )
        } finally {
            preempt = false
        }
    }
}

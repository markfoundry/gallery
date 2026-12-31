package com.markfoundry.gallery.ml

import com.markfoundry.gallery.perf.JobPriority
import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.gallery.perf.ScanRunner

/** What a scan worker tells WorkManager. [CATCH_UP]: end normally and start the one-time catch-up pass ([WorkerPass.retrySoon]). */
enum class WorkerVerdict { SUCCESS, RETRY, CATCH_UP }

/**
 * The shape of a scan worker, apart from Android (so the order of events is a unit test): take the gate (a "Scan now" waits
 * only [ScanRunner.MANUAL_WORKER_WAIT_MS]), then, only then, go foreground with the notification, then scan; a busy gate or a
 * pass that stopped (a higher priority scan, the phone said pause, the system's time limit) is retried soon from the checkpoint.
 */
internal object WorkerPass {
    suspend fun <O> run(
        runner: ScanRunner,
        job: ScanJob,
        goForeground: suspend () -> Boolean,
        scan: suspend (run: ScanRunner.Run, foreground: Boolean) -> O,
        retry: (O) -> Boolean,
        manualWaitMs: Long = ScanRunner.MANUAL_WORKER_WAIT_MS,
        periodic: Boolean = false,
    ): WorkerVerdict {
        val manual = job.priority == JobPriority.MANUAL
        return runner.gated(
            job,
            waitMs = if (manual) manualWaitMs else ScanRunner.BY_PRIORITY,
            busy = { retrySoon(periodic) },
        ) { run ->
            val foreground = manual && goForeground()
            if (retry(scan(run, foreground))) retrySoon(periodic) else WorkerVerdict.SUCCESS
        }
    }

    /**
     * Whether a "Scan now" worker runs as a manual pass: only on its first try, and only with a screen of the app showing. A pass
     * that WorkManager runs again, or one that starts with no screen (it waited for the charger), cannot show its notification, so
     * it is an automatic pass: paced as one, held by the battery rules, and the automatic scans do not give way to it.
     */
    fun manual(asked: Boolean, attempt: Int, appVisible: Boolean): Boolean = asked && attempt == 0 && appVisible

    /**
     * What a worker whose pass stopped early (and must go on soon) answers. A one-time worker retries with its linear back-off.
     * A [periodic] one is constrained to an idle phone, and WorkManager refuses a back-off on those, so it ends normally and
     * a one-time catch-up pass (no idle constraint, linear back-off) goes on from the checkpoint.
     */
    fun retrySoon(periodic: Boolean): WorkerVerdict = if (periodic) WorkerVerdict.CATCH_UP else WorkerVerdict.RETRY

    /** People: stopped or the library unreadable is tried again soon; everything else waits for something to change. */
    fun retryPeople(outcome: ScanOutcome): Boolean = outcome == ScanOutcome.STOPPED || outcome == ScanOutcome.LIBRARY_UNREADABLE
}

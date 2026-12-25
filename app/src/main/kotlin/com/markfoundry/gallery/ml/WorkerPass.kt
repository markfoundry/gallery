package com.markfoundry.gallery.ml

import com.markfoundry.gallery.perf.JobPriority
import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.gallery.perf.ScanRunner

/** What a scan worker tells WorkManager. */
enum class WorkerVerdict { SUCCESS, RETRY }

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
    ): WorkerVerdict {
        val manual = job.priority == JobPriority.MANUAL
        return runner.gated(
            job,
            waitMs = if (manual) manualWaitMs else ScanRunner.BY_PRIORITY,
            busy = { WorkerVerdict.RETRY },
        ) { run ->
            val foreground = manual && goForeground()
            if (retry(scan(run, foreground))) WorkerVerdict.RETRY else WorkerVerdict.SUCCESS
        }
    }

    /** People: stopped or the library unreadable is tried again soon; everything else waits for something to change. */
    fun retryPeople(outcome: ScanOutcome): Boolean = outcome == ScanOutcome.STOPPED || outcome == ScanOutcome.LIBRARY_UNREADABLE
}

package com.markfoundry.gallery.backup

import com.markfoundry.gallery.perf.JobPriority
import com.markfoundry.gallery.perf.Pacing
import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.gallery.perf.ScanRunner

/**
 * How a backup run is paced, apart from Android so the status line, the lease and the order of events are unit tests
 * ([BackupPassTest]). A backup is input and output bound and can last for hours, so it is **paced but not gated** (docs/EFFICIENCY.md:
 * behind the gate it would block, or be blocked by, a Smart search pass for hours): it obeys the battery, heat and memory
 * rules and shows its line, and never takes the gate.
 *
 * 1. [deferred], before anything is read, opened, listed or shown: a run nobody is waiting for (the automatic one) that the phone
 *    says to leave alone ends at once and the worker is run again soon (its "Paused: ..." line stays up); a run the user started
 *    ("Back up now") is never deferred, it waits out the pause in the process, in 1 s slices that look for Stop.
 * 2. the worker goes to the foreground, 3. [run] with a pacer the engine asks after every file ([BackupControl.between]).
 */
internal object BackupPass {
    /** The scan's name for the status line under the backup card and its saved pause. Unique among the scans. */
    const val JOB = "Backup"

    /** "Back up now" is [JobPriority.MANUAL] (more of the budget, never waits for the charger); an automatic start is [JobPriority.AUTOMATIC]. */
    fun job(auto: Boolean): ScanJob = ScanJob(JOB, if (auto) JobPriority.AUTOMATIC else JobPriority.MANUAL)

    /** True when the phone says to leave it alone and this run is unattended: nothing was touched, the line says why. Blocking, off the main thread. */
    fun deferred(runner: ScanRunner, job: ScanJob, shouldStop: () -> Boolean): Boolean = runner.paced(job, shouldStop) { !it.mayStart() }

    /**
     * Runs [body] with the pacer and the status line; [shouldStop] must be the run's own stop test too (the user's Stop ends a
     * wait for a pause). A run the pacer deferred keeps its "Paused: ..." line for the retry.
     */
    fun <R> run(runner: ScanRunner, job: ScanJob, shouldStop: () -> Boolean, body: (Pacing) -> R): R = runner.paced(job, shouldStop, body)
}

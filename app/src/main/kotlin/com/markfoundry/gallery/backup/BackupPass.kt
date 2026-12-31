package com.markfoundry.gallery.backup

import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.perf.JobPriority
import com.markfoundry.gallery.perf.Pacing
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.Reason
import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.gallery.perf.ScanRunner

/**
 * How a backup run is paced, apart from Android so the status line, the lease and the order of events are unit tests
 * ([BackupPassTest]). A backup is input and output bound and can last for hours, so it is **paced but not gated** (docs/EFFICIENCY.md:
 * behind the gate it would block, or be blocked by, a Smart search pass for hours): it obeys the battery, heat and memory
 * rules and shows its line, and never takes the gate.
 *
 * Every run is **unattended** as far as the pacer goes, "Back up now" too: a run that the phone says to leave alone never waits
 * in the process (a foreground service that does nothing for hours spends the day's dataSync time, holds a wake lock and shows a
 * frozen notification). It ends at a file boundary as Stopped and WorkManager runs it again after its linear back-off.
 *
 * 1. [deferred], before anything is read, opened, listed or shown: a run that the phone says to leave alone ends at once and the
 *    worker is run again soon (its "Paused: ..." line stays up);
 * 2. the worker goes to the foreground, 3. [run] with a pacer the engine asks after every file ([BackupControl.between]). The
 *    pacer's stop test is the run's own plus the Vault-import hold, so an import that starts while the run is between two files
 *    ends it as `BackupEnd.Held`, not as a plain stop.
 */
internal object BackupPass {
    /** The scan's name for the status line under the backup card and its saved pause. Unique among the scans. */
    const val JOB = "Backup"
    private const val TAG = "PhotoBackup"

    /**
     * "Back up now" is [JobPriority.MANUAL] (more of the budget, 0.8 core); an automatic start is [JobPriority.AUTOMATIC] (0.4). Both are
     * unattended: the battery rules apply to "Back up now" too, and a pause ends the run instead of waiting in the process. Both are **light**: an
     * upload holds about 10 MiB, so swap alone never pauses or defers a run (it only narrows the uploads at once, [PacerPause.uploadsAllowed]); a
     * real shortage (the system's flag, under the critical line, a RUNNING_LOW trim) does, as for every scan.
     */
    fun job(auto: Boolean): ScanJob = ScanJob(JOB, if (auto) JobPriority.AUTOMATIC else JobPriority.MANUAL, unattended = true, light = true)

    /**
     * True when the phone says to leave it alone: nothing was touched, the line says why, and so does the log (docs/CLOUD_BACKUP.md 13.14: the
     * reason, and for memory the numbers it was decided on), under [tag] (Free up space asks it too, and its line is not a backup's).
     * Blocking, off the main thread.
     */
    fun deferred(runner: ScanRunner, job: ScanJob, shouldStop: () -> Boolean, tag: String = TAG): Boolean = deferral(runner, job, shouldStop, tag).deferred

    /** What [deferred] found: whether the run is left for later, and the phone's reason when it gave one (null for a stop). */
    class Deferral(val deferred: Boolean, val reason: Reason?)

    /** [deferred] with its reason, for a caller that tells the user why ([BackupTell.paused]). */
    fun deferral(runner: ScanRunner, job: ScanJob, shouldStop: () -> Boolean, tag: String = TAG): Deferral = runner.paced(job, shouldStop) {
        val deferred = !it.mayStart()
        if (deferred) Log.i(tag, "deferred: nothing was started, ${BackupWhy.pauseText(it.deferredFor, held = false, memory = Perf::memoryNumbers)}")
        Deferral(deferred, if (deferred) it.deferredFor else null)
    }

    /**
     * Runs [body] with the pacer and the status line; [shouldStop] must be the run's own stop test too, the Vault-import hold
     * included (a sleep between two files looks at it). A run the pacer deferred keeps its "Paused: ..." line for the retry.
     */
    fun <R> run(runner: ScanRunner, job: ScanJob, shouldStop: () -> Boolean, body: (Pacing) -> R): R = runner.paced(job, shouldStop, body)
}

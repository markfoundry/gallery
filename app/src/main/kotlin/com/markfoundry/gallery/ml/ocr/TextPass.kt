package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.WorkerPass
import com.markfoundry.gallery.ml.WorkerVerdict
import com.markfoundry.gallery.ml.smart.SmartPassControl
import com.markfoundry.gallery.perf.JobPriority
import com.markfoundry.gallery.perf.Pacing
import com.markfoundry.gallery.perf.ScanCondition
import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.gallery.perf.ScanRunner
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * How one Live Text pass takes its turn at the one-heavy-scan-at-a-time gate, apart from Android so the lease, the status
 * line and the order of events are unit tests ([TextPassTest]). The same shape as Smart search's `SmartRuntime.runScan`:
 *
 * 0. an unfinished import into the Vault ([TextPass.run]'s `hold`): checked before anything else, so the pass takes no gate (a
 *    "Scan now" would make scans that are running give way for nothing), never goes to the foreground and is not retried; the
 *    status line says "Finish adding to the Vault first". An import that begins during a pass stops it at the next photo as
 *    below, and the retry that follows ends here;
 * 1. the gate (and [SmartPassControl]'s lock, the preempt and halt flags: one pass at a time, a "Scan now" stops an automatic
 *    pass and takes over, an automatic pass that finds another running does nothing, at once, without waiting for the gate);
 * 2. [onStart], which is where the worker goes to the foreground, only now that the pass holds the gate;
 * 3. the scan thread (background priority, so ONNX's pool is too);
 * 4. [Pacing.mayStart] before anything is opened: a hot or low phone defers an unattended pass at no cost (its "Paused: ..."
 *    line stays up and the worker is run again soon), and a pass someone is waiting for waits in the process instead;
 * 5. the scan, which asks the pacer after every photo; a pass that the pacer deferred lets go of the models ([closeModels]) as it
 *    ends, as the other scans do (an unattended pass that pauses does not wait, so nothing else would close them for a minute).
 */
internal object TextPass {
    /** The scan this pass is, by name, for the gate, the status line under Settings > Live Text and the saved pause. */
    const val JOB = LiveTextRuntime.JOB

    fun job(manual: Boolean, onlyWhileCharging: Boolean): ScanJob =
        ScanJob(JOB, if (manual) JobPriority.MANUAL else JobPriority.AUTOMATIC, onlyWhileCharging = onlyWhileCharging)

    /**
     * Runs one pass. [heldByVault] is the result while an import into the Vault is unfinished (not retried: the daily pass or the
     * next new-photos pass goes on once it is finished); [skipped] is the result for an automatic pass that finds the index paused or a pass running; [gateBusy]
     * when the gate was not free within [waitMs] (the status line then says who it waited for until the retry, not nothing);
     * [stopped] when the pacer says the phone is to be left alone. [scan] gets the pacer and the stop test (WorkManager stopped the
     * work, Pause, Delete, the coroutine ended, a more important scan waits for the gate, [hold]: an unfinished import into the
     * Vault) and runs on [scanContext]; a pacer that waits for a pause (a "Scan now") sees the same stop test.
     */
    suspend fun <R> run(
        control: SmartPassControl,
        runner: ScanRunner,
        job: ScanJob,
        paused: () -> Boolean,
        waitMs: Long?,
        onManualStart: () -> Unit,
        isStopped: () -> Boolean,
        hold: () -> Boolean,
        heldByVault: () -> R,
        onStart: suspend () -> Unit,
        scanContext: CoroutineContext,
        skipped: () -> R,
        gateBusy: () -> R,
        stopped: () -> R,
        closeModels: () -> Unit,
        scan: (pacing: Pacing, stop: () -> Boolean) -> R,
    ): R {
        val manual = job.priority == JobPriority.MANUAL
        // Photos being added to the Vault are still in the library, in the clear, for as long as the import's journal exists (days, if the
        // Trash dialog was cancelled): nothing is taken, started or retried meanwhile. A paused index leaves an automatic pass nothing to say.
        val vaultMatters = { hold() && (manual || !paused()) }
        if (vaultMatters()) {
            vaultLine(runner, job)
            return heldByVault()
        }
        val result = control.pass(
            runner, job, manual,
            paused = paused,
            waitMs = waitMs,
            onManualStart = onManualStart,
            skipped = skipped,
            gateBusy = {
                // The wait for the gate cleared the line; the retry is soon, and the page should say what it is waiting for until then.
                // (Not when the holder is a pass of this same job: that is the pass that owns the line, and it is not waiting for itself.)
                runner.gate.state.value.holder?.takeIf { it.name != job.name }?.let { runner.status.report(job.name, ScanCondition.Waiting(it.name)) }
                gateBusy()
            },
        ) { run ->
            onStart()
            withContext(scanContext) {
                val stop = { isStopped() || hold() || control.shouldStop(manual, paused()) || !isActive || run.shouldYield() }
                val pacing = run.pacing(stop)
                if (!pacing.mayStart()) {
                    stopped()
                } else {
                    scan(pacing, stop).also { if (pacing.deferredFor != null) closeModels() }
                }
            }
        }
        // An import that began during the pass stopped it (the retry will find it held): the page says why until then.
        if (vaultMatters()) vaultLine(runner, job)
        return result
    }

    /** The line says why nothing runs. A run of its own takes the line away, and a pass that ends afterwards cannot wipe it. */
    private fun vaultLine(runner: ScanRunner, job: ScanJob) = runner.status.take(job.name, Any(), ScanCondition.VaultImport)

    /** A pass that stopped early, or could not read the library, is tried again soon from its checkpoint; the rest wait for something to change. */
    fun retry(outcome: TextOutcome): Boolean = outcome == TextOutcome.STOPPED || outcome == TextOutcome.LIBRARY_UNREADABLE

    /**
     * What the worker tells WorkManager. [periodic]: the daily pass, which needs an idle phone, so WorkManager refuses a back-off
     * on it (it throws when the request is built): it ends normally and a one-time catch-up pass carries the back-off.
     */
    fun verdict(outcome: TextOutcome, periodic: Boolean): WorkerVerdict =
        if (retry(outcome)) WorkerPass.retrySoon(periodic) else WorkerVerdict.SUCCESS
}

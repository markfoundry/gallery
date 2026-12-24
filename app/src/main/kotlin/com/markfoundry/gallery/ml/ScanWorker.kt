package com.markfoundry.gallery.ml

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Runs one [Scanner] pass. Background passes wait for the charger, a battery that is not low and an idle
 * phone; "Scan now" waits for nothing but the battery. Both are resumable: each batch of 200 photos is a
 * checkpoint, and a stopped worker (charger unplugged, the system's time limit) picks up where it left off.
 *
 * This is plain background work, no foreground service and no notification: the permissions for those
 * are not in the manifest yet (docs/models.md, "Scan now as a foreground service", lists what to add).
 */
class ScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        val outcome = PeopleRuntime.get(applicationContext).scanner().run(
            manual = manual,
            shouldStop = { isStopped },
            onProgress = { p -> setProgressAsync(workDataOf(KEY_DONE to p.done, KEY_TOTAL to p.total, KEY_MANUAL to p.manual)) },
        )
        // Stopped: try again later from the checkpoint. Everything else waits for something to change
        // (consent, access, models, new photos), which the next periodic pass or "Scan now" picks up.
        return if (outcome == ScanOutcome.STOPPED) Result.retry() else Result.success()
    }

    companion object {
        const val KEY_MANUAL = "manual"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
    }
}

/** Whether a scan is running, and whether it was started from "Scan now". */
data class ScanWorkState(val running: Boolean, val manual: Boolean)

object ScanScheduler {
    fun constraints(c: ScanConstraints): Constraints = Constraints.Builder()
        .setRequiresCharging(c.requiresCharging)
        .setRequiresBatteryNotLow(c.requiresBatteryNotLow)
        .setRequiresDeviceIdle(c.requiresDeviceIdle)
        .build()

    /** The daily background pass (kept, or updated when "Scan only while charging" changes). */
    fun scheduleBackground(context: Context, onlyWhileCharging: Boolean) {
        val request = PeriodicWorkRequestBuilder<ScanWorker>(ScanPolicy.PERIOD_HOURS, TimeUnit.HOURS)
            .setConstraints(constraints(ScanPolicy.background(onlyWhileCharging)))
            .addTag(ScanPolicy.UNIQUE_BACKGROUND)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(ScanPolicy.UNIQUE_BACKGROUND, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** "Scan now": starts at once (still not on a low battery). */
    fun scanNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<ScanWorker>()
            .setConstraints(constraints(ScanPolicy.now()))
            .setInputData(workDataOf(ScanWorker.KEY_MANUAL to true))
            .addTag(ScanPolicy.UNIQUE_NOW)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(ScanPolicy.UNIQUE_NOW, ExistingWorkPolicy.KEEP, request)
    }

    /** "Pause": stops a "Scan now" pass; the background pass still waits for the charger. */
    fun pause(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(ScanPolicy.UNIQUE_NOW)
    }

    /** Delete-all: nothing may scan any more. */
    fun cancelAll(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(ScanPolicy.UNIQUE_NOW)
        wm.cancelUniqueWork(ScanPolicy.UNIQUE_BACKGROUND)
    }

    fun state(context: Context): Flow<ScanWorkState> = WorkManager.getInstance(context)
        .getWorkInfosFlow(WorkQuery.fromUniqueWorkNames(ScanPolicy.UNIQUE_BACKGROUND, ScanPolicy.UNIQUE_NOW))
        .map { infos ->
            val running = infos.filter { it.state == WorkInfo.State.RUNNING }
            ScanWorkState(running = running.isNotEmpty(), manual = running.any { ScanPolicy.UNIQUE_NOW in it.tags })
        }
}

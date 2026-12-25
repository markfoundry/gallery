package com.markfoundry.gallery.ml.smart

import android.content.Context
import androidx.work.BackoffPolicy
import com.markfoundry.gallery.log.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.markfoundry.gallery.R
import com.markfoundry.gallery.ml.NoticeChannel
import com.markfoundry.gallery.ml.ScanNotifications
import com.markfoundry.gallery.ml.WorkerPass
import com.markfoundry.gallery.ml.WorkerVerdict
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.ScanRunner
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.SettingsStore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Runs one Smart search pass through [SmartRuntime.runScan]. The same machinery as People's scan: WorkManager, its
 * one foreground service with the dataSync type already in the manifest, and the shared progress notification
 * ([ScanNotifications.progress]) on Smart search's own quiet channel. "Scan now" runs in the foreground with the
 * notification; automatic passes never show one. Every pass is resumable: each group of photos is a checkpoint.
 */
class SmartScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        val runtime = SmartRuntime.get(applicationContext)
        // "Scan now" waits a little for the gate before it shows a notification: a scan that only waits for another says so
        // in Settings and is tried again soon, instead of a "Indexing photos" notice with nothing happening.
        var foreground = false
        var last = 0L
        val outcome = runtime.runScan(
            manual,
            isStopped = { isStopped },
            waitMs = if (manual) ScanRunner.MANUAL_WORKER_WAIT_MS else ScanRunner.BY_PRIORITY,
            onStart = { foreground = manual && goForeground() },
        ) { p ->
            setProgressAsync(workDataOf(KEY_DONE to p.done, KEY_TOTAL to p.total))
            // The notification follows every group, but at most twice a second.
            val now = System.currentTimeMillis()
            if (foreground && p.phase == SmartPhase.RUNNING && now - last > NOTICE_EVERY_MS) {
                last = now
                setForegroundAsync(info(p))
            }
        }
        if (outcome == SmartOutcome.LIBRARY_UNREADABLE) Log.w(TAG, "doWork: the library could not be read, retrying later")
        // STOPPED: the gate was busy, the phone said pause, or a higher priority scan took over: from the checkpoint, soon.
        if (outcome != SmartOutcome.STOPPED && outcome != SmartOutcome.LIBRARY_UNREADABLE) return Result.success()
        return when (WorkerPass.retrySoon(periodic = SmartScheduler.DAILY in tags)) {
            WorkerVerdict.CATCH_UP -> {
                SmartScheduler.catchUp(applicationContext)
                Result.success()
            }
            else -> Result.retry()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = info(SmartProgress(SmartPhase.RUNNING, manual = true))

    private fun info(p: SmartProgress) = ScanNotifications.progress(applicationContext, id, CHANNEL, SmartNotices.notice(p))

    /** Android may refuse (the work began in the background, or today's dataSync time is used up): it then runs as plain work. */
    private suspend fun goForeground(): Boolean = try {
        setForeground(info(SmartProgress(SmartPhase.RUNNING, manual = true)))
        true
    } catch (e: IllegalStateException) {
        Log.w(TAG, "goForeground: not allowed now, indexing in the background", e)
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "goForeground: refused, indexing in the background", e)
        false
    }

    companion object {
        const val KEY_MANUAL = "manual"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        private const val TAG = "SmartSearch"
        private const val NOTICE_EVERY_MS = 500L
        private val CHANNEL = NoticeChannel(
            SmartNotices.CHANNEL_ID, SmartNotices.CHANNEL_NAME, SmartNotices.CHANNEL_DESCRIPTION, SmartNotices.NOTIFICATION_ID,
            R.drawable.ic_stat_smart_search,
        )
    }
}

/** [running]: a pass is running ([manual]: from "Scan now"). [waiting]: "Scan now" is queued (charger or battery). */
data class SmartWorkState(val running: Boolean = false, val manual: Boolean = false, val waiting: Boolean = false)

object SmartScheduler {
    const val NOW = "smart-scan-now"
    const val CATCH_UP = "smart-scan-catchup"
    const val DAILY = "smart-scan-daily"
    private const val PERIOD_HOURS = 24L

    /**
     * A pass that yielded (another scan, a hot or low phone, the system's time limit) is tried again after this long, then 2x,
     * 3x ... (linear), not WorkManager's default of 30 s doubling toward hours: the checkpoint makes a retry cheap, and a
     * yield is not a failure to back away from.
     */
    private const val RETRY_MINUTES = 2L

    /** "Only while charging" holds every pass, "Scan now" too; none runs on a low battery. The daily pass also waits for an idle phone. */
    fun constraints(onlyWhileCharging: Boolean, idle: Boolean = false): Constraints = Constraints.Builder()
        .setRequiresCharging(onlyWhileCharging)
        .setRequiresBatteryNotLow(true)
        .setRequiresDeviceIdle(idle)
        .build()

    /** "Scan now" (and Resume): replaces a queued one so a changed charging choice applies. */
    fun scanNow(context: Context, onlyWhileCharging: Boolean) {
        SmartRuntime.get(context).setPaused(false)
        val request = OneTimeWorkRequestBuilder<SmartScanWorker>()
            .setConstraints(constraints(onlyWhileCharging))
            .setInputData(workDataOf(SmartScanWorker.KEY_MANUAL to true))
            .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_MINUTES, TimeUnit.MINUTES)
            .addTag(NOW)
            .build()
        val wm = WorkManager.getInstance(context)
        val running = wm.getWorkInfosForUniqueWork(NOW).get().any { it.state == WorkInfo.State.RUNNING }
        wm.enqueueUniqueWork(NOW, if (running) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * What should be scheduled for [s]: with Smart search on, the models ready, "Keep up automatically" on and not
     * paused, a daily pass and (when [newPhotos]) a catch-up pass now; otherwise neither. Off cancels everything.
     */
    fun sync(context: Context, s: AppSettings, newPhotos: Boolean = false) {
        val runtime = SmartRuntime.get(context)
        runtime.enabled = s.smartSearchEnabled
        val wm = WorkManager.getInstance(context)
        if (!s.smartSearchEnabled) {
            stopAll(context)
            return
        }
        if (!s.smartSearchAuto || !runtime.readyNow || runtime.paused) {
            wm.cancelUniqueWork(DAILY)
            wm.cancelUniqueWork(CATCH_UP)
            return
        }
        val daily = PeriodicWorkRequestBuilder<SmartScanWorker>(PERIOD_HOURS, TimeUnit.HOURS)
            // No back-off here: WorkManager throws on one for work that needs an idle phone; a stopped daily pass starts [catchUp].
            .setConstraints(constraints(s.smartSearchCharging, idle = true))
            .addTag(DAILY)
            .build()
        wm.enqueueUniquePeriodicWork(DAILY, ExistingPeriodicWorkPolicy.UPDATE, daily)
        if (newPhotos) catchUp(context, s)
    }

    /** A pass for the photos added since the last one, or the rest of a daily pass that stopped early: no idle wait, short linear back-off. */
    fun catchUp(context: Context, s: AppSettings = settings(context)) {
        val request = OneTimeWorkRequestBuilder<SmartScanWorker>()
            .setConstraints(constraints(s.smartSearchCharging))
            .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_MINUTES, TimeUnit.MINUTES)
            .addTag(CATCH_UP)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(CATCH_UP, ExistingWorkPolicy.KEEP, request)
    }

    /** Pause: stops a running pass (it keeps its checkpoint) and holds automatic ones until Resume or "Scan now". */
    fun pause(context: Context) {
        SmartRuntime.get(context).setPaused(true)
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(NOW)
        wm.cancelUniqueWork(CATCH_UP)
    }

    /** Smart search off, the index deleted or the models removed: nothing may run (and no "Paused" line stays behind). */
    fun stopAll(context: Context) {
        Perf.status.clear(SmartRuntime.JOB)
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(NOW)
        wm.cancelUniqueWork(CATCH_UP)
        wm.cancelUniqueWork(DAILY)
    }

    fun state(context: Context): Flow<SmartWorkState> = WorkManager.getInstance(context)
        .getWorkInfosFlow(WorkQuery.fromUniqueWorkNames(NOW, CATCH_UP, DAILY))
        .map { infos ->
            val running = infos.filter { it.state == WorkInfo.State.RUNNING }
            val manual = running.any { NOW in it.tags }
            val queuedNow = infos.any { NOW in it.tags && it.state == WorkInfo.State.ENQUEUED }
            SmartWorkState(running = running.isNotEmpty(), manual = manual, waiting = queuedNow && !manual)
        }

    /** The settings file as the worker sees it (the screens' store writes it). */
    fun settings(context: Context): AppSettings = SettingsStore(context.applicationContext).flow.value
}

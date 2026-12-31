package com.markfoundry.gallery.ml.ocr

import android.content.Context
import com.markfoundry.gallery.log.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.markfoundry.gallery.R
import com.markfoundry.gallery.ml.ExistingWork
import com.markfoundry.gallery.ml.NoticeChannel
import com.markfoundry.gallery.ml.ScanNotifications
import com.markfoundry.gallery.ml.ScanNowPolicy
import com.markfoundry.gallery.ml.ScanPolicy
import com.markfoundry.gallery.ml.WorkerPass
import com.markfoundry.gallery.ml.WorkerVerdict
import com.markfoundry.gallery.ml.asScanNow
import com.markfoundry.gallery.ml.logStop
import com.markfoundry.gallery.perf.ForegroundStart
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.ScanRunner
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.SettingsStore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Runs one Live Text indexing pass through [LiveTextRuntime.runScan]: WorkManager, its one foreground service with the
 * foreground type already in the manifest, and the shared progress notification on Live Text's own quiet channel. "Scan now"
 * runs in the foreground with the notification; automatic passes never show one. Every pass is resumable. A "Scan now" that
 * is run again, or that starts with no screen showing, is an automatic pass ([WorkerPass.manual]).
 *
 * A pass takes the one-heavy-scan-at-a-time gate and is paced ([TextPass], docs/EFFICIENCY.md). A pass that stops early (the
 * gate was busy, the phone said pause, a more important scan took over) is run again soon from its checkpoint: a one-time pass
 * answers `Result.retry()` with the linear 2 minute back-off its request carries; the daily pass needs an idle phone, which
 * WorkManager refuses a back-off on, so it ends normally and starts a one-time catch-up pass ([LiveTextScheduler.catchUp]).
 */
class LiveTextScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        pass()
    } finally {
        logStop(TAG)
    }

    private suspend fun pass(): Result {
        val manual = WorkerPass.manual(inputData.getBoolean(KEY_MANUAL, false), runAttemptCount, Perf.appVisible)
        val runtime = LiveTextRuntime.get(applicationContext)
        // "Scan now" waits a little for the gate before it shows a notification: a scan that only waits for another says so in
        // Settings and is tried again soon, instead of an "Indexing text" notice with nothing happening.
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
            if (foreground && p.phase == TextPhase.RUNNING && now - last > NOTICE_EVERY_MS) {
                last = now
                setForegroundAsync(info(p))
            }
        }
        if (outcome == TextOutcome.LIBRARY_UNREADABLE) Log.w(TAG, "doWork: the library could not be read, retrying later")
        return when (TextPass.verdict(outcome, periodic = LiveTextScheduler.DAILY in tags)) {
            WorkerVerdict.RETRY -> Result.retry()
            WorkerVerdict.CATCH_UP -> {
                LiveTextScheduler.catchUp(applicationContext, LiveTextScheduler.settings(applicationContext).liveTextCharging)
                Result.success()
            }
            WorkerVerdict.SUCCESS -> Result.success()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = info(TextProgress(TextPhase.RUNNING, manual = true))

    private fun info(p: TextProgress) = ScanNotifications.progress(applicationContext, id, CHANNEL, TextNotices.notice(p))

    /** Android may refuse (the work began in the background, or today's foreground time is used up): it then runs as plain work. */
    private suspend fun goForeground(): Boolean =
        ForegroundStart.shared.attempt(TAG, "indexing in the background") { setForeground(info(TextProgress(TextPhase.RUNNING, manual = true))) }

    companion object {
        const val KEY_MANUAL = "manual"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        private const val TAG = "LiveText"
        private const val NOTICE_EVERY_MS = 500L
        private val CHANNEL = NoticeChannel(
            TextNotices.CHANNEL_ID, TextNotices.CHANNEL_NAME, TextNotices.CHANNEL_DESCRIPTION, TextNotices.NOTIFICATION_ID,
            R.drawable.ic_stat_live_text,
        )
    }
}

/** [running]: a pass is running ([manual]: from "Scan now"). [waiting]: "Scan now" is queued (charger or battery). */
data class TextWorkState(val running: Boolean = false, val manual: Boolean = false, val waiting: Boolean = false)

object LiveTextScheduler {
    const val NOW = "livetext-scan-now"
    const val CATCH_UP = "livetext-scan-catchup"
    const val DAILY = "livetext-scan-daily"
    private const val PERIOD_HOURS = 24L

    /** "Only while charging" holds every pass, "Scan now" too; none runs on a low battery. The daily pass also waits for an idle phone. */
    fun constraints(onlyWhileCharging: Boolean, idle: Boolean = false): Constraints = Constraints.Builder()
        .setRequiresCharging(onlyWhileCharging)
        .setRequiresBatteryNotLow(true)
        .setRequiresDeviceIdle(idle)
        .build()

    /**
     * The "Scan now" request. A stop by the system counts as a try and gets the back-off too: WorkManager otherwise starts the
     * work again at once, for as long as the system keeps stopping it.
     */
    internal fun nowRequest(onlyWhileCharging: Boolean): OneTimeWorkRequest = OneTimeWorkRequestBuilder<LiveTextScanWorker>()
        .setConstraints(constraints(onlyWhileCharging))
        .setInputData(workDataOf(LiveTextScanWorker.KEY_MANUAL to true))
        .setBackoffCriteria(BackoffPolicy.LINEAR, ScanPolicy.RETRY_MINUTES, TimeUnit.MINUTES)
        .setBackoffForSystemInterruptions()
        .addTag(NOW)
        .build()

    /** "Scan now" (and Resume). One that is queued or running already stays as it is, its wait included ([ScanNowPolicy]). */
    fun scanNow(context: Context, onlyWhileCharging: Boolean) {
        LiveTextRuntime.get(context).setPaused(false)
        val wm = WorkManager.getInstance(context)
        val policy = when (ScanNowPolicy.existing(queuedNow(wm), onlyWhileCharging)) {
            ExistingWork.KEEP -> ExistingWorkPolicy.KEEP
            ExistingWork.REPLACE -> ExistingWorkPolicy.REPLACE
        }
        wm.enqueueUniqueWork(NOW, policy, nowRequest(onlyWhileCharging))
    }

    /** A "Scan now" that waits follows a changed charging choice. Nothing else is queued or restarted: the pages call this each time they are shown. */
    fun followCharging(context: Context, onlyWhileCharging: Boolean) {
        val wm = WorkManager.getInstance(context)
        if (ScanNowPolicy.chargingChanged(queuedNow(wm), onlyWhileCharging)) wm.enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, nowRequest(onlyWhileCharging))
    }

    private fun queuedNow(wm: WorkManager): List<ScanNowPolicy.Work> = wm.getWorkInfosForUniqueWork(NOW).get().map { it.asScanNow() }

    /**
     * What should be scheduled for [s]: with Live Text and its index on, its model files on the phone and not paused, a daily
     * pass and (when [newPhotos]) a catch-up pass now; otherwise neither. Off, or no model files, cancels everything.
     */
    fun sync(context: Context, s: AppSettings, newPhotos: Boolean = false) {
        val runtime = LiveTextRuntime.get(context)
        val wm = WorkManager.getInstance(context)
        if (!s.liveTextEnabled || !s.liveTextIndex) {
            stopAll(context)
            return
        }
        // No model files yet (they are downloaded on request): nothing to schedule. It runs again when they arrive (LiveTextSync).
        if (!runtime.ocr.available()) {
            stopAll(context)
            return
        }
        if (runtime.paused) {
            wm.cancelUniqueWork(DAILY)
            wm.cancelUniqueWork(CATCH_UP)
            return
        }
        val daily = PeriodicWorkRequestBuilder<LiveTextScanWorker>(PERIOD_HOURS, TimeUnit.HOURS)
            // No back-off here: WorkManager throws on one for work that needs an idle phone (a stopped daily pass starts catchUp).
            .setConstraints(constraints(s.liveTextCharging, idle = true))
            .addTag(DAILY)
            .build()
        wm.enqueueUniquePeriodicWork(DAILY, ExistingPeriodicWorkPolicy.UPDATE, daily)
        if (newPhotos) catchUp(context, s.liveTextCharging, delayed = false)
    }

    /**
     * A one-time pass for the photos not read yet: at once ([delayed] false: new photos), or after the short retry delay (the
     * daily pass stopped early: a hot or low phone, another scan, the system's time limit). Not constrained to an idle phone, so
     * it can carry the linear back-off the daily pass cannot ([ScanPolicy.RETRY_MINUTES]). Kept when one is queued already.
     */
    fun catchUp(context: Context, onlyWhileCharging: Boolean, delayed: Boolean = true) {
        val request = OneTimeWorkRequestBuilder<LiveTextScanWorker>()
            .setConstraints(constraints(onlyWhileCharging))
            .apply { if (delayed) setInitialDelay(ScanPolicy.RETRY_MINUTES, TimeUnit.MINUTES) }
            .setBackoffCriteria(BackoffPolicy.LINEAR, ScanPolicy.RETRY_MINUTES, TimeUnit.MINUTES)
            .setBackoffForSystemInterruptions()
            .addTag(CATCH_UP)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(CATCH_UP, ExistingWorkPolicy.KEEP, request)
    }

    /** Pause: stops a running pass (it keeps its checkpoint) and holds automatic ones until Resume or "Scan now". */
    fun pause(context: Context) {
        LiveTextRuntime.get(context).setPaused(true)
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(NOW)
        wm.cancelUniqueWork(CATCH_UP)
        // A "Paused: phone is warm" line left by a deferred pass says nothing once nothing will run.
        Perf.status.clear(LiveTextRuntime.JOB)
    }

    /** Live Text or its index off, or the index deleted: nothing may run. */
    fun stopAll(context: Context) {
        Perf.status.clear(LiveTextRuntime.JOB)
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(NOW)
        wm.cancelUniqueWork(CATCH_UP)
        wm.cancelUniqueWork(DAILY)
    }

    fun state(context: Context): Flow<TextWorkState> = WorkManager.getInstance(context)
        .getWorkInfosFlow(WorkQuery.fromUniqueWorkNames(NOW, CATCH_UP, DAILY))
        .map { infos ->
            val running = infos.filter { it.state == WorkInfo.State.RUNNING }
            val manual = running.any { NOW in it.tags }
            val queuedNow = infos.any { NOW in it.tags && it.state == WorkInfo.State.ENQUEUED }
            TextWorkState(running = running.isNotEmpty(), manual = manual, waiting = queuedNow && !manual)
        }

    /** The settings file as the worker sees it (the screens' store writes it). */
    fun settings(context: Context): AppSettings = SettingsStore(context.applicationContext).flow.value
}

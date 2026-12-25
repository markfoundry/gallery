package com.markfoundry.gallery.ml.ocr

import android.content.Context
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
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.SettingsStore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Runs one Live Text indexing pass through [LiveTextRuntime.runScan]: WorkManager, its one foreground service with the
 * dataSync type already in the manifest, and the shared progress notification on Live Text's own quiet channel. "Scan now"
 * runs in the foreground with the notification; automatic passes never show one. Every pass is resumable.
 */
class LiveTextScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        val runtime = LiveTextRuntime.get(applicationContext)
        val foreground = manual && goForeground()
        var last = 0L
        val outcome = runtime.runScan(manual, isStopped = { isStopped }) { p ->
            setProgressAsync(workDataOf(KEY_DONE to p.done, KEY_TOTAL to p.total))
            // The notification follows every group, but at most twice a second.
            val now = System.currentTimeMillis()
            if (foreground && p.phase == TextPhase.RUNNING && now - last > NOTICE_EVERY_MS) {
                last = now
                setForegroundAsync(info(p))
            }
        }
        if (outcome == TextOutcome.LIBRARY_UNREADABLE) Log.w(TAG, "doWork: the library could not be read, retrying later")
        return if (outcome == TextOutcome.STOPPED || outcome == TextOutcome.LIBRARY_UNREADABLE) Result.retry() else Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = info(TextProgress(TextPhase.RUNNING, manual = true))

    private fun info(p: TextProgress) = ScanNotifications.progress(applicationContext, id, CHANNEL, TextNotices.notice(p))

    /** Android may refuse (the work began in the background, or today's dataSync time is used up): it then runs as plain work. */
    private suspend fun goForeground(): Boolean = try {
        setForeground(info(TextProgress(TextPhase.RUNNING, manual = true)))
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

    /** "Scan now" (and Resume): replaces a queued one so a changed charging choice applies. */
    fun scanNow(context: Context, onlyWhileCharging: Boolean) {
        LiveTextRuntime.get(context).setPaused(false)
        val request = OneTimeWorkRequestBuilder<LiveTextScanWorker>()
            .setConstraints(constraints(onlyWhileCharging))
            .setInputData(workDataOf(LiveTextScanWorker.KEY_MANUAL to true))
            .addTag(NOW)
            .build()
        val wm = WorkManager.getInstance(context)
        val running = wm.getWorkInfosForUniqueWork(NOW).get().any { it.state == WorkInfo.State.RUNNING }
        wm.enqueueUniqueWork(NOW, if (running) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE, request)
    }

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
            .setConstraints(constraints(s.liveTextCharging, idle = true))
            .addTag(DAILY)
            .build()
        wm.enqueueUniquePeriodicWork(DAILY, ExistingPeriodicWorkPolicy.UPDATE, daily)
        if (newPhotos) {
            val now = OneTimeWorkRequestBuilder<LiveTextScanWorker>().setConstraints(constraints(s.liveTextCharging)).addTag(CATCH_UP).build()
            wm.enqueueUniqueWork(CATCH_UP, ExistingWorkPolicy.KEEP, now)
        }
    }

    /** Pause: stops a running pass (it keeps its checkpoint) and holds automatic ones until Resume or "Scan now". */
    fun pause(context: Context) {
        LiveTextRuntime.get(context).setPaused(true)
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(NOW)
        wm.cancelUniqueWork(CATCH_UP)
    }

    /** Live Text or its index off, or the index deleted: nothing may run. */
    fun stopAll(context: Context) {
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

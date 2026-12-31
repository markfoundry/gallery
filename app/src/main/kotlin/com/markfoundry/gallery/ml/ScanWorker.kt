package com.markfoundry.gallery.ml

import android.app.PendingIntent
import android.content.Context
import android.os.Build
import com.markfoundry.gallery.ForegroundTypes
import com.markfoundry.gallery.log.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.markfoundry.gallery.AppLaunch
import com.markfoundry.gallery.R
import com.markfoundry.gallery.perf.ForegroundStart
import com.markfoundry.gallery.perf.JobPriority
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.gallery.perf.ScanThreads
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Runs one [Scanner] pass. Background passes wait for the charger, a battery that is not low and an idle
 * phone; "Scan now" waits for nothing but the battery. Both are resumable: each batch of 200 photos is a
 * checkpoint, and a stopped worker (charger unplugged, the system's time limit) picks up where it left off.
 *
 * "Scan now" runs as a foreground service with a progress notification (owner decision 10; the manifest
 * declares its type). Background passes never show a notification. A "Scan now" that is run again, or that starts with no
 * screen showing, is a background pass too ([WorkerPass.manual]).
 */
class ScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        pass()
    } finally {
        logStop(TAG)
    }

    private suspend fun pass(): Result {
        val manual = WorkerPass.manual(inputData.getBoolean(KEY_MANUAL, false), runAttemptCount, Perf.appVisible)
        val runtime = PeopleRuntime.get(applicationContext)
        val job = ScanJob(JOB, if (manual) JobPriority.MANUAL else JobPriority.AUTOMATIC, onlyWhileCharging = runtime.prefs.value.onlyWhileCharging)
        // One heavy scan at a time (Perf.gate). "Scan now" waits a little before it shows its notification: a scan that only
        // waits for another says so in Settings and is tried again soon. An automatic pass that waited too long is retried later.
        val verdict = WorkerPass.run(
            Perf.runner, job,
            goForeground = ::goForeground,
            scan = { run, foreground ->
                withContext(ScanThreads.dispatcher) {
                    val stop = { isStopped || run.shouldYield() }
                    val pacing = run.pacing(stop)
                    // A hot or low phone defers an automatic pass before anything is opened (nothing sleeps inside the job).
                    if (!pacing.mayStart()) {
                        ScanOutcome.STOPPED
                    } else {
                        runtime.scanner(pacing).run(
                            manual = manual,
                            shouldStop = stop,
                            onProgress = { p ->
                                setProgressAsync(workDataOf(KEY_DONE to p.done, KEY_TOTAL to p.total, KEY_MANUAL to p.manual))
                                if (foreground && p.phase == ScanPhase.RUNNING) setForegroundAsync(ScanNotifications.info(applicationContext, id, p))
                            },
                        )
                    }
                }.also { if (it == ScanOutcome.LIBRARY_UNREADABLE) Log.w(TAG, "doWork: the library could not be read, retrying later") }
            },
            retry = WorkerPass::retryPeople,
            periodic = ScanPolicy.UNIQUE_BACKGROUND in tags,
        )
        return when (verdict) {
            WorkerVerdict.RETRY -> Result.retry()
            WorkerVerdict.CATCH_UP -> {
                ScanScheduler.catchUp(applicationContext, runtime.prefs.value.onlyWhileCharging)
                Result.success()
            }
            WorkerVerdict.SUCCESS -> Result.success()
        }
    }

    /** Asked for by WorkManager when it runs this work in the foreground itself. */
    override suspend fun getForegroundInfo(): ForegroundInfo =
        ScanNotifications.info(applicationContext, id, ScanProgress(ScanPhase.RUNNING, manual = true))

    /**
     * Android refuses a foreground start when the job began while the app was in the background (the scan waited
     * for the battery), or when today's foreground time is used up (Android 15). The scan then carries on as plain
     * background work, which the system may stop sooner; the next run resumes from the checkpoint.
     */
    private suspend fun goForeground(): Boolean =
        ForegroundStart.shared.attempt(TAG, "scanning in the background") { setForeground(ScanNotifications.info(applicationContext, id, ScanProgress(ScanPhase.RUNNING, manual = true))) }

    companion object {
        const val KEY_MANUAL = "manual"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val JOB = "People"
        private const val TAG = "PeopleScan"
    }
}

/**
 * One line when this run was stopped (the system, Pause, a newer request), with Android's stop code (-1 before Android 12):
 * without it nothing says why a pass keeps starting again.
 */
internal fun ListenableWorker.logStop(tag: String) {
    if (!isStopped) return
    val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stopReason else -1
    Log.i(tag, "doWork: stopped, code=$code attempt=$runAttemptCount")
}

/** A piece of "Scan now" work as [ScanNowPolicy] reads it. */
internal fun WorkInfo.asScanNow(): ScanNowPolicy.Work = ScanNowPolicy.Work(
    running = state == WorkInfo.State.RUNNING,
    waiting = state == WorkInfo.State.ENQUEUED || state == WorkInfo.State.BLOCKED,
    onlyWhileCharging = constraints.requiresCharging(),
)

/**
 * A quiet progress channel for work the user started: People's scan, and Smart search indexing (`ml/smart`), which
 * share the builder below, WorkManager's one foreground service and its type (`ForegroundTypes.media`).
 */
internal data class NoticeChannel(val id: String, val name: String, val description: String, val notificationId: Int, val icon: Int)

/** The "Scan now" notification: its own quiet channel, counts only, a Pause action, and a tap opens the app. */
internal object ScanNotifications {
    const val CHANNEL_ID = "people_scan"
    const val NOTIFICATION_ID = 4107

    private val PEOPLE = NoticeChannel(CHANNEL_ID, ScanNotices.CHANNEL_NAME, ScanNotices.CHANNEL_DESCRIPTION, NOTIFICATION_ID, R.drawable.ic_stat_people_scan)

    fun info(context: Context, workId: UUID, p: ScanProgress): ForegroundInfo = progress(context, workId, PEOPLE, ScanNotices.of(p))

    /** The foreground notice for [channel]: [n]'s counts with a determinate bar, Pause, and a tap that opens the app. */
    fun progress(context: Context, workId: UUID, channel: NoticeChannel, n: ScanNotice): ForegroundInfo {
        ensureChannel(context, channel)
        val notification = NotificationCompat.Builder(context, channel.id)
            .setSmallIcon(channel.icon)
            .setContentTitle(n.title)
            .setContentText(n.text)
            .setProgress(n.total, n.done, n.indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp(context))
            .addAction(0, ScanNotices.PAUSE, WorkManager.getInstance(context).createCancelPendingIntent(workId))
            .build()
        return ForegroundInfo(channel.notificationId, notification, ForegroundTypes.media())
    }

    private fun ensureChannel(context: Context, spec: NoticeChannel) {
        val channel = NotificationChannelCompat.Builder(spec.id, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(spec.name)
            .setDescription(spec.description)
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
    }

    private fun openApp(context: Context): PendingIntent =
        PendingIntent.getActivity(context, 0, AppLaunch.intent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

/**
 * Whether a scan is running, and whether it was started from "Scan now". [waiting]: a "Scan now" is queued but not
 * running yet (it waits while the battery is low).
 */
data class ScanWorkState(val running: Boolean, val manual: Boolean, val waiting: Boolean = false)

object ScanScheduler {
    fun constraints(c: ScanConstraints): Constraints = Constraints.Builder()
        .setRequiresCharging(c.requiresCharging)
        .setRequiresBatteryNotLow(c.requiresBatteryNotLow)
        .setRequiresDeviceIdle(c.requiresDeviceIdle)
        .build()

    /** The daily background pass (kept, or updated when "Scan only while charging" changes). */
    fun scheduleBackground(context: Context, onlyWhileCharging: Boolean) {
        val request = PeriodicWorkRequestBuilder<ScanWorker>(ScanPolicy.PERIOD_HOURS, TimeUnit.HOURS)
            // No back-off here: WorkManager throws on one for work that needs an idle phone (see ScanPolicy.RETRY_MINUTES).
            .setConstraints(constraints(ScanPolicy.background(onlyWhileCharging)))
            .addTag(ScanPolicy.UNIQUE_BACKGROUND)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(ScanPolicy.UNIQUE_BACKGROUND, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** "Scan now": starts at once (still not on a low battery), in the foreground with a notification. */
    fun scanNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<ScanWorker>()
            .setConstraints(constraints(ScanPolicy.now()))
            .setInputData(workDataOf(ScanWorker.KEY_MANUAL to true))
            .setBackoffCriteria(BackoffPolicy.LINEAR, ScanPolicy.RETRY_MINUTES, TimeUnit.MINUTES)
            .setBackoffForSystemInterruptions()
            .addTag(ScanPolicy.UNIQUE_NOW)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(ScanPolicy.UNIQUE_NOW, ExistingWorkPolicy.KEEP, request)
    }

    /**
     * The daily pass stopped early (a hot phone, another scan, the system's time limit): go on from the checkpoint soon. Not
     * constrained to an idle phone (the daily pass already was), so it can have the short linear back-off.
     */
    fun catchUp(context: Context, onlyWhileCharging: Boolean) {
        val request = OneTimeWorkRequestBuilder<ScanWorker>()
            .setConstraints(constraints(ScanPolicy.background(onlyWhileCharging).copy(requiresDeviceIdle = false)))
            .setInitialDelay(ScanPolicy.RETRY_MINUTES, TimeUnit.MINUTES)
            .setBackoffCriteria(BackoffPolicy.LINEAR, ScanPolicy.RETRY_MINUTES, TimeUnit.MINUTES)
            .setBackoffForSystemInterruptions()
            .addTag(ScanPolicy.UNIQUE_CATCH_UP)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(ScanPolicy.UNIQUE_CATCH_UP, ExistingWorkPolicy.KEEP, request)
    }

    /** "Pause": stops a "Scan now" pass; the background pass still waits for the charger. */
    fun pause(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(ScanPolicy.UNIQUE_NOW)
    }

    /** Delete-all: nothing may scan any more. */
    fun cancelAll(context: Context) {
        Perf.status.clear(ScanWorker.JOB)
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(ScanPolicy.UNIQUE_NOW)
        wm.cancelUniqueWork(ScanPolicy.UNIQUE_CATCH_UP)
        wm.cancelUniqueWork(ScanPolicy.UNIQUE_BACKGROUND)
    }

    fun state(context: Context): Flow<ScanWorkState> = WorkManager.getInstance(context)
        .getWorkInfosFlow(WorkQuery.fromUniqueWorkNames(ScanPolicy.UNIQUE_BACKGROUND, ScanPolicy.UNIQUE_NOW, ScanPolicy.UNIQUE_CATCH_UP))
        .map { infos ->
            val running = infos.filter { it.state == WorkInfo.State.RUNNING }
            val manual = running.any { ScanPolicy.UNIQUE_NOW in it.tags }
            val queuedNow = infos.any { ScanPolicy.UNIQUE_NOW in it.tags && it.state == WorkInfo.State.ENQUEUED }
            ScanWorkState(running = running.isNotEmpty(), manual = manual, waiting = queuedNow && !manual)
        }
}

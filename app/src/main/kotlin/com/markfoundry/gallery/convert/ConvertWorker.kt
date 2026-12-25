package com.markfoundry.gallery.convert

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import com.markfoundry.gallery.log.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.markfoundry.gallery.R
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Runs the journal's run (plan h): in the foreground with a progress notification and a Pause action, one photo at a
 * time. It gets no data of its own; everything is in the journal, so a run stopped by the system, the charger or a
 * crash goes on where it was.
 */
class ConvertWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val engine = ConvertEngine.get(applicationContext)
        val foreground = goForeground()
        val end = withContext(Dispatchers.IO) {
            engine.runWork(shouldStop = { isStopped }) { p ->
                if (foreground) setForegroundAsync(ConvertNotifications.progress(applicationContext, id, p))
            }
        }
        if (!isStopped) ConvertNotifications.finished(applicationContext, end, engine.journal.load())
        Log.i(TAG, "doWork: $end")
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = ConvertNotifications.progress(applicationContext, id, null)

    /** Refused when the run started in the background (it waited for the charger): it goes on as plain background work. */
    private suspend fun goForeground(): Boolean = try {
        setForeground(ConvertNotifications.progress(applicationContext, id, null))
        true
    } catch (e: IllegalStateException) {
        Log.w(TAG, "goForeground: not allowed now, converting in the background", e)
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "goForeground: refused, converting in the background", e)
        false
    }

    private companion object {
        const val TAG = "HeicConvert"
    }
}

/** Whether the run's work is queued (waiting for the charger, say) or running. */
enum class ConvertWorkState { NONE, QUEUED, RUNNING }

object ConvertWork {
    const val UNIQUE = "heic_convert"

    fun enqueue(context: Context, onlyWhileCharging: Boolean) {
        val request = OneTimeWorkRequestBuilder<ConvertWorker>()
            .setConstraints(Constraints.Builder().setRequiresCharging(onlyWhileCharging).setRequiresBatteryNotLow(true).build())
            .addTag(UNIQUE)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE, ExistingWorkPolicy.KEEP, request)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE)
    }

    fun state(context: Context): Flow<ConvertWorkState> = WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(UNIQUE).map { infos ->
        when {
            infos.any { it.state == WorkInfo.State.RUNNING } -> ConvertWorkState.RUNNING
            infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED } -> ConvertWorkState.QUEUED
            else -> ConvertWorkState.NONE
        }
    }
}

/** The run's notifications: progress (quiet, with Pause) and the end (what happened, what is left to do). */
internal object ConvertNotifications {
    const val CHANNEL_ID = "heic_convert"
    /** Its own id: 4108 is Smart search's, and both can run at once (NotificationIdsTest). */
    const val PROGRESS_ID = 4123
    const val DONE_ID = 4109
    const val TITLE = "Saving space: JPG to HEIC"
    const val PAUSE = "Pause"

    fun progress(context: Context, workId: UUID, p: ConvertRun.Progress?): ForegroundInfo {
        ensureChannel(context)
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_heic_convert)
            .setContentTitle(TITLE)
            .setContentText(p?.let { ConvertText.progress(it.done, it.total, it.savedBytes) } ?: "Starting")
            .setProgress(p?.total ?: 0, p?.done ?: 0, p == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp(context))
            .addAction(0, PAUSE, WorkManager.getInstance(context).createCancelPendingIntent(workId))
            .build()
        return ForegroundInfo(PROGRESS_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    /** The run ended, or stopped for lack of space: one line, a tap opens the app. Nothing when notifications are off. */
    fun finished(context: Context, end: ConvertRun.End, run: RunState?) {
        val text = ConvertText.ended(end, run) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureChannel(context)
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_heic_convert)
            .setContentTitle(TITLE)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
            .build()
        NotificationManagerCompat.from(context).notify(DONE_ID, n)
    }

    private fun ensureChannel(context: Context) {
        val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName("JPG to HEIC")
            .setDescription("Progress of Save space: JPG to HEIC, and when it is done")
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
    }

    private fun openApp(context: Context): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        } ?: return null
        return PendingIntent.getActivity(context, 1, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}

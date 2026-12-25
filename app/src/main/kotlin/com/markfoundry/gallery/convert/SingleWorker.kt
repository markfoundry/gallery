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
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.markfoundry.gallery.R
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.takeWhile

/**
 * Keeps the process in the foreground, with a notification that shows the progress and a Cancel action, while a selection is
 * converted or compressed: a run of many photos is the engine's ([SingleEngine]), and a process left in the background can be
 * ended by the system half way. The worker converts nothing itself; it watches the run and stops with it. Cancel from the
 * notification stops the run after the photo it is on.
 */
class SingleRunWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val engine = SingleEngine.get(applicationContext)
        var foreground = goForeground(null)
        try {
            engine.state.takeWhile { it.active }.collect { s ->
                if (foreground) foreground = runCatching { setForeground(SingleNotifications.progress(applicationContext, id, s)) }.isSuccess
            }
        } catch (e: CancellationException) {
            // Stopped from the notification (or by the system): the run ends after its current photo.
            engine.cancel()
            throw e
        }
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = SingleNotifications.progress(applicationContext, id, null)

    /** Refused when the process is in the background by now: the run goes on without the notification. */
    private suspend fun goForeground(state: SingleEngine.State?): Boolean = try {
        setForeground(SingleNotifications.progress(applicationContext, id, state))
        true
    } catch (e: IllegalStateException) {
        Log.w(TAG, "goForeground: not allowed now, the run goes on in the background", e)
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "goForeground: refused, the run goes on in the background", e)
        false
    }

    companion object {
        private const val TAG = "SingleRunWorker"
        const val UNIQUE = "single_run"

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<SingleRunWorker>().addTag(UNIQUE).build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(UNIQUE, ExistingWorkPolicy.KEEP, request)
        }
    }
}

/** The notifications of the single-photo tools: progress while a selection runs, and what a crash left. */
internal object SingleNotifications {
    const val CHANNEL_ID = "single_convert"

    // Named constants so a change of id is one line: NotificationIdsTest (usbbackup's) lists every id once it is merged.
    const val PROGRESS_ID = 4124
    const val DONE_ID = 4125
    const val TITLE = "Convert or compress photos"
    const val CANCEL = "Cancel"

    fun progress(context: Context, workId: UUID, s: SingleEngine.State?): ForegroundInfo {
        ensureChannel(context)
        val total = s?.total ?: 0
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_heic_convert)
            .setContentTitle(TITLE)
            .setContentText(s?.text?.takeIf { it.isNotEmpty() } ?: "Starting")
            .setProgress(total, s?.done ?: 0, total <= 1)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp(context))
            .addAction(0, CANCEL, WorkManager.getInstance(context).createCancelPendingIntent(workId))
            .build()
        return ForegroundInfo(PROGRESS_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    /** A run the app died in the middle of, said at the next start: one line, a tap opens the app. Nothing when notifications are off. */
    fun interrupted(context: Context, text: String) {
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
            .setName("Convert and compress")
            .setDescription("Progress of Convert to HEIC and Compress for several photos, and what an interrupted run left")
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
    }

    private fun openApp(context: Context): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        } ?: return null
        return PendingIntent.getActivity(context, 2, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}

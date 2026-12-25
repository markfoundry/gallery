package com.markfoundry.gallery.ui.drives

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import com.markfoundry.gallery.log.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.markfoundry.gallery.R
import com.markfoundry.gallery.backup.BackupNotice
import com.markfoundry.gallery.backup.BackupThrottle
import com.markfoundry.gallery.data.drive.DriveCopyRequest
import java.io.File
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "Copy to phone" as foreground work with its own progress notification and a Stop action: Android freezes an app that was
 * left a little later, and a copy of a card's videos can take longer than that. What to copy is read from the request
 * [DriveCopyJob.start] wrote; the screens follow the run through [DriveCopyJob], as before. A file being written when
 * the work ends is hidden until complete and removed by the library's own cleanup, so a photo is never half there.
 */
class DriveCopyWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        val dir = app.noBackupFilesDir
        val request = DriveCopyRequests.read(dir)
        if (request == null) {
            Log.w(TAG, "doWork: no request to copy")
            return@withContext Result.success()
        }
        val notifier = DriveCopyNotifier(app, id)
        val foreground = goForeground(notifier)
        val updates = BackupThrottle(UPDATE_EVERY_MS)
        val tally = CopyTally()
        val folder = com.markfoundry.gallery.data.drive.DriveCopy.phoneFolder("Pictures", request.folderName)
        try {
            DriveCopyJob.execute(
                total = request.entries.size,
                onCancelled = { tally.outcome(folder, stopped = true) },
                willRetry = { !cancelledByUser() },
            ) { stopped, progress ->
                DriveCopier.run(
                    app, request.tree, request.folderName, request.entries,
                    stopped = { stopped() || isStopped },
                    progress = { done, total ->
                        progress(done, total)
                        if (foreground && updates.due()) setForegroundAsync(notifier.info(DriveCopyNotices.of(CopyState(done, total))))
                    },
                    tally = tally,
                )
            }
        } catch (e: CancellationException) {
            // Stop on the notification ends the copy for good, and its list of names goes; the system stopping it runs it again from the list.
            DriveCopyRequests.finish(dir, cancelled = true, byUser = cancelledByUser())
            throw e
        }
        DriveCopyRequests.finish(dir, cancelled = false, byUser = false)
        Result.success()
    }

    /** WorkManager calls a job the user cancelled CANCELLED at once; one the system stopped is still running, and is run again. */
    private fun cancelledByUser(): Boolean = try {
        WorkManager.getInstance(applicationContext).getWorkInfoById(id).get()?.state == WorkInfo.State.CANCELLED
    } catch (e: Exception) {
        Log.w(TAG, "cancelledByUser: could not read the work's state, ${e.javaClass.simpleName}")
        false
    }

    /** Asked for by WorkManager when it runs this work in the foreground itself (Android 11). */
    override suspend fun getForegroundInfo(): ForegroundInfo = DriveCopyNotifier(applicationContext, id).info(DriveCopyNotices.of(null))

    /** Android may refuse (the work began in the background, or today's dataSync time is used up): it then runs as plain work. */
    private suspend fun goForeground(notifier: DriveCopyNotifier): Boolean = try {
        setForeground(notifier.info(DriveCopyNotices.of(null)))
        true
    } catch (e: IllegalStateException) {
        Log.w(TAG, "goForeground: not allowed now, copying in the background, ${e.javaClass.simpleName}")
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "goForeground: refused, copying in the background, ${e.javaClass.simpleName}")
        false
    }

    companion object {
        const val UNIQUE = "drive-copy"
        private const val TAG = "DriveCopyWorker"
        private const val UPDATE_EVERY_MS = 1_000L
    }
}

/** The copy's progress notification: its own quiet channel, counts only, a Stop action, and a tap opens the app. */
internal class DriveCopyNotifier(private val context: Context, workId: UUID) {
    private val open: PendingIntent? = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
        launch.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
    private val stop: PendingIntent = WorkManager.getInstance(context).createCancelPendingIntent(workId)

    init {
        val channel = NotificationChannelCompat.Builder(DriveCopyNotices.CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(DriveCopyNotices.CHANNEL_NAME)
            .setDescription(DriveCopyNotices.CHANNEL_DESCRIPTION)
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
    }

    fun info(n: BackupNotice): ForegroundInfo {
        val notification = NotificationCompat.Builder(context, DriveCopyNotices.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_backup)
            .setContentTitle(n.title)
            .setContentText(n.text)
            .setProgress(n.total, n.done, n.indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, DriveCopyNotices.STOP, stop)
            .build()
        return ForegroundInfo(DriveCopyNotices.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
}

/** The one request file, in the app's no-backup folder (it is not part of a restore). Blocking: off the main thread. */
internal object DriveCopyRequests {
    private const val FILE = "drive-copy-request.json"

    private fun file(dir: File) = File(dir, FILE)

    fun write(dir: File, request: DriveCopyRequest) {
        val target = file(dir)
        val temp = File(target.parentFile, "$FILE.tmp")
        temp.writeText(request.toJson())
        if (!temp.renameTo(target)) {
            target.delete()
            check(temp.renameTo(target)) { "could not save the copy request" }
        }
    }

    fun read(dir: File): DriveCopyRequest? = file(dir).takeIf { it.isFile }?.let { DriveCopyRequest.fromJson(runCatching { it.readText() }.getOrNull()) }

    fun clear(dir: File) {
        file(dir).delete()
    }

    /**
     * The copy ended or was stopped: the request goes, except for a copy the system stopped ([cancelled] and not [byUser]),
     * which runs again from it. PRIVACY.md says the file is kept only until the copy is done.
     */
    fun finish(dir: File, cancelled: Boolean, byUser: Boolean) {
        if (!cancelled || byUser) clear(dir)
    }
}

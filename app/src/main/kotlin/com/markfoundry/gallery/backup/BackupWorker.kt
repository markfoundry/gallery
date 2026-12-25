package com.markfoundry.gallery.backup

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.markfoundry.gallery.R
import com.markfoundry.gallery.data.MediaRead
import com.markfoundry.gallery.data.MediaSource
import com.markfoundry.gallery.data.drive.DriveSource
import com.markfoundry.gallery.data.drive.SafGrants
import com.markfoundry.gallery.domain.BackupPlanner
import com.markfoundry.gallery.domain.BackupSelection
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One backup run ([BackupEngine]) as WorkManager work, in the foreground with a progress notification: a run can take
 * hours, and the system stops plain background work long before that. The manifest already declares the dataSync
 * foreground service type, and the run does not need the notification to be allowed: without that permission the
 * service still runs, only its notice is hidden. It stops when the work is cancelled ("Stop", the notification's
 * action) and goes on from the ledger the next time.
 */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        val config = BackupStores.config(app).flow.value
        val tree = config.treeUri ?: return@withContext Result.success()
        if (!SafGrants.canWrite(app, tree)) {
            Log.w(TAG, "doWork: the grant for the destination is gone")
            BackupOutcomes.finished(BackupResult(BackupEnd.NoAccess, 0, 0, 0, 0, 0))
            return@withContext Result.success()
        }
        val items = (MediaSource.read(app) as? MediaRead.Items)?.items
        if (items == null) {
            Log.w(TAG, "doWork: the library could not be read, retrying later")
            return@withContext Result.retry()
        }
        val sources = BackupSelection.sources(items, config.albums, insideFolder = config.folderOnThisPhone)
        val foreground = goForeground()
        val engine = BackupEngine(SafBackupTarget(app, Uri.parse(tree)), BackupStores.ledger(app), MediaStoreReader(app), config.arrangement)
        var lastNotice = 0L
        val result = engine.run(
            sources,
            BackupControl(
                stop = { isStopped },
                progress = { p ->
                    setProgressAsync(workDataOf(KEY_DONE to p.done, KEY_TOTAL to p.total, KEY_BYTES to p.bytesDone, KEY_BYTES_TOTAL to p.bytesTotal))
                    // The notification follows the run, at most twice a second.
                    val now = System.currentTimeMillis()
                    if (foreground && now - lastNotice > NOTICE_EVERY_MS) {
                        lastNotice = now
                        setForegroundAsync(BackupNotifications.info(app, id, BackupNotices.of(p)))
                    }
                },
            ),
        )
        Log.i(TAG, "doWork: ended ${result.end}, copied ${result.copied}, already there ${result.alreadyThere}, failed ${result.failed}, remaining ${result.remaining}")
        BackupOutcomes.finished(result)
        // Stopped by the system (not by Stop): try again from the ledger. Every other ending waits for the user or the drive.
        if (result.end == BackupEnd.Stopped) Result.retry() else Result.success()
    }

    /** Asked for by WorkManager when it runs this work in the foreground itself (Android 11). */
    override suspend fun getForegroundInfo(): ForegroundInfo = BackupNotifications.info(applicationContext, id, BackupNotices.of(null))

    /** Android may refuse (the work began in the background, or today's dataSync time is used up): it then runs as plain work. */
    private suspend fun goForeground(): Boolean = try {
        setForeground(BackupNotifications.info(applicationContext, id, BackupNotices.of(null)))
        true
    } catch (e: IllegalStateException) {
        Log.w(TAG, "goForeground: not allowed now, backing up in the background", e)
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "goForeground: refused, backing up in the background", e)
        false
    }

    companion object {
        const val KEY_AUTO = "auto"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_BYTES = "bytes"
        const val KEY_BYTES_TOTAL = "bytesTotal"
        private const val TAG = "PhotoBackup"
        private const val NOTICE_EVERY_MS = 500L
    }
}

/** A backup's progress notification: its own quiet channel, counts only, a Stop action, and a tap opens the app. */
internal object BackupNotifications {
    fun info(context: Context, workId: UUID, n: BackupNotice): ForegroundInfo {
        ensureChannel(context)
        val notification = NotificationCompat.Builder(context, BackupNotices.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_backup)
            .setContentTitle(n.title)
            .setContentText(n.text)
            .setProgress(n.total, n.done, n.indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp(context))
            .addAction(0, BackupNotices.STOP, WorkManager.getInstance(context).createCancelPendingIntent(workId))
            .build()
        return ForegroundInfo(BackupNotices.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private fun ensureChannel(context: Context) {
        val channel = NotificationChannelCompat.Builder(BackupNotices.CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(BackupNotices.CHANNEL_NAME)
            .setDescription(BackupNotices.CHANNEL_DESCRIPTION)
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
    }

    private fun openApp(context: Context): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        } ?: return null
        return PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}

/** How the last run in this process ended, for the screen: the numbers alone do not say a drive filled up or was pulled. */
data class BackupFinish(val result: BackupResult, val atMs: Long)

object BackupOutcomes {
    private val state = MutableStateFlow<BackupFinish?>(null)
    val last: StateFlow<BackupFinish?> = state.asStateFlow()

    fun finished(result: BackupResult, atMs: Long = System.currentTimeMillis()) {
        state.value = BackupFinish(result, atMs)
    }

    /** The screen showed it; a later visit starts clean. */
    fun consumed() {
        state.value = null
    }
}

/** Whether a run is going, and how far: from the work's own progress values. */
data class BackupWorkState(
    val running: Boolean = false,
    val queued: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
) {
    val active: Boolean get() = running || queued
}

object BackupScheduler {
    const val UNIQUE = "photo-backup-now"

    /** "Back up now", or a run started by opening the app with the drive in ([auto]: not on a low battery). */
    fun start(context: Context, auto: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(auto).build())
            .setInputData(workDataOf(BackupWorker.KEY_AUTO to auto))
            .addTag(UNIQUE)
            .build()
        BackupOutcomes.consumed()
        // A run that is going is left alone: a second press does not start a second one.
        WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE, ExistingWorkPolicy.KEEP, request)
    }

    /** "Stop": what was copied stays, and the next run goes on from there. */
    fun stop(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE)
    }

    fun state(context: Context): Flow<BackupWorkState> = WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(UNIQUE).map { infos ->
        val running = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
        val queued = infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
        val p = running?.progress
        BackupWorkState(
            running = running != null,
            queued = queued && running == null,
            done = p?.getInt(BackupWorker.KEY_DONE, 0) ?: 0,
            total = p?.getInt(BackupWorker.KEY_TOTAL, 0) ?: 0,
            bytesDone = p?.getLong(BackupWorker.KEY_BYTES, 0) ?: 0,
            bytesTotal = p?.getLong(BackupWorker.KEY_BYTES_TOTAL, 0) ?: 0,
        )
    }
}

/** What the app looks at when it comes to the front, if "Back up when I open the app" is on ([BackupAutoRule]). */
object BackupAuto {
    @Volatile private var lastLookMs = 0L
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    fun onAppOpened(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val app = context.applicationContext
        // Everything, even reading the choices, off the main thread: this runs each time the app comes to the front.
        scope.launch {
            val config = BackupStores.config(app).flow.value
            if (!BackupAutoRule.shouldLook(config.autoOnOpen, config.hasDestination, lastLookMs, nowMs)) return@launch
            lastLookMs = nowMs
            val tree = config.treeUri ?: return@launch
            val reachable = DriveSource.isReachable(app, tree)
            val canWrite = SafGrants.canWrite(app, tree)
            if (!reachable || !canWrite) return@launch
            val items = (MediaSource.read(app) as? MediaRead.Items)?.items ?: return@launch
            val records = BackupStores.ledger(app).records(BackupTargetIds.saf(tree))
            val pending = BackupPlanner.plan(BackupSelection.sources(items, config.albums, insideFolder = config.folderOnThisPhone), records).pending.size
            val running = WorkManager.getInstance(app).getWorkInfosForUniqueWork(BackupScheduler.UNIQUE).get().any { it.state == WorkInfo.State.RUNNING }
            if (BackupAutoRule.shouldStart(reachable, canWrite, pending, running)) {
                Log.i("PhotoBackup", "onAppOpened: the drive is here and $pending files are new, starting a backup")
                BackupScheduler.start(app, auto = true)
            }
        }
    }
}

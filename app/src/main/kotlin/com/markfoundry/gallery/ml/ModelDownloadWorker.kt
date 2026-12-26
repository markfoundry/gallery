package com.markfoundry.gallery.ml

import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import com.markfoundry.gallery.log.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.markfoundry.gallery.AppLaunch
import com.markfoundry.gallery.R
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.net.DownloadFailure
import com.markfoundry.gallery.net.DownloadResult
import com.markfoundry.gallery.net.ModelDownloader
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Downloads one catalogue model in the background (WorkManager, so it survives the app being closed and the process dying;
 * a part is resumed with Range). It runs in the foreground with a quiet progress notification when Android allows it (the
 * `dataSync` foreground service type is already in the manifest) and as plain background work when it does not, and it works
 * with notifications denied. It starts only with the user's consent for the model (asked again here, so a switch turned off
 * while the work was queued stops it), only on the network the user allowed, and not on a low battery. Everything it does
 * to the network goes through [ModelRuntime.gateway].
 */
class ModelDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val model = ModelCatalog.byId(inputData.getString(KEY_MODEL).orEmpty()) ?: return Result.failure()
        val runtime = ModelRuntime.get(applicationContext)
        if (!runtime.consent.flow.value.allows(model.consentKey)) {
            runtime.turns.done(model.id)
            return Result.failure(WorkFailure(FailureKind.NO_CONSENT).toData())
        }
        // Models queued together by the setup step go one at a time, smallest first; a model on its own never waits here.
        runtime.turns.await(model.id)
        val foreground = goForeground(model, 0, model.totalBytes)
        var lastPublished = 0L
        val downloader = ModelDownloader(runtime.gateway())
        val result = withContext(Dispatchers.IO) {
            downloader.downloadAll(
                model.consentKey, model.files, runtime.store.dir(model),
                stop = {
                    when {
                        runtime.cancelRequested(model.id) -> ModelDownloader.Stop.CANCEL
                        isStopped -> ModelDownloader.Stop.PAUSE
                        else -> ModelDownloader.Stop.NONE
                    }
                },
            ) { done, total ->
                // Progress goes to WorkManager (so the screens see it after a restart) and the notification, twice a second at most.
                val now = System.currentTimeMillis()
                if (now - lastPublished >= PUBLISH_EVERY_MS || done == total) {
                    lastPublished = now
                    setProgressAsync(workDataOf(KEY_DONE to done, KEY_TOTAL to total))
                    if (foreground) setForegroundAsync(info(model, done, total))
                }
            }
        }
        return when (result) {
            DownloadResult.Done -> {
                runtime.modelsChanged(model)
                runtime.turns.done(model.id)
                Log.i(TAG, "doWork: ${model.id} downloaded and verified")
                Result.success()
            }
            is DownloadResult.Failed -> {
                val f = result.failure
                Log.w(TAG, "doWork: ${model.id} stopped: ${f::class.simpleName}")
                runtime.modelsChanged(model)
                when {
                    f is DownloadFailure.Cancelled -> {
                        runtime.turns.done(model.id)
                        Result.failure()
                    }
                    // Stopped by the system or failed in a way worth another try: the work comes back, and keeps its turn.
                    f is DownloadFailure.Paused -> Result.retry()
                    ModelRetry.decide(f, runAttemptCount) == ModelRetry.Decision.RETRY -> Result.retry()
                    else -> {
                        runtime.turns.done(model.id)
                        Result.failure(WorkFailure.of(f).toData())
                    }
                }
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val model = ModelCatalog.byId(inputData.getString(KEY_MODEL).orEmpty())
        return info(model, 0, model?.totalBytes ?: 0)
    }

    private fun info(model: CatalogModel?, done: Long, total: Long): ForegroundInfo {
        val context = applicationContext
        val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(CHANNEL_NAME)
            .setDescription(CHANNEL_DESCRIPTION)
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_model_download)
            .setContentTitle(ModelNotices.title(model?.title))
            .setContentText(ModelNotices.text(done, total))
            .setProgress(barMax(total), barValue(done, total), total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(PendingIntent.getActivity(context, 0, AppLaunch.intent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            // The system's own cancel: the part is kept, so tapping Download later carries on from there.
            .addAction(0, ModelNotices.PAUSE, WorkManager.getInstance(context).createCancelPendingIntent(id))
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    /** The notification's bar counts in Ints: bytes, or per mille for a total that does not fit. */
    private fun barMax(total: Long): Int = if (total > Int.MAX_VALUE) PER_MILLE else total.toInt().coerceAtLeast(0)

    private fun barValue(done: Long, total: Long): Int = if (total > Int.MAX_VALUE) ((done * PER_MILLE) / total).toInt() else done.toInt().coerceAtLeast(0)

    /** Android may refuse (the work began in the background, or today's dataSync time is used up): it then runs as plain work. */
    private suspend fun goForeground(model: CatalogModel, done: Long, total: Long): Boolean = try {
        setForeground(info(model, done, total))
        true
    } catch (e: IllegalStateException) {
        Log.w(TAG, "goForeground: not allowed now, downloading in the background", e)
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "goForeground: refused, downloading in the background", e)
        false
    }

    companion object {
        const val KEY_MODEL = "model"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val CHANNEL_ID = "model_downloads"
        const val NOTIFICATION_ID = 4121
        const val CHANNEL_NAME = "Model downloads"
        const val CHANNEL_DESCRIPTION = "Progress of a model file download you allowed. Shown only while it runs."
        private const val TAG = "ModelDownload"
        private const val PUBLISH_EVERY_MS = 500L
        private const val PER_MILLE = 1000

        fun uniqueName(modelId: String) = "model-dl-$modelId"
    }
}

/** The words of the download notification. Counts and the model's name only. */
object ModelNotices {
    const val PAUSE = "Pause"

    fun title(modelTitle: String?): String = if (modelTitle == null) "Downloading a model" else "Downloading the ${modelTitle.replaceFirstChar { it.lowercase() }}"

    fun text(done: Long, total: Long): String = if (total <= 0) "Getting ready" else "${SizeFormat.bytes(done)} of ${SizeFormat.bytes(total)}"
}

private fun WorkFailure.toData(): Data = Data.Builder().apply { toMap().forEach { (k, v) -> put(k, v) } }.build()

/** WorkManager's side of the downloads: what to enqueue, with which constraints, and how a model's work reads as [DownloadWork]. */
object ModelDownloadScheduler {
    fun constraints(network: NeededNetwork): Constraints = Constraints.Builder()
        // Mobile data is allowed, roaming is not: a download is never started on a roaming network without the user in the loop.
        .setRequiredNetworkType(if (network == NeededNetwork.WIFI) NetworkType.UNMETERED else NetworkType.NOT_ROAMING)
        .setRequiresBatteryNotLow(true)
        .build()

    /**
     * Queues [model]'s download; one at a time per model. A running one is left alone unless [replaceRunning] (the network
     * it may use changed: see [ModelEnqueue.existing]); the part is kept either way.
     */
    fun enqueue(context: Context, model: CatalogModel, network: NeededNetwork, replaceRunning: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setConstraints(constraints(network))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, ModelRetry.backoffSeconds(1), TimeUnit.SECONDS)
            .setInputData(workDataOf(ModelDownloadWorker.KEY_MODEL to model.id))
            .addTag(TAG)
            .apply { if (network == NeededNetwork.ANY) addTag(MOBILE_TAG) }
            .build()
        val wm = WorkManager.getInstance(context)
        val name = ModelDownloadWorker.uniqueName(model.id)
        val running = wm.getWorkInfosForUniqueWork(name).get().any { it.state == WorkInfo.State.RUNNING }
        val policy = if (ModelEnqueue.existing(running, replaceRunning) == ExistingWork.KEEP) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE
        wm.enqueueUniqueWork(name, policy, request)
    }

    fun cancel(context: Context, model: CatalogModel) {
        WorkManager.getInstance(context).cancelUniqueWork(ModelDownloadWorker.uniqueName(model.id))
    }

    /** True while [model] has queued or running work. */
    fun isActive(context: Context, model: CatalogModel): Boolean = WorkManager.getInstance(context)
        .getWorkInfosForUniqueWork(ModelDownloadWorker.uniqueName(model.id)).get()
        .any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }

    fun work(context: Context, model: CatalogModel): Flow<DownloadWork?> = WorkManager.getInstance(context)
        .getWorkInfosForUniqueWorkFlow(ModelDownloadWorker.uniqueName(model.id))
        .map { infos -> infos.withIndex().maxWithOrNull(compareBy({ rank(it.value.state) }, { it.index }))?.value?.let(::toWork) }

    /** If several entries are around, the one that matters most to the screen wins: running, then queued, then how the last one ended. */
    private fun rank(state: WorkInfo.State): Int = when (state) {
        WorkInfo.State.RUNNING -> 5
        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> 4
        WorkInfo.State.FAILED -> 3
        WorkInfo.State.SUCCEEDED -> 2
        WorkInfo.State.CANCELLED -> 1
    }

    private fun toWork(info: WorkInfo): DownloadWork {
        val phase = when (info.state) {
            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> WorkPhase.QUEUED
            WorkInfo.State.RUNNING -> WorkPhase.RUNNING
            WorkInfo.State.SUCCEEDED -> WorkPhase.SUCCEEDED
            WorkInfo.State.FAILED -> WorkPhase.FAILED
            WorkInfo.State.CANCELLED -> WorkPhase.CANCELLED
        }
        val failure = if (info.state == WorkInfo.State.FAILED) WorkFailure.fromMap(info.outputData.keyValueMap) else null
        return DownloadWork(
            phase = phase,
            done = info.progress.getLong(ModelDownloadWorker.KEY_DONE, 0),
            total = info.progress.getLong(ModelDownloadWorker.KEY_TOTAL, 0),
            attempts = info.runAttemptCount.coerceAtLeast(0).let { if (phase == WorkPhase.QUEUED) it else 0 },
            onMobile = info.tags.contains(MOBILE_TAG),
            failure = failure ?: if (info.state == WorkInfo.State.FAILED) WorkFailure(FailureKind.NETWORK) else null,
        )
    }

    const val TAG = "model-download"
    const val MOBILE_TAG = "model-download-mobile"
}

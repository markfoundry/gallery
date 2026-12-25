package com.markfoundry.gallery.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.Executors
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * Runs the camera details pass ([CameraDetailsPass]) for the process: one pass at a time, on one low-priority thread
 * (reading EXIF never competes with the grid's thumbnail loads), slowed a little between batches. The Stats screen
 * runs it while it is open; [CameraDetailsWorker] runs it while the phone charges.
 */
object CameraDetails {
    private const val PAUSE_MS = 40L

    private val gate = Mutex()
    private val thread = Executors.newSingleThreadExecutor { r ->
        Thread(r, "stats-details").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }.asCoroutineDispatcher()

    @Volatile
    private var store: CameraDetailStore? = null

    private val _progress = MutableStateFlow(CameraDetailsPass.Progress(0, 0))

    /** Where the running (or last) pass is. */
    val progress: StateFlow<CameraDetailsPass.Progress> = _progress.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    fun store(context: Context): CameraDetailStore = store ?: synchronized(this) {
        store ?: SqliteCameraStore(context).also { store = it }
    }

    /**
     * One pass over [items] (the confirmed library). Returns null when a pass is running already: the caller watches
     * [progress] instead. Cancelling the caller stops the pass at the next batch; what was read is kept.
     */
    suspend fun run(context: Context, items: List<MediaItem>): CameraDetailsPass.Outcome? {
        if (!gate.tryLock()) return null
        _running.value = true
        try {
            val pass = CameraDetailsPass(store(context), ExifCameraReader(context.applicationContext))
            return withContext(thread) {
                val job = currentCoroutineContext()[Job]
                pass.run(items, onProgress = { _progress.value = it }, active = { job?.isActive != false }, pause = { delay(PAUSE_MS) })
            }
        } finally {
            _running.value = false
            gate.unlock()
        }
    }

    /** What a pass over [items] would still read; cheap (one read of the store). */
    suspend fun progressOf(context: Context, items: List<MediaItem>): CameraDetailsPass.Progress = withContext(thread) {
        CameraDetailsPass(store(context), ExifCameraReader(context.applicationContext)).progress(items, store(context).load())
    }
}

/** The pass in the background, while the phone charges ([CameraDetailsScheduler]). It goes on where the last one stopped. */
class CameraDetailsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // Read from MediaStore directly: the app may not be open, so there is no view model to ask.
        val items = (MediaSource.read(applicationContext) as? MediaRead.Items)?.items ?: return Result.retry()
        return when (CameraDetails.run(applicationContext, items)) {
            CameraDetailsPass.Outcome.STOPPED -> Result.retry()
            else -> Result.success()
        }
    }
}

object CameraDetailsScheduler {
    const val WORK = "camera-details"

    /** Queues one pass for when the phone is charging and its battery is not low; one already queued or running stays. */
    fun ensure(context: Context) {
        val request = OneTimeWorkRequestBuilder<CameraDetailsWorker>()
            .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).build())
            .addTag(WORK)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request)
    }
}

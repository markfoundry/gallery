package com.markfoundry.gallery.actions

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.markfoundry.gallery.log.Log
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Deletes each kept original an hour after it was made when no screen is there to do it: a cached or frozen process does not count an hour
 * (its timers sleep with the phone), and a kill takes the timer away. WorkManager keeps the job across both. It touches only the backups
 * folder, each photo under its lock, and never a screen; it schedules itself again for the next one that is left.
 */
class OriginalsExpiryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val folder = folderOf(applicationContext)
        runCatching { ExpirySweeper.sweepOnce(folder) }.onFailure { Log.w(TAG, "doWork: sweep failed, ${it.javaClass.simpleName}") }
        // An original that is still due after the sweep (one only the engine can settle) is looked at again later, not at once.
        val due = folder.nextExpiryMs()?.let { it <= System.currentTimeMillis() } == true
        schedule(applicationContext, folder, minDelayMs = if (due) ExpirySweeper.STUCK_RETRY_MS else 0L)
        Result.success()
    }

    companion object {
        private const val TAG = "OriginalsExpiryWorker"
        const val UNIQUE = "originals-expiry"

        private fun folderOf(context: Context) = OriginalBackups(File(context.noBackupFilesDir, OriginalBackups.DIR))

        /** One job for the whole folder, at the hour of the first kept original that is left (nothing when there is none); a newer call replaces it. */
        fun schedule(context: Context, folder: OriginalBackups = folderOf(context), minDelayMs: Long = 0L) {
            val next = folder.nextExpiryMs() ?: return
            val delay = maxOf(minDelayMs, maxOf(0L, next - System.currentTimeMillis()) + ExpirySweeper.GRACE_MS)
            runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    UNIQUE, ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<OriginalsExpiryWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build(),
                )
            }.onFailure { Log.w(TAG, "schedule: could not enqueue, ${it.javaClass.simpleName}") }
        }
    }
}

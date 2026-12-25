package com.markfoundry.gallery.ui.drives

import android.content.Context
import com.markfoundry.gallery.log.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.markfoundry.gallery.data.drive.DriveCopy
import com.markfoundry.gallery.data.drive.DriveCopyRequest
import com.markfoundry.gallery.data.drive.DriveEntry
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the copy job needs from WorkManager, so handing a copy over can be tested without it. */
internal interface CopyQueue {
    /** Work of a copy is queued or going. */
    fun busy(): Boolean

    /** Keeps the request for the worker and queues the work. */
    fun enqueue(request: DriveCopyRequest)
}

/** [CopyQueue] on this phone. Blocking: off the main thread. */
private class WorkQueue(private val app: Context) : CopyQueue {
    override fun busy(): Boolean =
        WorkManager.getInstance(app).getWorkInfosForUniqueWork(DriveCopyWorker.UNIQUE).get().any { !it.state.isFinished }

    override fun enqueue(request: DriveCopyRequest) {
        DriveCopyRequests.write(app.noBackupFilesDir, request)
        WorkManager.getInstance(app).enqueueUniqueWork(
            DriveCopyWorker.UNIQUE, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<DriveCopyWorker>().addTag(DriveCopyWorker.UNIQUE).build(),
        )
    }
}

/** A copy under way: [done] of [total], and whether Cancel was pressed. */
data class CopyState(val done: Int, val total: Int, val stopping: Boolean = false)

/**
 * "Copy to phone" as a job of the app, not of the screen: leaving the folder (or the screen) does not cancel it, and the
 * card and the one-line result are there when the user comes back. Only one runs at a time. The copy itself is foreground
 * work ([DriveCopyWorker]: its own notification with Stop), so Android lets it go on after the app is left; this object
 * is what the screens watch. If the system ends the work, a file that was being written is removed by the library's own
 * cleanup (it is hidden until complete), so a photo is never half there.
 */
object DriveCopyJob {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = MutableStateFlow<CopyState?>(null)
    private val note = MutableStateFlow<String?>(null)

    /** The copy in progress, or null. */
    val state: StateFlow<CopyState?> = running.asStateFlow()

    /** What the last copy came to, until a screen has shown it. */
    val result: StateFlow<String?> = note.asStateFlow()

    /** False when one is going already. */
    fun start(context: Context, tree: String, folderName: String, entries: List<DriveEntry>): Boolean {
        if (!claim(entries.size)) return false
        val queue = WorkQueue(context.applicationContext)
        // The request file and WorkManager's own database are not for the main thread.
        scope.launch { handOver(queue, tree, folderName, entries) }
        return true
    }

    /**
     * Gives the copy to the work queue, after [claim] took the job. A copy that is going already (the system started it
     * again after the app was closed) goes on and shows its own progress: the card this press claimed is left for it, not
     * cleared, and the press is told to try again when it is done.
     */
    internal fun handOver(queue: CopyQueue, tree: String, folderName: String, entries: List<DriveEntry>) {
        try {
            if (queue.busy()) {
                note.value = "A copy is still going. Try again when it is done."
                return
            }
            queue.enqueue(DriveCopyRequest(tree, folderName, entries))
        } catch (e: Exception) {
            Log.w("DriveCopyJob", "handOver: could not hand the copy over, ${e.javaClass.simpleName}")
            running.value = null
            note.value = DriveCopy.summary(0, 0, entries.size, "", false)
        }
    }

    internal fun claim(total: Int): Boolean {
        if (!running.compareAndSet(null, CopyState(0, total))) return false
        note.value = null
        return true
    }

    /**
     * The job itself, apart from what it copies: runs [work], keeps [state] and [result] up to date and frees the job
     * however it ends. [onCancelled] says what had been done when the work was cancelled under it (Stop on the
     * notification), so that is still told; not when the system stopped it and [willRetry] says the work is run again, which
     * would make "Stopped" a lie a few seconds before the copy goes on.
     */
    internal suspend fun execute(
        total: Int,
        onCancelled: () -> CopyOutcome? = { null },
        willRetry: () -> Boolean = { false },
        work: suspend (stopped: () -> Boolean, progress: (Int, Int) -> Unit) -> CopyOutcome,
    ) {
        // Claimed already when a screen started it; not when the system started the work again after the app was closed.
        running.update { it ?: CopyState(0, total) }
        note.value = null
        val outcome = try {
            work({ running.value?.stopping == true }, { done, all -> running.update { (it ?: CopyState(done, all)).copy(done = done, total = all) } })
        } catch (e: CancellationException) {
            running.value = null
            if (!willRetry()) onCancelled()?.let { note.value = DriveCopy.summary(it.copied, it.skipped, it.failed, it.folder, it.stopped) }
            throw e
        } catch (e: Exception) {
            // Nothing here may end the app: a copy that fails says so, once.
            Log.w("DriveCopyJob", "execute: the copy failed, ${e.javaClass.simpleName}")
            CopyOutcome(0, 0, total, "", false)
        }
        running.value = null
        note.value = DriveCopy.summary(outcome.copied, outcome.skipped, outcome.failed, outcome.folder, outcome.stopped)
    }

    fun stop() {
        running.update { it?.copy(stopping = true) }
    }

    /** A screen showed the result. */
    fun resultShown() {
        note.value = null
    }
}

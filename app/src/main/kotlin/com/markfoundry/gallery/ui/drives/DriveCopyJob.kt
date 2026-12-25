package com.markfoundry.gallery.ui.drives

import android.content.Context
import android.util.Log
import com.markfoundry.gallery.data.drive.DriveCopy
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

/** A copy under way: [done] of [total], and whether Cancel was pressed. */
data class CopyState(val done: Int, val total: Int, val stopping: Boolean = false)

/**
 * "Copy to phone" as a job of the app, not of the screen: leaving the folder (or the screen) does not cancel it, and the
 * card and the one-line result are there when the user comes back. Only one runs at a time. It still ends when Android
 * closes the app, and a file that was being written then is removed by the library's own cleanup (it is hidden until
 * complete), so a photo is never half there.
 */
object DriveCopyJob {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val running = MutableStateFlow<CopyState?>(null)
    private val note = MutableStateFlow<String?>(null)

    /** The copy in progress, or null. */
    val state: StateFlow<CopyState?> = running.asStateFlow()

    /** What the last copy came to, until a screen has shown it. */
    val result: StateFlow<String?> = note.asStateFlow()

    /** False when one is going already. */
    fun start(context: Context, tree: String, folderName: String, entries: List<DriveEntry>): Boolean {
        val app = context.applicationContext
        return begin(entries.size) { stopped, progress -> DriveCopier.run(app, tree, folderName, entries, stopped, progress) }
    }

    /** The job itself, apart from what it copies (tests give it a stand-in). */
    internal fun begin(total: Int, work: suspend (stopped: () -> Boolean, progress: (Int, Int) -> Unit) -> CopyOutcome): Boolean {
        if (!running.compareAndSet(null, CopyState(0, total))) return false
        note.value = null
        scope.launch {
            val outcome = try {
                work({ running.value?.stopping == true }, { done, all -> running.update { it?.copy(done = done, total = all) } })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Nothing here may end the app: a copy that fails says so, once.
                Log.w("DriveCopyJob", "begin: the copy failed, ${e.javaClass.simpleName}")
                CopyOutcome(0, 0, total, "", false)
            } finally {
                running.value = null
            }
            note.value = DriveCopy.summary(outcome.copied, outcome.skipped, outcome.failed, outcome.folder, outcome.stopped)
        }
        return true
    }

    fun stop() {
        running.update { it?.copy(stopping = true) }
    }

    /** A screen showed the result. */
    fun resultShown() {
        note.value = null
    }
}

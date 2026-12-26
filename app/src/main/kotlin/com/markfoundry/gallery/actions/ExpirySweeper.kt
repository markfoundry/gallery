package com.markfoundry.gallery.actions

import com.markfoundry.gallery.log.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Deletes each kept original an hour after it was made, also in an app that stays open (the original of a photo holds its location, and
 * the dialog promised an hour). One timer for the whole process: [arm] sleeps until the first kept backup expires, deletes the ones past
 * the hour, and goes on to the next. A photo another write holds is waited for, not skipped (that write may end by putting an expired note
 * back). Holds only the backups folder, never a screen.
 */
internal class ExpirySweeper(
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val graceMs: Long = GRACE_MS,
    private val stuckRetryMs: Long = STUCK_RETRY_MS,
) {
    @Volatile
    private var job: Job? = null

    /** Starts (or restarts) the timer for [folder]; false (nothing started) when it holds no kept backup. */
    @Synchronized
    fun arm(folder: OriginalBackups): Boolean {
        job?.cancel()
        if (folder.nextExpiryMs() == null) return false
        job = scope.launch {
            var stuck = false
            while (true) {
                val next = folder.nextExpiryMs() ?: break
                // A sweep that left the same original due (a file that cannot be deleted, a state only the engine can settle) is tried again
                // later, not every few seconds.
                delay(if (stuck) stuckRetryMs else maxOf(0L, next - now()) + graceMs)
                sweepOnce(folder)
                stuck = folder.nextExpiryMs() == next
            }
        }
        return true
    }

    companion object {
        /** Deletes every kept backup past its hour, each under its photo's lock (waiting for a write that holds it); also the work the job of [OriginalsExpiryWorker] does. */
        suspend fun sweepOnce(folder: OriginalBackups) {
            for (id in folder.ids()) {
                // One photo that cannot be read or deleted does not stop the others, and never takes the process down (the timer runs
                // on a scope no screen owns).
                try {
                    PhotoWriteLocks.withLock(id) { folder.expire(id) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "sweepOnce: could not expire photo $id, ${e.javaClass.simpleName}")
                }
            }
        }

        private const val TAG = "ExpirySweeper"

        /**
         * The work of the job ([OriginalsExpiryWorker]): a sweep whose failures are logged and whose cancel is passed on (a stopped job must not
         * schedule itself again over the app's own schedule). True when an original is still due afterwards, which only the engine can settle.
         */
        suspend fun sweepForJob(folder: OriginalBackups, nowMs: Long = System.currentTimeMillis()): Boolean {
            try {
                sweepOnce(folder)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "sweepForJob: sweep failed, ${e.javaClass.simpleName}")
            }
            return folder.nextExpiryMs()?.let { it <= nowMs } == true
        }

        /**
         * The scope the process-wide timer runs in. No screen owns it, and a failure in it is logged and ends that run only: an exception
         * nobody handles would reach the thread's handler and end the app.
         */
        fun processScope(): CoroutineScope =
            CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.w(TAG, "timer: stopped, ${e.javaClass.simpleName}") })

        /** Past the hour by a little, so the backup is surely old when the sweep reads it. */
        const val GRACE_MS = 5_000L

        /** How long to wait before trying again an original that a sweep could not remove. */
        const val STUCK_RETRY_MS = 10 * 60_000L
    }
}

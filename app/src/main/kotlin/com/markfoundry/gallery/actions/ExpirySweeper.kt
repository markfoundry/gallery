package com.markfoundry.gallery.actions

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
) {
    @Volatile
    private var job: Job? = null

    /** Starts (or restarts) the timer for [folder]; does nothing when it holds no kept backup. */
    fun arm(folder: OriginalBackups) {
        job?.cancel()
        if (folder.nextExpiryMs() == null) return
        job = scope.launch {
            while (true) {
                val next = folder.nextExpiryMs() ?: break
                delay(maxOf(0L, next - now()) + graceMs)
                for (id in folder.ids()) PhotoWriteLocks.withLock(id) { folder.expire(id) }
            }
        }
    }

    companion object {
        /** Past the hour by a little, so the backup is surely old when the sweep reads it. */
        const val GRACE_MS = 5_000L
    }
}

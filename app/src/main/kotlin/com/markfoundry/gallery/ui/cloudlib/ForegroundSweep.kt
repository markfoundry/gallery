package com.markfoundry.gallery.ui.cloudlib

import android.content.Context
import com.markfoundry.gallery.backup.cloud.library.CloudCaches
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The saved copies past their time go when the app comes to the front (docs/CLOUD_BACKUP.md 13.10), not only when its process starts: a process that
 * lives for days would otherwise keep a copy past its day until the next visit of the library. Nothing runs in the background for it. At most one
 * sweep a [EVERY_MS] (a dialog or a turn of the phone brings the app back too), asked off the main thread; the engine's sweep runs on a thread of
 * its own and one at a time ([CloudCaches.sweepNow]).
 */
object ForegroundSweep {
    /** A return to the app this soon after the last sweep sweeps nothing more. */
    const val EVERY_MS = 60_000L

    private val last = AtomicLong(Long.MIN_VALUE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Whether the app coming to the front at [nowMs] (a monotonic clock) sweeps: the first time, then once [EVERY_MS] has passed since the last. */
    fun due(nowMs: Long): Boolean {
        while (true) {
            val before = last.get()
            if (before != Long.MIN_VALUE && nowMs - before < EVERY_MS) return false
            if (last.compareAndSet(before, nowMs)) return true
        }
    }

    /** The app came to the front: the engine's sweep once [due], off the main thread. */
    fun onForeground(context: Context) {
        val app = context.applicationContext
        run(android.os.SystemClock.elapsedRealtime()) { CloudCaches.sweepNow(app) }
    }

    /** [work] on an I/O thread when the app coming to the front at [nowMs] is [due]; returns whether it was asked. */
    fun run(nowMs: Long, work: () -> Unit): Boolean {
        if (!due(nowMs)) return false
        scope.launch { work() }
        return true
    }

    /** Tests: the next [due] is the first again. */
    internal fun reset() = last.set(Long.MIN_VALUE)
}

package com.markfoundry.gallery.ml.cutout

import android.content.Context
import android.os.SystemClock
import com.markfoundry.gallery.perf.LazySession
import com.markfoundry.gallery.perf.Perf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The cut-out model, kept open for [KEEP_MS] after its last use (a [LazySession], docs/EFFICIENCY.md) so a press on a photo and the
 * next one, or the Cut out screen opened after a lift, do not read, check and load the 4.6 MB file again each time. It closes by
 * itself when idle, and at once when memory is short (the app's one registration, made here). One session for the whole process.
 */
object CutoutModelSession {
    /** How long the model stays open after it was last used: the owner's 60 s. */
    const val KEEP_MS = 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile private var app: Context? = null
    private val session = LazySession<OrtMatteModel>(KEEP_MS, SystemClock::elapsedRealtime) { OrtMatteModel.open(requireNotNull(app)) }
    private var release: Job? = null
    private var uses = 0L

    init {
        // Closing takes the session's lock, which a model load holds for a moment, and Android calls this on the main thread: it goes to a worker.
        Perf.onShortage { scope.launch { session.closeIfIdle(0) } }
    }

    /** The model as the engine wants it: every call opens the session if it is closed (a [com.markfoundry.gallery.ml.ModelLoadException] if it cannot) and restarts the idle timer. */
    fun model(context: Context): MatteModel {
        app = context.applicationContext
        return MatteModel { input ->
            try {
                session.use { it.predict(input) }
            } finally {
                scheduleClose()
            }
        }
    }

    val isOpen: Boolean get() = session.isOpen

    fun closeNow() = session.closeNow()

    @Synchronized
    private fun scheduleClose() {
        val use = ++uses
        release?.cancel()
        release = scope.launch {
            delay(KEEP_MS)
            // Only when nothing has used the model since this timer was set.
            synchronized(this@CutoutModelSession) { if (uses == use) session.closeNow() }
        }
    }
}

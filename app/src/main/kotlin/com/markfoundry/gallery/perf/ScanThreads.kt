package com.markfoundry.gallery.perf

import android.os.Process
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher

/**
 * The one thread heavy scans run on, at `THREAD_PRIORITY_BACKGROUND` (nice 10 and the background cpuset, so on a big.LITTLE
 * phone the work lands on the small cores and never competes with the UI thread). Threads a scan creates later (ONNX
 * Runtime's pool is made when its session opens, on this thread) inherit that. One thread because [ScanGate] lets one scan
 * run at a time.
 */
object ScanThreads {
    private const val NAME = "scan-bg"

    /** True on the scan thread: [Perf.gated] must never be called from there (a wait would block the scan that holds the gate). */
    fun isScanThread(): Boolean = Thread.currentThread().name == NAME

    val dispatcher: CoroutineDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }, NAME).apply { isDaemon = true }
    }.asCoroutineDispatcher()
}

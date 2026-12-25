package com.markfoundry.gallery.perf

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Reads how much memory the phone has left (`ActivityManager.MemoryInfo`, `/proc/meminfo` for swap) and remembers the
 * trim signals Android sends, then hands both to [MemoryPolicy]. Things that hold memory (ONNX sessions, buffer pools)
 * register a releaser; a trim of RUNNING_LOW or worse calls them all.
 */
class MemoryGuard(context: Context) {
    private val manager = context.getSystemService(ActivityManager::class.java)
    private val trims = TrimTracker()
    private val releasers = CopyOnWriteArrayList<() -> Unit>()

    /** [release] is called, on whatever thread Android trims on, when memory is short. It must be quick and thread-safe. */
    fun onShortage(release: () -> Unit) {
        releasers += release
    }

    /** From `Application.onTrimMemory`. */
    fun onTrim(level: Int) {
        trims.onTrim(level, SystemClock.elapsedRealtime())
        if (MemoryPolicy.rank(level) >= 2) release()
    }

    /** Lets go of everything registered ([onShortage]). */
    fun release() {
        for (r in releasers) {
            try {
                r()
            } catch (e: Exception) {
                Log.w(TAG, "release: a releaser failed", e)
            }
        }
    }

    fun pressure(): MemoryPressure {
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        val proc = try {
            MemoryPolicy.parseMeminfo(File("/proc/meminfo").readText())
        } catch (_: Exception) {
            null
        }
        val sample = MemorySample(
            totalBytes = info.totalMem, availBytes = proc?.availBytes ?: info.availMem, thresholdBytes = info.threshold,
            lowMemory = info.lowMemory, swapTotalBytes = proc?.swapTotalBytes ?: 0L, swapFreeBytes = proc?.swapFreeBytes ?: 0L,
        )
        return MemoryPolicy.pressure(sample, trims.level(SystemClock.elapsedRealtime()))
    }

    private companion object {
        const val TAG = "MemoryGuard"
    }
}

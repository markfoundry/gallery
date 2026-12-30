package com.markfoundry.gallery.perf

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import com.markfoundry.gallery.log.Log
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Reads how much memory the phone has left (`ActivityManager.MemoryInfo`, `/proc/meminfo` for swap) and remembers the
 * RUNNING_* trim signals older Android sends, then hands both to the [MemoryJudges] (one [MemoryJudge] per [MemoryRule], hysteresis included). Things that hold
 * memory (ONNX sessions, buffer pools) register a releaser; a RUNNING_LOW or worse trim, or the app leaving the screen
 * (UI_HIDDEN and up, the only trims Android 14 and later send), calls them all.
 */
class MemoryGuard(context: Context) {
    private val manager = context.getSystemService(ActivityManager::class.java)
    private val trims = TrimTracker()
    private val judges = MemoryJudges()
    private val releasers = CopyOnWriteArrayList<() -> Unit>()

    /** The last reading [read] took, for the log line of a pause for memory ([MemoryPolicy.describe]); null before the first. */
    @Volatile
    var lastSample: MemorySample? = null
        private set

    /** The trim level that reading was judged with (0: none), for the same line. */
    @Volatile
    var lastTrim: Int = 0
        private set

    /** [release] is called, on whatever thread Android trims on, when memory is short. It must be quick and thread-safe. */
    fun onShortage(release: () -> Unit) {
        releasers += release
    }

    /** From `Application.onTrimMemory`. */
    fun onTrim(level: Int) {
        trims.onTrim(level, SystemClock.elapsedRealtime())
        if (MemoryPolicy.rank(level) >= 2 || MemoryPolicy.isLifecycleTrim(level)) release()
    }

    /** The user is back in the app: a trim from before says nothing about now. */
    fun resetTrims() = trims.reset()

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

    /** What a failed [read] counts as: nothing short, and the narrowing the uploads had kept ([MemoryJudges.unreadable]). */
    fun unreadable(): MemoryReading = judges.unreadable()

    /** The phone's memory now, judged for scans and for uploads from the same reading. */
    fun read(): MemoryReading {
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
        lastSample = sample
        val trim = trims.level(SystemClock.elapsedRealtime())
        lastTrim = trim
        // Without /proc/meminfo the swap of the sample is 0 because it is unknown, not because it is empty.
        return judges.judge(sample, trim, swapKnown = proc != null)
    }

    private companion object {
        const val TAG = "MemoryGuard"
    }
}

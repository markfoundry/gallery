package com.markfoundry.gallery.actions

import com.markfoundry.gallery.log.Log
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The working files of a save that the process ended under. An edit save, "Copy to folder", "Remove location" and a date
 * write each keep one in the cache folder and delete it in a `finally`, which never runs when Android kills the app: a killed
 * save of a large photo left hundreds of MB there, a killed copy of a video the whole video, until the system trimmed the
 * cache. They go here, once per start of the process, a little after it and off the main thread.
 *
 * Only by the owners' own names ([PREFIXES]: each is followed by a number made at run time), and only when nothing wrote to
 * the file for [MAX_AGE_MS]: a save that is running writes to its file, so it is never touched.
 */
object TempSweep {
    /** The names the owners give their working files (`TempSweepTest` reads the sources for them). */
    val PREFIXES = listOf("edit-save-", "copy-", "location-", "date-write-")

    const val MAX_AGE_MS = 24 * 60 * 60 * 1000L

    /** After the start of the process: the first screen is drawn long before, and a worker that started it is under way. */
    private const val START_DELAY_MS = 20_000L
    private const val TAG = "TempSweep"

    /** From the app's start. [cacheDir] is asked on the I/O thread (the first ask may create the folder). */
    fun afterStart(cacheDir: () -> File) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            delay(START_DELAY_MS)
            val removed = sweep(cacheDir(), System.currentTimeMillis())
            if (removed > 0) Log.i(TAG, "afterStart: removed $removed working files an ended process left")
        }
    }

    /** Deletes the working files in [dir] that are old at [nowMs]; how many went. Never throws: what cannot be read or deleted stays. */
    fun sweep(dir: File, nowMs: Long): Int = try {
        dir.listFiles().orEmpty().count { f -> PREFIXES.any { f.name.startsWith(it) } && old(f, nowMs) && f.deleteRecursively() }
    } catch (_: Exception) {
        0
    }

    /** Old: the newest write to [file], or to anything in it, is [MAX_AGE_MS] back. A time that cannot be read (0) or lies ahead is not old; a file that is gone is not old either. */
    internal fun old(file: File, nowMs: Long): Boolean {
        val written = file.walkTopDown().map { it.lastModified() }.toList()
        if (written.isEmpty()) return false
        return written.min() > 0 && written.max() <= nowMs - MAX_AGE_MS
    }
}

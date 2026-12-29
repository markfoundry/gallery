package com.markfoundry.gallery.log

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Process
import java.io.File

/**
 * The app's log file ([LogFileWriter]) and the few things that tie it to Android: where it lives, the switch, a flush when a
 * screen is left and a last flush when an uncaught exception is about to end the process. [Log] is the only caller of [append];
 * until [install] has run (a plain unit test) every call does nothing.
 *
 * The files are in the app's own folder on shared storage, `Android/data/<package>/files/logs`, so a computer can read them over
 * USB or `adb pull` with no permission; other apps cannot. When that folder is not there they are in `files/logs`. Android's backup
 * leaves both out, and uninstalling the app removes them.
 */
object LogFile {
    const val DIRECTORY = "logs"
    private const val TAG = "LogFile"

    @Volatile private var writer: LogFileWriter? = null

    /** What the settings screen last said; null until it did, and the saved choice is used. */
    @Volatile private var pushed: Boolean? = null

    /**
     * Starts the writer. [saved] is the saved "Keep a log file" choice, asked on the writer thread the first time a line is
     * written (it reads a file), never here on the main thread.
     */
    fun install(app: Application, saved: () -> Boolean) {
        if (writer != null) return
        val choice = lazy { runCatching(saved).getOrDefault(true) }
        writer = LogFileWriter(
            directory = { folder(app) },
            enabled = { pushed ?: choice.value },
            onFailure = Log::fileOff,
            pid = Process.myPid(),
            existing = { candidates(app) },
        )
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            // The app leaves the screen: what is written so far reaches the disk before Android may end the process.
            override fun onActivityPaused(activity: Activity) = flushAsync()
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        hookCrashes()
    }

    /** Puts the log in front of the process's uncaught-exception handler: whichever handler was there goes on being the one that ends the process. */
    internal fun hookCrashes() {
        Thread.setDefaultUncaughtExceptionHandler(CrashHook(Thread.getDefaultUncaughtExceptionHandler(), ::noteCrash, { flush(CRASH_FLUSH_MS) }))
    }

    /** The "Keep a log file" switch changed (from the settings screen). Off: nothing more is written and nothing is removed. */
    fun setEnabled(on: Boolean) {
        pushed = on
    }

    /** One line, as logcat gets it. Never blocks, never throws. */
    internal fun append(level: Char, tag: String, message: String) {
        writer?.append(level, tag, message)
    }

    fun flushAsync() {
        writer?.flushAsync()
    }

    fun flush(timeoutMs: Long): Boolean = writer?.flush(timeoutMs) ?: false

    /** Deletes both files. Blocking for a moment: off the main thread. */
    fun clear(): Boolean = writer?.clear(WAIT_MS) ?: false

    /** Copies the whole log, oldest line first, into [target]. Blocking for a moment: off the main thread. */
    fun exportTo(target: File): Boolean = writer?.exportTo(target, WAIT_MS) ?: false

    /** For tests: the writer in use, or none. */
    internal fun attach(w: LogFileWriter?) {
        writer = w
    }

    /** The folder of the log: the app's own folder on shared storage, else `files/logs`. Makes the folder: off the main thread. */
    fun folder(context: Context): File? {
        val shared = context.getExternalFilesDir(DIRECTORY)
        if (shared != null && (shared.isDirectory || shared.mkdirs()) && shared.canWrite()) return shared
        return File(context.filesDir, DIRECTORY)
    }

    /** Both places the log can be in, made or not: Clear empties both, since the other may hold files from a run that could not use this one. */
    private fun candidates(context: Context): List<File> =
        listOfNotNull(context.getExternalFilesDir(null)?.let { File(it, DIRECTORY) }, File(context.filesDir, DIRECTORY))

    private fun noteCrash(error: Throwable) {
        Log.e(TAG, "uncaught: the app is about to stop", error)
    }

    /** The most a crash waits for the log to reach the disk. */
    internal const val CRASH_FLUSH_MS = 500L
    private const val WAIT_MS = 3_000L
}

/**
 * The process's default uncaught-exception handler, with the log in front: writes that the app is about to stop, flushes (a
 * bounded wait), and then **always** hands the exception on to the handler that was there before, which is what ends the process.
 */
internal class CrashHook(
    private val previous: Thread.UncaughtExceptionHandler?,
    private val note: (Throwable) -> Unit,
    private val flush: () -> Unit,
) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(thread: Thread, error: Throwable) {
        try {
            note(error)
            flush()
        } catch (_: Throwable) {
            // Whatever went wrong while writing, the exception below is the one that counts.
        }
        previous?.uncaughtException(thread, error)
    }
}

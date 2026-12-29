package com.markfoundry.gallery.log

/**
 * The app's one door to logcat (a guard test fails on any other `android.util.Log` import). Same calls as the platform's, with
 * three differences that matter for a release build:
 * - `v` and `d` log only in a debuggable build ([debuggable] is set once from `GalleryApp`; until then they stay silent).
 * - A Throwable is never printed with its message in a release build: platform messages carry file names, paths and content
 *   addresses ("/storage/emulated/0/DCIM/IMG_1.jpg: open failed"). What is logged is the class, the first frames and the
 *   causes' classes: where it happened, not what it touched. A debuggable build prints the whole thing.
 * - The messages of the app itself name ids and counts, never a file name, path, address, tag, person or text read from a photo
 *   (`LogHygieneTest` scans for it).
 *
 * Every line that goes to logcat also goes, as the same text, to the log file ([LogFile]): logcat is a small ring buffer that a long
 * backup wraps and a restart empties, and the file is what can be read later. `v` and `d` follow the same rule for both.
 */
object Log {
    /** True in a debuggable build: debug and verbose lines are written and throwables are printed whole. */
    @Volatile
    var debuggable: Boolean = false

    fun v(tag: String, message: String): Int {
        if (!debuggable) return 0
        LogFile.append('V', tag, message)
        return android.util.Log.v(tag, message)
    }

    fun d(tag: String, message: String): Int {
        if (!debuggable) return 0
        LogFile.append('D', tag, message)
        return android.util.Log.d(tag, message)
    }

    fun i(tag: String, message: String): Int {
        LogFile.append('I', tag, message)
        return android.util.Log.i(tag, message)
    }

    fun w(tag: String, message: String, error: Throwable? = null): Int = when {
        error == null -> {
            LogFile.append('W', tag, message)
            android.util.Log.w(tag, message)
        }
        debuggable -> {
            LogFile.append('W', tag, withTrace(message, error))
            android.util.Log.w(tag, message, error)
        }
        else -> {
            val text = "$message [${describe(error)}]"
            LogFile.append('W', tag, text)
            android.util.Log.w(tag, text)
        }
    }

    fun e(tag: String, message: String, error: Throwable? = null): Int = when {
        error == null -> {
            LogFile.append('E', tag, message)
            android.util.Log.e(tag, message)
        }
        debuggable -> {
            LogFile.append('E', tag, withTrace(message, error))
            android.util.Log.e(tag, message, error)
        }
        else -> {
            val text = "$message [${describe(error)}]"
            LogFile.append('E', tag, text)
            android.util.Log.e(tag, text)
        }
    }

    /** The log file was turned off after a failure: said once, to logcat only (the file cannot carry it). */
    internal fun fileOff(): Int = android.util.Log.w("LogFile", "write: the log file is turned off until the app starts again")

    /**
     * What a debuggable build writes for a throwable, as logcat prints it: each throwable with its message and its first [TRACE_FRAMES] frames, then
     * its causes. The file turns the line breaks into " | ".
     */
    private fun withTrace(message: String, error: Throwable): String = buildString {
        append(message)
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < CAUSES) {
            append(if (depth == 0) "\n" else "\nCaused by: ").append(current.toString())
            current.stackTrace.take(TRACE_FRAMES).forEach { append("\n\tat ").append(it) }
            current = current.cause.takeIf { it !== current }
            depth++
        }
    }

    /** The class of [error], where it was thrown (the first [FRAMES] frames) and the classes of its causes; never a message. */
    fun describe(error: Throwable): String = buildString {
        append(error.javaClass.name)
        val frames = error.stackTrace.take(FRAMES)
        if (frames.isNotEmpty()) append(" at ").append(frames.joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" })
        var cause = error.cause
        var depth = 0
        while (cause != null && depth < CAUSES) {
            append(", caused by ").append(cause.javaClass.name)
            cause = cause.cause.takeIf { it !== cause }
            depth++
        }
    }

    private const val FRAMES = 3
    private const val TRACE_FRAMES = 12
    private const val CAUSES = 3
}

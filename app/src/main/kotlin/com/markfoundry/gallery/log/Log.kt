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
 */
object Log {
    /** True in a debuggable build: debug and verbose lines are written and throwables are printed whole. */
    @Volatile
    var debuggable: Boolean = false

    fun v(tag: String, message: String): Int = if (debuggable) android.util.Log.v(tag, message) else 0

    fun d(tag: String, message: String): Int = if (debuggable) android.util.Log.d(tag, message) else 0

    fun i(tag: String, message: String): Int = android.util.Log.i(tag, message)

    fun w(tag: String, message: String, error: Throwable? = null): Int = when {
        error == null -> android.util.Log.w(tag, message)
        debuggable -> android.util.Log.w(tag, message, error)
        else -> android.util.Log.w(tag, "$message [${describe(error)}]")
    }

    fun e(tag: String, message: String, error: Throwable? = null): Int = when {
        error == null -> android.util.Log.e(tag, message)
        debuggable -> android.util.Log.e(tag, message, error)
        else -> android.util.Log.e(tag, "$message [${describe(error)}]")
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
    private const val CAUSES = 3
}

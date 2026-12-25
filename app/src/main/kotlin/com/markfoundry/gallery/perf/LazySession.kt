package com.markfoundry.gallery.perf

/**
 * One expensive thing (an ONNX session: tens to hundreds of MB) opened on first use, kept while it is used, and closed
 * once it has been idle for [idleMs] or when memory is short. The next use opens it again. A session in use is never
 * closed under the caller: a close asked for meanwhile happens when the caller is done. A session opened less than
 * [minOpenMs] ago is not closed by [closeIfIdle] (a phone hovering at its memory line would otherwise close and reopen a
 * 100 MB model every few seconds); [closeNow] is for the end of a pass and always works. Thread-safe.
 */
class LazySession<T : AutoCloseable>(
    private val idleMs: Long,
    private val now: () -> Long,
    private val minOpenMs: Long = 0L,
    private val open: () -> T,
) {
    private var session: T? = null
    private var busy = 0
    private var lastUsed = 0L
    private var openedAt = 0L
    private var closeWhenFree = false

    val isOpen: Boolean @Synchronized get() = session != null

    @Synchronized
    private fun acquire(): T {
        val s = session ?: open().also {
            session = it
            openedAt = now()
        }
        busy++
        closeWhenFree = false
        return s
    }

    @Synchronized
    private fun release() {
        busy--
        lastUsed = now()
        if (busy == 0 && closeWhenFree) closeUnlocked()
    }

    /** Runs [block] with the session, opening it if needed. */
    fun <R> use(block: (T) -> R): R {
        val s = acquire()
        try {
            return block(s)
        } finally {
            release()
        }
    }

    /** Closes it when it has been idle at least [minIdleMs] (0 = a memory emergency: now, or as soon as it is free). */
    @Synchronized
    fun closeIfIdle(minIdleMs: Long = idleMs): Boolean {
        if (session == null) return false
        if (now() - openedAt < minOpenMs) return false
        if (busy > 0) {
            if (minIdleMs <= 0) closeWhenFree = true
            return false
        }
        if (now() - lastUsed < minIdleMs) return false
        closeUnlocked()
        return true
    }

    /** Closes it now, or the moment its current use ends. */
    @Synchronized
    fun closeNow() {
        if (session == null) return
        if (busy > 0) closeWhenFree = true else closeUnlocked()
    }

    private fun closeUnlocked() {
        val s = session ?: return
        session = null
        closeWhenFree = false
        try {
            s.close()
        } catch (_: Exception) {
            // Nothing useful to do when closing fails: the session is gone either way.
        }
    }
}

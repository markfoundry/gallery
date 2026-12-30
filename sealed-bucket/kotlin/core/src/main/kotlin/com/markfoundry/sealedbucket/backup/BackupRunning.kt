package com.markfoundry.sealedbucket.backup

/**
 * Whether a backup run is still inside its work. WorkManager calls a cancelled job CANCELLED at once, but the run goes on
 * until its next chunk sees the stop; anything that must not happen under a run (giving up the destination's permission)
 * waits here for it to have left.
 */
class BackupRunning {
    private val lock = Object()
    private var inside = 0

    fun enter() {
        synchronized(lock) { inside++ }
    }

    /**
     * Enters only when no run is inside: the one check that cannot race with a second piece of work starting (a press of
     * "Back up now" and an automatic start are two). False means one is going, and the caller ends at once.
     */
    fun tryEnter(): Boolean = synchronized(lock) {
        if (inside > 0) return false
        inside++
        true
    }

    fun exit() {
        synchronized(lock) {
            inside--
            lock.notifyAll()
        }
    }

    /** True once no run is inside; false when [timeoutMs] passes first. Blocking. */
    fun awaitIdle(timeoutMs: Long): Boolean {
        val end = System.nanoTime() + timeoutMs * 1_000_000L
        synchronized(lock) {
            while (inside > 0) {
                val left = (end - System.nanoTime()) / 1_000_000L
                if (left <= 0) return false
                lock.wait(left)
            }
            return true
        }
    }

    companion object {
        /** The process's one: the worker enters it for the length of a run. */
        val global = BackupRunning()
    }
}

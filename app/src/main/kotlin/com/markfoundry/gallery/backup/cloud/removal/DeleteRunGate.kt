package com.markfoundry.gallery.backup.cloud.removal

/**
 * Keeps the work that applies deletes, and a request from a screen, away from a destination that is being forgotten (Stop using, a new
 * destination): everything that opens the saved requests goes in through [enter], and a forget takes [hold] first. A run that is inside
 * when the hold is taken is told to stop and waited for, and nothing goes in until [release]. Without it a run in flight would go on
 * writing to the cloud that was just stopped, and would make its files on this phone again after they were deleted.
 */
internal class DeleteRunGate {
    private val lock = Object()
    private var inside = 0
    private var holds = 0

    /** Goes in, unless a forget holds the gate. Call [exit] after a true. */
    fun enter(): Boolean = synchronized(lock) {
        if (holds > 0) return false
        inside++
        true
    }

    fun exit() {
        synchronized(lock) {
            inside--
            lock.notifyAll()
        }
    }

    /** A forget holds the gate: a run that is inside ends at its next step. */
    val closing: Boolean get() = synchronized(lock) { holds > 0 }

    /**
     * From here on nothing goes in. [stop] tells what is inside to end (the work is cancelled); then it is waited for. True once nothing is
     * inside, false when [waitMs] passed first. Always followed by [release], whatever the answer. Blocking.
     */
    fun hold(waitMs: Long, stop: () -> Unit): Boolean {
        synchronized(lock) { holds++ }
        stop()
        val end = System.nanoTime() + waitMs * 1_000_000L
        synchronized(lock) {
            while (inside > 0) {
                val left = (end - System.nanoTime()) / 1_000_000L
                if (left <= 0) return false
                lock.wait(left)
            }
            return true
        }
    }

    fun release() {
        synchronized(lock) { if (holds > 0) holds-- }
    }

    /** [block] inside the gate, or [refused] when a forget holds it. */
    inline fun <T> within(refused: () -> T, block: () -> T): T {
        if (!enter()) return refused()
        try {
            return block()
        } finally {
            exit()
        }
    }
}

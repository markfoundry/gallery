package com.markfoundry.gallery.actions

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The answer of the one system dialog this app has up (the write permission dialog), for the whole process: a screen that is recreated
 * while Android is asking (language, font size, density) has a new [MediaActions], and the system's answer arrives there, so the wait the old
 * one started must be completed from any of them. A write waiting for it holds the photo's lock ([PhotoWriteLocks]); an answer that never
 * comes is given up after [timeoutMs] (null: "could not ask"), and a wait whose caller is cancelled is closed, so that lock is always released
 * and a later answer is told apart from one somebody waits for ([answer]).
 */
internal class DialogAnswer(private val timeoutMs: Long = TIMEOUT_MS) {
    private var waiting: CompletableDeferred<Boolean>? = null
    private var other = false
    private var ended = Ended.NONE

    private enum class Ended { NONE, TIMED_OUT, GONE }

    /** What became of an answer the system gave. */
    enum class Delivered {
        /** A write was waiting for it, and has it. */
        TO_WAITER,

        /** It belongs to a dialog that is not a write dialog (Trash, Restore, Favorites): nothing waits for it. */
        NOT_A_WRITE,

        /** The write that asked had given up after the time ([TIMEOUT_MS]). */
        TOO_LATE,

        /** Nobody was waiting: the screen was closed or recreated, or the process restarted, while Android was asking. */
        NOBODY,
    }

    /** A wait is open: the dialog this app showed has not been answered. */
    val isWaiting: Boolean @Synchronized get() = waiting != null

    /** A write dialog is about to be shown. A wait still open for an earlier one is answered "no" (a newer dialog replaces it). */
    @Synchronized
    fun open(): CompletableDeferred<Boolean> = CompletableDeferred<Boolean>().also {
        waiting?.complete(false)
        waiting = it
        ended = Ended.NONE
        // A write dialog opening means the app is in front: a Trash or Restore dialog whose launcher is gone will never answer, and its mark
        // must not take this dialog's answer.
        other = false
    }

    /** A dialog that is not a write dialog is about to be shown: the next answer is its own, not a write's. */
    @Synchronized
    fun openedOther() {
        other = true
    }

    /** The dialog of [wait] was not shown. */
    @Synchronized
    fun close(wait: CompletableDeferred<Boolean>) {
        if (waiting === wait) waiting = null
    }

    /** The system's answer, from whichever [MediaActions] got it. */
    @Synchronized
    fun answer(allowed: Boolean): Delivered {
        if (other) {
            other = false
            return Delivered.NOT_A_WRITE
        }
        val wait = waiting
        waiting = null
        if (wait == null) return if (ended == Ended.TIMED_OUT) Delivered.TOO_LATE else Delivered.NOBODY
        wait.complete(allowed)
        return Delivered.TO_WAITER
    }

    /**
     * [wait]'s answer; null when none came within the time. Whatever ends the wait (an answer, the time, the caller being cancelled) closes it,
     * so a dead wait never swallows a later answer.
     */
    suspend fun await(wait: CompletableDeferred<Boolean>): Boolean? {
        var done = false
        try {
            val r = withTimeoutOrNull(timeoutMs) { wait.await() }
            done = true
            if (r == null) end(wait, Ended.TIMED_OUT)
            return r
        } finally {
            if (!done) end(wait, Ended.GONE)
            close(wait)
        }
    }

    @Synchronized
    private fun end(wait: CompletableDeferred<Boolean>, why: Ended) {
        if (waiting === wait) ended = why
    }

    companion object {
        /** A person may take a while with a system dialog; this is only the end of a wait nobody will answer. */
        const val TIMEOUT_MS = 10 * 60_000L
    }
}

package com.markfoundry.gallery.actions

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The answer of the one system dialog this app has up (the write permission dialog), for the whole process: a screen that is recreated
 * while Android is asking (language, font size, density) has a new [MediaActions], and the system's answer arrives there, so the wait the old
 * one started must be completed from any of them. A write waiting for it holds the photo's lock ([PhotoWriteLocks]); an answer that never
 * comes is given up after [timeoutMs] (null: "could not ask"), and a wait whose caller is cancelled is closed, so that lock is always released
 * and a later answer is told apart from one somebody waits for ([answer]).
 *
 * Android gives an answer no id of its own, so the app keeps one launcher per kind of dialog ([Kind]) and the answer says which one it came back
 * through. A Trash, Restore, Favorites or Delete dialog that is still open when a write dialog opens (or that never answers) can therefore
 * never hand its answer to the write: it is [Delivered.NOT_A_WRITE] whenever it arrives. Two write dialogs share one launcher, so a late answer
 * of a write dialog that was replaced cannot be told from its successor's (the newer dialog's wait ends the older one with "no" first).
 */
internal class DialogAnswer(private val timeoutMs: Long = TIMEOUT_MS) {
    private var waiting: CompletableDeferred<Boolean>? = null
    private var ended = Ended.NONE

    private enum class Ended { NONE, TIMED_OUT, GONE }

    /** The launcher an answer came back through: the app's write dialog ([MediaActions.askWrite]), or any other system dialog it shows (Trash, Restore, Favorites, Delete). */
    enum class Kind { WRITE, OTHER }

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
    }

    /**
     * Shows a write dialog with [launch] on [main] and waits for its answer: true when allowed, false when not, null when it could not be shown. The
     * wait opens only after a launch that worked, in the same step on the main thread (an answer comes back on the main thread, so none can come in
     * between); [shown] runs there too. A launch that fails leaves the wait of an earlier write dialog that is still up as it was, so its Allow still
     * reaches the write that asked instead of being told "Nothing changed".
     */
    suspend fun ask(main: CoroutineDispatcher, launch: () -> Unit, shown: () -> Unit = {}): Boolean? {
        val wait = withContext(main) {
            if (runCatching(launch).isFailure) null else open().also { shown() }
        } ?: return null
        return await(wait)
    }

    /** The dialog of [wait] was not shown. */
    @Synchronized
    fun close(wait: CompletableDeferred<Boolean>) {
        if (waiting === wait) waiting = null
    }

    /** The system's answer, from whichever [MediaActions] got it, through the launcher of [kind]: always given, so no answer is taken for a write's by default. */
    @Synchronized
    fun answer(allowed: Boolean, kind: Kind): Delivered {
        if (kind == Kind.OTHER) return Delivered.NOT_A_WRITE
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

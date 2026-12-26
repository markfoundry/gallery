package com.markfoundry.gallery.actions

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The answer of the one system dialog this app has up (the write permission dialog), for the whole process: a screen that is recreated
 * while Android is asking (language, font size, density) has a new [MediaActions], and the system's answer arrives there, so the wait the old
 * one started must be completed from any of them. A write waiting for it holds the photo's lock ([PhotoWriteLocks]); an answer that never
 * comes is given up after [timeoutMs] (null: "could not ask"), so that lock is always released.
 */
internal class DialogAnswer(private val timeoutMs: Long = TIMEOUT_MS) {
    private var waiting: CompletableDeferred<Boolean>? = null

    /** A wait is open: the dialog this app showed has not been answered. */
    val isWaiting: Boolean @Synchronized get() = waiting != null

    /** A dialog is about to be shown. A wait still open for an earlier one is answered "no" (a newer dialog replaces it). */
    @Synchronized
    fun open(): CompletableDeferred<Boolean> = CompletableDeferred<Boolean>().also {
        waiting?.complete(false)
        waiting = it
    }

    /** The dialog of [wait] was not shown, or nobody waits for it any more. */
    @Synchronized
    fun close(wait: CompletableDeferred<Boolean>) {
        if (waiting === wait) waiting = null
    }

    /** The system's answer, from whichever [MediaActions] got it. False when nobody was waiting (the answer was lost: the process restarted). */
    @Synchronized
    fun answer(allowed: Boolean): Boolean {
        val wait = waiting
        waiting = null
        wait?.complete(allowed)
        return wait != null
    }

    /** [wait]'s answer; null when none came within the time (the wait is closed, a late answer counts as lost). */
    suspend fun await(wait: CompletableDeferred<Boolean>): Boolean? = withTimeoutOrNull(timeoutMs) { wait.await() }.also { if (it == null) close(wait) }

    companion object {
        /** A person may take a while with a system dialog; this is only the end of a wait nobody will answer. */
        const val TIMEOUT_MS = 10 * 60_000L
    }
}

package com.markfoundry.gallery.ui.backup

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleEventEffect

/**
 * Whether the recovery code, or the box a copy of it is typed into, may stay on the screen once the app is out of view. A screen that opened after the screen lock
 * must not still be open when the phone is picked up again, so it closes when the app leaves the front. The one exception is leaving on purpose to save or print
 * the sheet and coming back ([leavingOnPurpose]): that may take [awayLimitMs] and no longer, so a stale promise to come back never keeps the code open.
 */
internal class CodeViewGuard(private val now: () -> Long, private val awayLimitMs: Long = AWAY_LIMIT_MS) {
    private var leaveUntil = Long.MIN_VALUE
    private var stoppedAt = NOT_AWAY

    /** The user pressed Save as a file or Print: the picker or the print screen is about to come in front. */
    fun leavingOnPurpose() {
        leaveUntil = now() + awayLimitMs
    }

    /** What was to come in front did not (Print could not start): the allowance is given back, so the next time the app leaves the code closes. */
    fun stayed() {
        leaveUntil = Long.MIN_VALUE
    }

    /** The app went out of view. True: close the code now. */
    fun stopped(): Boolean {
        val t = now()
        if (t > leaveUntil) return true
        stoppedAt = t
        return false
    }

    /** The app is in front again. True: it was away for longer than the allowance, close the code. */
    fun started(): Boolean {
        val tooLong = stoppedAt != NOT_AWAY && now() - stoppedAt > awayLimitMs
        stoppedAt = NOT_AWAY
        leaveUntil = Long.MIN_VALUE
        return tooLong
    }

    private companion object {
        const val NOT_AWAY = -1L
        const val AWAY_LIMIT_MS = 3 * 60_000L
    }
}

/** Calls [close] when [guard] says the code must go: the app left the front, or came back after too long. The activity's own lifecycle, not a navigation entry's. */
@Composable
internal fun CloseWhenAppLeaves(guard: CodeViewGuard, close: () -> Unit) {
    val owner = LocalActivity.current as? LifecycleOwner ?: return
    LifecycleEventEffect(Lifecycle.Event.ON_STOP, owner) { if (guard.stopped()) close() }
    LifecycleEventEffect(Lifecycle.Event.ON_START, owner) { if (guard.started()) close() }
}

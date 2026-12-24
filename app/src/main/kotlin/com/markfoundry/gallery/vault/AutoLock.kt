package com.markfoundry.gallery.vault

/**
 * When to lock after the app leaves the foreground. Times come from a monotonic clock that counts deep
 * sleep, so changing the wall clock does nothing.
 *
 * While a [hold] is active (the app opened the system file picker or a confirm dialog for the vault),
 * leaving the app waits at least [HOLD_GRACE_MS] instead of locking at once, and never longer than that
 * grace if [lockAfterMs] is shorter.
 */
class AutoLock(private val now: () -> Long, lockAfterMs: Long) {
    var lockAfterMs: Long = lockAfterMs.coerceAtLeast(0)
        set(value) {
            field = value.coerceAtLeast(0)
        }

    private var backgroundSince: Long? = null
    private var deadline: Long? = null
    private var holds = 0

    val isInBackground: Boolean get() = backgroundSince != null

    fun hold() {
        holds++
    }

    fun release() {
        holds = (holds - 1).coerceAtLeast(0)
    }

    /** The app went to the background. Returns ms until the vault must lock (0 = now). */
    fun onBackground(): Long {
        val t = now()
        backgroundSince = t
        val wait = if (holds > 0) maxOf(lockAfterMs, HOLD_GRACE_MS) else lockAfterMs
        deadline = t + wait
        return wait
    }

    /** The app is back. True when it was away long enough that the vault must lock before showing anything. */
    fun onForeground(): Boolean {
        val due = isDue()
        backgroundSince = null
        deadline = null
        return due
    }

    /** For the background timer: true once the deadline passed while still in the background. */
    fun isDue(): Boolean {
        val d = deadline ?: return false
        return now() >= d
    }

    companion object {
        const val HOLD_GRACE_MS = 120_000L

        /** Choices offered in vault settings, in seconds. */
        val CHOICES_SEC = listOf(0, 30, 60, 300)
    }
}

/**
 * Reference count for FLAG_SECURE: several vault screens (or a dialog over one) can ask for it; the flag
 * goes on with the first and off with the last. [apply] gets only the transitions.
 */
class SecureFlagCounter(private val apply: (Boolean) -> Unit) {
    private var count = 0

    fun acquire() {
        if (count++ == 0) apply(true)
    }

    fun release() {
        if (count == 0) return
        if (--count == 0) apply(false)
    }

    val isSecure: Boolean get() = count > 0
}

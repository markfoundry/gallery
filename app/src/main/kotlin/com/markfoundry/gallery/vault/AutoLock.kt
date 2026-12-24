package com.markfoundry.gallery.vault

/**
 * When to lock after the app leaves the foreground. Times come from a monotonic clock that counts deep
 * sleep, so changing the wall clock does nothing.
 *
 * While a [hold] is active (the app opened the system file picker or a confirm dialog for the vault),
 * leaving the app waits at least [HOLD_GRACE_MS] instead of locking at once. A hold covers ONE trip away:
 * it is spent once the app is back (the picker has closed by then, whether or not its result arrived), and
 * [releaseAll] (every lock) drops them all, so a picker whose result never comes cannot keep "lock right
 * away" off for the rest of the process.
 */
class AutoLock(private val now: () -> Long, lockAfterMs: Long) {
    var lockAfterMs: Long = lockAfterMs.coerceAtLeast(0)
        set(value) {
            field = value.coerceAtLeast(0)
        }

    private var backgroundSince: Long? = null
    private var deadline: Long? = null
    private val holds = HashSet<Hold>()
    /** The holds that were active when the app last left; they are spent when it comes back. */
    private var away: Set<Hold> = emptySet()

    val isInBackground: Boolean get() = backgroundSince != null

    /** One hold, released by its owner with [release]; releasing a hold that was already dropped does nothing. */
    class Hold internal constructor()

    @Synchronized
    fun hold(): Hold = Hold().also { holds += it }

    @Synchronized
    fun release(hold: Hold) {
        holds -= hold
    }

    @Synchronized
    fun releaseAll() {
        holds.clear()
        away = emptySet()
    }

    /** The app went to the background. Returns ms until the vault must lock (0 = now). */
    @Synchronized
    fun onBackground(): Long {
        val t = now()
        backgroundSince = t
        away = holds.toSet()
        val wait = if (holds.isNotEmpty()) maxOf(lockAfterMs, HOLD_GRACE_MS) else lockAfterMs
        deadline = t + wait
        return wait
    }

    /** The app is back. True when it was away long enough that the vault must lock before showing anything. */
    @Synchronized
    fun onForeground(): Boolean {
        val due = isDue()
        backgroundSince = null
        deadline = null
        holds -= away
        away = emptySet()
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

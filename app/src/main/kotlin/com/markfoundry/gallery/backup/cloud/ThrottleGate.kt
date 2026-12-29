package com.markfoundry.gallery.backup.cloud

/**
 * The one "not before" time of a client's requests (docs/CLOUD_BACKUP.md 13.11): a bucket that asks for less (a 429, a 503) is asking it of the
 * phone, not of one request, so every upload of the run waits. Times are [now]'s; the caller does the waiting.
 */
internal class ThrottleGate(private val now: () -> Long) {
    private var notBefore = Long.MIN_VALUE

    /** Holds every request back for [ms] from now (never shortens a longer hold) and answers how long from now the hold lasts. */
    @Synchronized
    fun hold(ms: Long): Long {
        val at = now()
        notBefore = maxOf(notBefore, at + ms)
        return notBefore - at
    }

    /** How long a request must still wait; 0 or less: none. */
    @Synchronized
    fun leftMs(): Long = if (notBefore == Long.MIN_VALUE) 0 else notBefore - now()
}

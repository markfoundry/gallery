package com.markfoundry.gallery.backup

/** Lets one update in [everyMs] through: a run reports after every chunk, a notification can show one a second. */
class BackupThrottle(private val everyMs: Long, private val now: () -> Long = System::currentTimeMillis) {
    private var last = Long.MIN_VALUE

    fun due(): Boolean {
        val t = now()
        // A clock that went back lets the next one through instead of waiting for the old time.
        if (last == Long.MIN_VALUE || t < last || t - last >= everyMs) {
            last = t
            return true
        }
        return false
    }
}

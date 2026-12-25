package com.markfoundry.gallery.backup

/**
 * "Back up when I open the app and the drive is there": when the app looks, and when it starts a run. Pure Kotlin. The
 * look is cheap (the drive's root folder answers or not) but not free, so it happens at most every [MIN_GAP_MS].
 */
object BackupAutoRule {
    const val MIN_GAP_MS = 15 * 60_000L

    /** Whether to look at the drive now at all. [lastLookMs] 0: never looked. */
    fun shouldLook(autoOn: Boolean, hasDestination: Boolean, lastLookMs: Long, nowMs: Long): Boolean =
        autoOn && hasDestination && (lastLookMs <= 0 || nowMs - lastLookMs >= MIN_GAP_MS || nowMs < lastLookMs)

    /** Whether the look found a reason to start: the drive is there with write access, something is new, nothing runs. */
    fun shouldStart(reachable: Boolean, canWrite: Boolean, pending: Int, running: Boolean): Boolean = reachable && canWrite && pending > 0 && !running
}

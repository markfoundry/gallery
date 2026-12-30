package com.markfoundry.gallery.backup

import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupFinish
import com.markfoundry.sealedbucket.domain.BackupSpace

/**
 * "Back up when I open the app and the drive is there": when the app looks, and when it starts a run. Pure Kotlin. The
 * look is cheap (the drive's root folder answers or not) but not free, so it happens at most every [MIN_GAP_MS].
 *
 * A run that would only end the way the last one did is not started on its own: a drive that was full waits until it has
 * more room, a write-protected one until its root takes new files again, a run the user stopped waits for the user, a run
 * that copied nothing and only failed waits for something new. Without this every opening of the app would start the same
 * run again.
 */
object BackupAutoRule {
    const val MIN_GAP_MS = 15 * 60_000L

    /** A full drive whose room cannot be compared (it does not say) is tried again after this long. "Back up now" is always there. */
    const val RETRY_UNKNOWN_ROOM_MS = 24 * 60 * 60_000L

    /** Whether to look at the drive now at all. [lastLookMs] 0: never looked. */
    fun shouldLook(autoOn: Boolean, hasDestination: Boolean, lastLookMs: Long, nowMs: Long): Boolean =
        autoOn && hasDestination && (lastLookMs <= 0 || nowMs - lastLookMs >= MIN_GAP_MS || nowMs < lastLookMs)

    /**
     * Whether the look found a reason to start: the drive is there with write access, something is new ([pending] counts
     * only files that can still succeed), nothing runs, no Vault import is [held] open, and [last] (how the previous run
     * ended) is not a reason to wait. [freeNow]: the room on the drive now, null when it does not say. [nowMs] dates the wait
     * for a drive whose room cannot be compared. [takesNewFiles]: the drive's root says it takes new files now; asked of the
     * drive only after a run that ended write-protected (a card whose lock was switched off, or that was put back).
     */
    fun shouldStart(
        reachable: Boolean,
        canWrite: Boolean,
        pending: Int,
        running: Boolean,
        held: Boolean = false,
        last: BackupFinish? = null,
        freeNow: Long? = null,
        nowMs: Long = 0L,
        takesNewFiles: Boolean = false,
    ): Boolean {
        if (!reachable || !canWrite || pending <= 0 || running || held) return false
        val r = last?.result ?: return true
        return when (r.end) {
            BackupEnd.Stopped, BackupEnd.PhoneFull -> false
            BackupEnd.ReadOnly -> takesNewFiles
            BackupEnd.DriveFull, is BackupEnd.Refused -> roomGrew(last, freeNow, nowMs)
            // The caller checked the grant and the photo permission just now: whatever the last run met is over.
            BackupEnd.NoAccess, BackupEnd.NoLibraryAccess -> true
            // Nothing copied and only failures: new files are the only reason to try again.
            BackupEnd.Complete -> !(r.copied == 0 && r.failed > 0 && pending <= r.failed)
            BackupEnd.Unavailable, BackupEnd.Held -> true
            // A cloud destination is never started by opening the app (it waits for an unmetered network and the charger, as work does).
            is BackupEnd.Cloud -> false
        }
    }

    /**
     * The drive has more room than when [last] ended (and, after a refusal, enough for what it had to copy). When either
     * figure is missing the room cannot be compared, and a full drive is tried again [RETRY_UNKNOWN_ROOM_MS] after it ended.
     */
    fun roomGrew(last: BackupFinish, freeNow: Long?, nowMs: Long = last.atMs): Boolean {
        val before = last.freeAtEnd
        if (freeNow == null || before == null) return nowMs - last.atMs >= RETRY_UNKNOWN_ROOM_MS
        if (freeNow <= before) return false
        val refused = last.result.end as? BackupEnd.Refused ?: return true
        return freeNow >= refused.needed + BackupSpace.RESERVE_BYTES
    }
}

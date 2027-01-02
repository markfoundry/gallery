package com.markfoundry.gallery.backup

import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupFinish
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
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
            // A cloud destination is never started by opening the app: it has a rule of its own ([cloudStart]: the charger and an unmetered network).
            // A drive's run ends like this only when the engine could not be used, and the count of what waits is the engine's: it can be used now.
            is BackupEnd.Cloud -> r.end == BackupEnd.Cloud(CloudWhy.FORMAT_UNAVAILABLE)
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

    // ------------------------------------------------------------------------------------------------ the cloud's own rule

    /** The phone as the automatic cloud backup needs it. */
    data class CloudPhone(val charging: Boolean, val unmetered: Boolean, val batterySaver: Boolean, val memoryShort: Boolean)

    /** Why the automatic cloud backup does not start now. Each is one word in the log. */
    enum class CloudNo {
        OFF, NOT_SET_UP, NOT_ALLOWED, NO_PHOTO_ACCESS, VAULT_HOLD, ACTIVE, RESTORING, NOT_CHARGING, METERED, BATTERY_SAVER, MEMORY, NOTHING_NEW, TOO_SOON,

        /** The last run ended in a way that would only repeat (the user stopped it, the key was refused, the bucket or the phone is full): tried again a day after. */
        WAITS,
    }

    /** A run that ended in a way that needs the user, or that the user stopped, is not started again by itself for this long. "Back up now" is always there. */
    const val CLOUD_HOLD_MS = 24 * 60 * 60_000L

    /**
     * "Back up automatically while charging on Wi-Fi": null when the app starts a cloud backup by itself now, else why not. The order is the order of
     * cost: the switch and the setup, then the phone's state (nothing is read for a phone on battery or on mobile data), then what a look at the library
     * and the ledger found ([pending]: files that can still succeed), then the gap that keeps new photos from starting run after run ([lastStartMs], 0 for
     * never), then how the last run ended ([last]).
     *
     * [active]: any backup work or transfer job is queued or running, a press included: an automatic start never doubles a run. [restoring]: a restore
     * from the bucket goes. [held]: a Vault import is unfinished. Battery saver, a phone short of memory and heat also pause a run that has begun
     * ([BackupPass]); they are asked here so that none is started only to be deferred.
     */
    fun cloudStart(
        on: Boolean,
        setUp: Boolean,
        allowed: Boolean,
        canRead: Boolean,
        phone: CloudPhone,
        pending: Int,
        active: Boolean,
        restoring: Boolean,
        held: Boolean,
        last: BackupFinish?,
        lastStartMs: Long,
        nowMs: Long,
        userStopMs: Long = 0,
        noProgressMs: Long = 0,
    ): CloudNo? = when {
        !on -> CloudNo.OFF
        !setUp -> CloudNo.NOT_SET_UP
        !allowed -> CloudNo.NOT_ALLOWED
        !canRead -> CloudNo.NO_PHOTO_ACCESS
        !phone.charging -> CloudNo.NOT_CHARGING
        !phone.unmetered -> CloudNo.METERED
        phone.batterySaver -> CloudNo.BATTERY_SAVER
        phone.memoryShort -> CloudNo.MEMORY
        // The user's Stop, remembered when it was pressed ([BackupStops.user]): also one on work that only waited, which saves no ending.
        BackupStops.holds(userStopMs, CLOUD_HOLD_MS, nowMs) -> CloudNo.WAITS
        // The last slice in the background copied nothing before Android ended it: another one now would send the same bytes again.
        BackupStops.holds(noProgressMs, NO_PROGRESS_HOLD_MS, nowMs) -> CloudNo.WAITS
        active -> CloudNo.ACTIVE
        restoring -> CloudNo.RESTORING
        held -> CloudNo.VAULT_HOLD
        pending <= 0 -> CloudNo.NOTHING_NEW
        lastStartMs > 0 && nowMs >= lastStartMs && nowMs - lastStartMs < MIN_GAP_MS -> CloudNo.TOO_SOON
        last != null && cloudHolds(last, pending, nowMs) -> CloudNo.WAITS
        else -> null
    }

    /** After a slice in the background that copied nothing, the automatic backup is not started again for this long. */
    const val NO_PROGRESS_HOLD_MS = 6 * 60 * 60_000L

    /** Whether [last] is an ending that would only repeat, less than [CLOUD_HOLD_MS] ago. A clock that went back holds nothing. */
    internal fun cloudHolds(last: BackupFinish, pending: Int, nowMs: Long): Boolean {
        if (nowMs < last.atMs || nowMs - last.atMs >= CLOUD_HOLD_MS) return false
        val r = last.result
        return when (val end = r.end) {
            // A Stop is not read from the ending: it has its own time ([userStopMs] above), and an ending is also saved by a run for a few chosen files.
            BackupEnd.PhoneFull -> true
            // Nothing copied and only failures, with nothing new since: the same files would fail again.
            BackupEnd.Complete -> r.copied == 0 && r.failed > 0 && pending <= r.failed
            // The connection and the clock pass by themselves; every other reason needs the user (the key, the consent, the room in the bucket).
            is BackupEnd.Cloud -> end.why != CloudWhy.NO_CONNECTION && end.why != CloudWhy.CLOCK
            else -> false
        }
    }
}

package com.markfoundry.gallery.backup

import androidx.work.WorkInfo
import com.markfoundry.gallery.data.JsonFileState

/**
 * A Stop of the user's is remembered the moment it is pressed, whatever the backup was doing then: running, waiting for the charger or the
 * network, between two slices, or a transfer job that had not begun. The automatic backup holds on it ([BackupAutoRule.cloudStart]); an
 * ending is saved only by a run that was inside its work, so a Stop on work that only waited would otherwise leave no trace.
 */
internal object BackupStops {
    /** The user stopped the backup at [nowMs]: the page's Stop, the notification's, or Android's own list of running apps. */
    fun user(store: JsonFileState<BackupWatchState>, nowMs: Long) = store.update { it.copy(userStopAtMs = nowMs) }

    /** The user asked for a backup: what held the automatic one (a Stop, a slice that copied nothing) is over. Written only when there is something to forget. */
    fun pressed(store: JsonFileState<BackupWatchState>) {
        if (store.flow.value.let { it.userStopAtMs != 0L || it.noProgressAtMs != 0L }) store.update { it.copy(userStopAtMs = 0, noProgressAtMs = 0) }
    }

    /**
     * Whether a Stop holds the automatic backup of the library. [activeSelected]: for each piece of backup work that was queued or going, whether
     * it was a selection's. [job]: a transfer job was. A Stop that only met the work of a selection is the selection's (its set is marked
     * stopped): the library's backup was not what the user stopped. With nothing active it is taken as the library's, as before.
     */
    fun holdsAutomatic(activeSelected: List<Boolean>, job: Boolean): Boolean = job || activeSelected.isEmpty() || activeSelected.any { !it }

    /** The system's stop reason is the user's own Stop in Android's list of running apps. */
    fun isUsers(stopCode: Int?): Boolean = stopCode == WorkInfo.STOP_REASON_USER

    /**
     * Whether something that happened at [atMs] (0: never) still holds at [nowMs], for [holdMs]. A clock that went back a little does not
     * release it (the phone's clock is set by the network and moves); one that is further from [atMs] than [holdMs], either way, holds nothing,
     * so a wrong date at the time of a Stop cannot hold for years.
     */
    fun holds(atMs: Long, holdMs: Long, nowMs: Long): Boolean = atMs > 0 && nowMs - atMs < holdMs && atMs - nowMs < holdMs
}

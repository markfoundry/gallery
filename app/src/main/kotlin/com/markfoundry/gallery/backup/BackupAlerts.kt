package com.markfoundry.gallery.backup

/**
 * What the backup tells the user when its page is not on screen: that Android paused it, that a run failed, that files have waited
 * too long. Counts and reasons only, never a name, so it is safe on the lock screen.
 */
internal data class BackupAlert(val kind: Kind, val title: String, val text: String) {
    enum class Kind {
        /** Android's daily limit for a foreground transfer ended the run's foreground time. */
        TIME_LIMIT,
    }
}

/**
 * The words of each alert and the rule that keeps them few. Pure, so both are unit tests ([BackupAlertsTest]). All kinds share one
 * channel and one notification id: a new alert replaces the one before it, they never stack.
 */
internal object BackupAlerts {
    const val CHANNEL_ID = "photo_backup_status"
    const val CHANNEL_NAME = "Backup status"
    const val CHANNEL_DESCRIPTION = "When a backup is paused, has failed, or has photos waiting for more than a day."

    /** One id for every kind (NotificationIdsTest keeps it apart from the other notices). */
    const val NOTIFICATION_ID = 4130

    /** The same kind is said at most once in this long. */
    const val SAME_KIND_GAP_MS = 24 * 60 * 60_000L

    fun timeLimit() = BackupAlert(BackupAlert.Kind.TIME_LIMIT, "Backup paused by Android after 6 hours", "It continues on its own.")

    /** Whether [kind] may be said at [nowMs] given what [state] remembers. A clock that went back is no reason for silence. */
    fun mayPost(kind: BackupAlert.Kind, state: BackupWatchState, nowMs: Long): Boolean {
        val last = state.said[kind.name] ?: return true
        return nowMs < last || nowMs - last >= SAME_KIND_GAP_MS
    }

    /** [state] after [kind] was said at [nowMs]. */
    fun posted(kind: BackupAlert.Kind, state: BackupWatchState, nowMs: Long): BackupWatchState = state.copy(said = state.said + (kind.name to nowMs))
}

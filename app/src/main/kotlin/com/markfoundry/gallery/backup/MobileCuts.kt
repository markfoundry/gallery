package com.markfoundry.gallery.backup

import com.markfoundry.gallery.data.JsonFileState
import com.markfoundry.sealedbucket.domain.BackupSource

/**
 * What the backup on mobile data remembers of slices Android cut, apart from the Wi-Fi backup's own memory ([BigFiles]: a cut on mobile
 * data says nothing of the line that backup uses). An upload that is cut starts again from its first byte, and every byte sent again
 * counts against the day's limit: so a file that a time limit cut once on mobile data, after minutes in flight, is left to Wi-Fi for a
 * week, and a slice that copied nothing and counted no cut holds the next mobile run for some hours ([BackupAutoRule.NO_PROGRESS_HOLD_MS]).
 * Neither holds the Wi-Fi backup. Pure, so each rule is a unit test ([MobileCutsTest]).
 */
internal object MobileCuts {
    /** A cut counts for a file that was in flight this long when the slice ended: one that began in its last minutes proves nothing. */
    const val CUT_SECONDS = BigFiles.CUT_SECONDS

    /** How long a file that was cut is left to Wi-Fi, in calendar days ([MobileData.dayOf]). */
    const val HOLD_DAYS = 7L

    /** Files remembered at most (the newest files' ids are the largest). */
    const val KEPT = 200

    /** Whether a mobile run leaves this file out on [today]. A day further from [today] than the hold, either way, holds nothing. */
    fun waits(id: Long, state: BackupWatchState, today: Long): Boolean {
        val day = state.mobileCutDay[id] ?: return false
        return today - day < HOLD_DAYS && day - today < HOLD_DAYS
    }

    /** [pending] without the files left to Wi-Fi. */
    fun left(pending: List<BackupSource>, state: BackupWatchState, today: Long): List<BackupSource> =
        if (state.mobileCutDay.isEmpty()) pending else pending.filterNot { waits(it.mediaId, state, today) }

    /**
     * What is remembered after a mobile slice. A cut counts only when Android's time limit ended a slice in the background ([background],
     * [timeLimit]: a Stop, a pause or a lost network says nothing of the file). [copied]: files that got through are forgotten, and so is
     * every file whose hold is over.
     */
    fun afterSlice(state: BackupWatchState, cut: List<BigFiles.Cut>, copied: Set<Long>, background: Boolean, timeLimit: Boolean, today: Long): BigFiles.After {
        var days = state.mobileCutDay.filter { (id, _) -> id !in copied && waits(id, state, today) }
        var counted = false
        if (background && timeLimit) {
            for (c in cut) {
                if (c.seconds < CUT_SECONDS || c.id in copied) continue
                days = days + (c.id to today)
                counted = true
            }
            if (days.size > KEPT) days = days.entries.sortedByDescending { it.key }.take(KEPT).associate { it.key to it.value }
        }
        return BigFiles.After(if (days == state.mobileCutDay) state else state.copy(mobileCutDay = days), counted)
    }

    /** [afterSlice] written to [store]. True when a cut was counted. Nothing is written when nothing changes. */
    fun remember(store: JsonFileState<BackupWatchState>, cut: List<BigFiles.Cut>, copied: Set<Long>, background: Boolean, timeLimit: Boolean, today: Long): Boolean {
        val now = afterSlice(store.flow.value, cut, copied, background, timeLimit, today)
        if (now.state === store.flow.value) return now.counted
        var counted = false
        store.update { s -> afterSlice(s, cut, copied, background, timeLimit, today).also { counted = it.counted }.state }
        return counted
    }

    /** [state] after a mobile slice in the background that Android ended with nothing copied and no cut counted, at [nowMs]. */
    fun held(state: BackupWatchState, nowMs: Long): BackupWatchState = state.copy(mobileNoProgressAtMs = nowMs)

    /** The time the mobile backup's look holds from: the later of the Wi-Fi backup's slice that copied nothing and its own. */
    fun holdAt(state: BackupWatchState): Long = maxOf(state.noProgressAtMs, state.mobileNoProgressAtMs)
}

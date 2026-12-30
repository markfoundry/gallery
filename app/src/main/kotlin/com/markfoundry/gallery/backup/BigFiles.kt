package com.markfoundry.gallery.backup

import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.sealedbucket.domain.BackupSource
import java.util.Locale

/**
 * Files too big for a backup that runs in the background. Without the foreground Android ends the work after about ten minutes, and an
 * upload that is cut starts again from its first byte (docs/RESUMABLE_UPLOAD.md): a file that needs longer would be sent again in every
 * slice, for ever. So a file that a time limit cut twice after minutes in flight is left out of runs in the background, and with it every
 * file at least as large, for a week. A run that has the foreground (a press, a transfer job, battery use Unrestricted) still takes them all.
 * Pure, so the rule is a unit test ([BigFilesTest]).
 */
internal object BigFiles {
    /** A cut counts only for a file that had been in flight this long: one that began in a slice's last minute proves nothing. */
    const val CUT_SECONDS = 240L

    /** Counted cuts after which a file is left to a run with the foreground. */
    const val MAX_CUTS = 2

    /** The size learnt from such a file is believed for this long, then tried again (another network, another night). */
    const val SIZE_HOLD_MS = 7 * 24 * 60 * 60_000L

    /** Cut counts kept at most (the newest files' ids are the largest). */
    const val KEPT = 500

    /** A file the run was stopped in: its library id, its size and how long it had been in flight. */
    data class Cut(val id: Long, val sizeBytes: Long, val seconds: Long)

    private fun sizeFrom(state: BackupWatchState, nowMs: Long): Long =
        if (state.bigFromBytes > 0 && BackupStops.holds(state.bigAtMs, SIZE_HOLD_MS, nowMs)) state.bigFromBytes else Long.MAX_VALUE

    /** Whether a background run leaves this file out. */
    fun waits(id: Long, sizeBytes: Long, state: BackupWatchState, nowMs: Long): Boolean =
        (state.cuts[id] ?: 0) >= MAX_CUTS || sizeBytes >= sizeFrom(state, nowMs)

    /** The files a run takes: all of them with the foreground, else ([background]) without those that only a foreground run can finish. */
    fun forRun(sources: List<BackupSource>, state: BackupWatchState, background: Boolean, nowMs: Long): List<BackupSource> =
        if (!background || (state.cuts.isEmpty() && state.bigFromBytes <= 0)) sources else sources.filterNot { waits(it.mediaId, it.sizeBytes, state, nowMs) }

    /** How many of [pending] wait for a run with the foreground. */
    fun count(pending: List<BackupSource>, state: BackupWatchState, nowMs: Long): Int =
        if (state.cuts.isEmpty() && state.bigFromBytes <= 0) 0 else pending.count { waits(it.mediaId, it.sizeBytes, state, nowMs) }

    /** What one slice did. [counted]: a cut was counted, so the next slice differs from this one (the file is nearer to being left out). */
    data class After(val state: BackupWatchState, val counted: Boolean)

    /**
     * What is remembered after a slice. [copied]: the ids it copied (a file that got through is no longer counted). [cut]: the files it was stopped
     * in. Cuts count only when Android's time limit ended a slice in the background ([background], [timeLimit]): a Stop, a pause or a lost
     * network says nothing of a file's size.
     */
    fun afterSlice(state: BackupWatchState, cut: List<Cut>, copied: Set<Long>, background: Boolean, timeLimit: Boolean, nowMs: Long): After {
        var cuts = if (copied.isEmpty() || state.cuts.isEmpty()) state.cuts else state.cuts - copied
        var from = state.bigFromBytes
        var at = state.bigAtMs
        var counted = false
        if (background && timeLimit) {
            for (c in cut) {
                if (c.seconds < CUT_SECONDS) continue
                val n = (cuts[c.id] ?: 0) + 1
                cuts = cuts + (c.id to n)
                counted = true
                if (n >= MAX_CUTS && c.sizeBytes < sizeFrom(state.copy(bigFromBytes = from, bigAtMs = at), nowMs)) {
                    from = c.sizeBytes
                    at = nowMs
                }
            }
            if (cuts.size > KEPT) cuts = cuts.entries.sortedByDescending { it.key }.take(KEPT).associate { it.key to it.value }
        }
        val next = if (cuts == state.cuts && from == state.bigFromBytes && at == state.bigAtMs) state else state.copy(cuts = cuts, bigFromBytes = from, bigAtMs = at)
        return After(next, counted)
    }

    /** "1 large file needs Back up now or Unrestricted battery use", for the page; "" for none. */
    fun line(n: Int, locale: Locale = Locale.getDefault()): String = when {
        n <= 0 -> ""
        n == 1 -> "1 large file needs Back up now or Unrestricted battery use. $WHY"
        else -> "${SizeFormat.count(n, locale)} large files need Back up now or Unrestricted battery use. $WHY"
    }

    private const val WHY = "Android stops a backup in the background after about ten minutes, and a file that takes longer starts again each time."
}

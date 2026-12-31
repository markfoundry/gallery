package com.markfoundry.gallery.backup

import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.sealedbucket.backup.UploadSlots
import com.markfoundry.sealedbucket.domain.BackupSource
import java.util.Locale

/**
 * Files too big for a backup that runs in the background. Without the foreground Android ends the work after about ten minutes, and an
 * upload that is cut starts again from its first byte (docs/RESUMABLE_UPLOAD.md): a file that needs longer would be sent again in every
 * slice, for ever. So a run in the background sends one big file at a time ([com.markfoundry.sealedbucket.backup.BackupControl.bigUploadsAllowed]),
 * and a file that a time limit cut twice, after minutes in flight with the line to itself, is left out of runs in the background for a week,
 * and with it every file at least as large (never a size under [MIN_BYTES]; a file under that is left out alone, for half a day). A run that has the foreground (a press, a transfer job, battery use
 * Unrestricted) still takes them all.
 * Pure, so the rule is a unit test ([BigFilesTest]).
 */
internal object BigFiles {
    /** A cut counts only for a file that had the line to itself for this long before the stop: one that began in a slice's last minute, or shared the line, proves nothing. */
    const val CUT_SECONDS = 240L

    /** Counted cuts after which a file is left to a run with the foreground. */
    const val MAX_CUTS = 2

    /** The size learnt from such a file is believed for this long, then tried again (another network, another night). */
    const val SIZE_HOLD_MS = 7 * 24 * 60 * 60_000L

    /**
     * The size learnt is never under this: 256 MiB. A slow evening cuts smaller files too, and that says nothing of the next night. A file
     * under it that was cut twice is left out by its own count only, and only for [SMALL_HOLD_MS], so that it does not hold the big files'
     * one lane from the files behind it that evening and is tried again the next.
     */
    const val MIN_BYTES = 256L * 1024 * 1024

    /** How long a file under [MIN_BYTES] is left out after two cuts. */
    const val SMALL_HOLD_MS = 12 * 60 * 60_000L

    /** Cut counts kept at most (the newest files' ids are the largest). */
    const val KEPT = 500

    /**
     * A file the run was stopped in: its library id, its size, how long it had been in flight, and for how long of that, up to the stop, no
     * other upload was in flight ([BackupRunLog] measures it; the same as [seconds] for a file that never shared the line).
     */
    data class Cut(val id: Long, val sizeBytes: Long, val seconds: Long, val aloneSeconds: Long = seconds)

    private fun sizeFrom(state: BackupWatchState, nowMs: Long): Long =
        if (state.bigFromBytes > 0 && BackupStops.holds(state.bigAtMs, SIZE_HOLD_MS, nowMs)) state.bigFromBytes else Long.MAX_VALUE

    /** Whether a background run leaves this file out. */
    fun waits(id: Long, sizeBytes: Long, state: BackupWatchState, nowMs: Long): Boolean =
        cutsOf(id, sizeBytes, state, nowMs) >= MAX_CUTS || (sizeBytes >= MIN_BYTES && sizeBytes >= sizeFrom(state, nowMs))

    /** The cuts counted for a file, while they are believed: a week after the last one (half a day for a file under [MIN_BYTES]) it is tried again like any other. */
    private fun cutsOf(id: Long, sizeBytes: Long, state: BackupWatchState, nowMs: Long): Int =
        if (BackupStops.holds(state.cutAtMs[id] ?: 0, if (sizeBytes < MIN_BYTES) SMALL_HOLD_MS else SIZE_HOLD_MS, nowMs)) state.cuts[id] ?: 0 else 0

    /** What a new destination starts with: what was learnt of the line to the old one says nothing of this one. */
    fun forgotten(state: BackupWatchState): BackupWatchState =
        state.copy(
            cuts = emptyMap(), cutAtMs = emptyMap(), bigFromBytes = 0, bigAtMs = 0, bigSinceMs = 0, noProgressAtMs = 0, selectedParked = emptyMap(),
            mobileCutDay = emptyMap(), mobileNoProgressAtMs = 0,
            // Since when files wait and when one was last copied were the old destination's: the new one starts its day now, not in the past.
            pendingSinceMs = 0, lastCopiedAtMs = 0,
        )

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
     * in. A cut counts only when all of this holds: Android's time limit ended a slice in the background ([background], [timeLimit]; a Stop, a
     * pause or a lost network says nothing of a file's size); and for the last [CUT_SECONDS] before the stop it was in flight with **no other
     * upload beside it**, photos included ([Cut.aloneSeconds]), so the time measures the file and not the files it shared the line with: three
     * photo lanes beside a video leave it a quarter of the line. A size is learnt only from a file of [MIN_BYTES] or more.
     */
    fun afterSlice(state: BackupWatchState, cut: List<Cut>, copied: Set<Long>, background: Boolean, timeLimit: Boolean, nowMs: Long): After {
        var cuts = if (copied.isEmpty() || state.cuts.isEmpty()) state.cuts else state.cuts - copied
        var cutAt = if (copied.isEmpty() || state.cutAtMs.isEmpty()) state.cutAtMs else state.cutAtMs - copied
        var from = state.bigFromBytes
        var at = state.bigAtMs
        var counted = false
        if (background && timeLimit) {
            val alone = cut.count { it.sizeBytes >= UploadSlots.SMALL_BELOW } == 1
            for (c in cut) {
                if (!alone || c.sizeBytes < UploadSlots.SMALL_BELOW || c.aloneSeconds < CUT_SECONDS) continue
                // A count that is no longer believed is not added to: the file starts again at one.
                val n = cutsOf(c.id, c.sizeBytes, state.copy(cuts = cuts, cutAtMs = cutAt), nowMs) + 1
                cuts = cuts + (c.id to n)
                cutAt = cutAt + (c.id to nowMs)
                counted = true
                if (n >= MAX_CUTS && c.sizeBytes >= MIN_BYTES && c.sizeBytes < sizeFrom(state.copy(bigFromBytes = from, bigAtMs = at), nowMs)) {
                    from = c.sizeBytes
                    at = nowMs
                }
            }
            if (cuts.size > KEPT) cuts = cuts.entries.sortedByDescending { it.key }.take(KEPT).associate { it.key to it.value }
            if (cutAt.size > cuts.size) cutAt = cutAt.filterKeys { it in cuts }
        }
        val same = cuts == state.cuts && cutAt == state.cutAtMs && from == state.bigFromBytes && at == state.bigAtMs
        return After(if (same) state else state.copy(cuts = cuts, cutAtMs = cutAt, bigFromBytes = from, bigAtMs = at), counted)
    }

    /**
     * [afterSlice] written to [store], for every run that was cut, a selection's too: a file is a file, and the line to the bucket is the
     * same one. True when a cut was counted. Nothing is written when there is nothing to count and nothing to forget.
     */
    fun remember(store: com.markfoundry.gallery.data.JsonFileState<BackupWatchState>, cut: List<Cut>, copied: Set<Long>, background: Boolean, timeLimit: Boolean, nowMs: Long): Boolean {
        if (store.flow.value.cuts.isEmpty() && !(background && timeLimit && cut.isNotEmpty())) return false
        var counted = false
        store.update { s -> afterSlice(s, cut, copied, background, timeLimit, nowMs).also { counted = it.counted }.state }
        return counted
    }

    /** "1 large file needs Back up now or Unrestricted battery use", for the page; "" for none. */
    fun line(n: Int, locale: Locale = Locale.getDefault()): String = when {
        n <= 0 -> ""
        n == 1 -> "1 large file needs Back up now or Unrestricted battery use. $WHY"
        else -> "${SizeFormat.count(n, locale)} large files need Back up now or Unrestricted battery use. $WHY"
    }

    private const val WHY = "Android stops a backup in the background after about ten minutes, and a file that takes longer starts again each time."

    /**
     * The notice for a selection whose work was ended because [n] of its files could not finish in a backup in the background. The words name
     * no cause: a file too big for ten minutes, a line that stalled, or a slice that only found files the bucket has already.
     */
    fun pickedTitle(n: Int, locale: Locale = Locale.getDefault()): String =
        if (n == 1) "1 selected file needs the app open to back up" else "${SizeFormat.count(n, locale)} selected files need the app open to back up"

    const val PICKED_TEXT = "They could not finish in a backup in the background. Open Back up photos, tap Back up and keep the app open."

    /** The same on the selection's card. */
    fun pickedLine(n: Int, locale: Locale = Locale.getDefault()): String =
        (if (n == 1) "1 selected item is" else "${SizeFormat.count(n, locale)} selected items are") +
            " not backed up yet: a backup in the background could not finish. Tap Back up and keep the app open until it is done."

    /** The notice for files that have waited a day for a run with the foreground. */
    fun noticeTitle(n: Int, locale: Locale = Locale.getDefault()): String =
        if (n == 1) "1 large file is waiting for Back up now" else "${SizeFormat.count(n, locale)} large files are waiting for Back up now"

    const val NOTICE_TEXT = "They are too big for a backup in the background. Open Back up photos and tap Back up now."
}

/**
 * A selection ("Back up" on chosen files) that runs without the foreground. Its files are the user's own choice, so none is dropped in
 * silence; and it must not send a file that cannot finish in ten minutes again in every slice, for days. So the large-file rule counts its
 * cuts as for every run, and when what is left of the set can only go with the foreground the work is **ended** (parked): nothing is queued
 * again, the files stay waiting in the set, a notice and the set's card say that the app must be open, and opening the app (or Back up on
 * the card) starts it with the foreground. Pure, so the table is a unit test ([SelectedParkTest]).
 */
internal object SelectedPark {
    /** Before a slice: of the set's files this run may take none ([taken]) and leaves [leftOut] to a run with the foreground. */
    fun before(taken: Int, leftOut: Int): Boolean = taken == 0 && leftOut > 0

    /** After a slice Android ended: one that copied nothing and counted no cut would be the same slice again. */
    fun afterStop(next: SliceEnd.Next): Boolean = next == SliceEnd.Next.HOLD

    /** After a run that went through every file it took: the ones it left out still wait. */
    fun afterEnd(leftOut: Int): Boolean = leftOut > 0

    /** [state] with the work of [kind] marked as ended this way at [nowMs]. */
    fun parked(state: BackupWatchState, kind: String, nowMs: Long): BackupWatchState = state.copy(selectedParked = state.selectedParked + (kind to nowMs))

    /**
     * [state] without the mark of [kind] (null: of every kind), **and without the mark of any kind that has nothing waiting any more**
     * ([waits]): the work of one kind can copy what another kind was marked for (a run for the Wi-Fi requests takes every request's
     * files, a run for the mobile-data requests copies one of them later), and that mark would otherwise stay for ever with its notice.
     * The same object when there is nothing to take away.
     */
    fun cleared(state: BackupWatchState, kind: String?, waits: (String) -> Boolean = { true }): BackupWatchState {
        if (state.selectedParked.isEmpty()) return state
        if (kind == null) return state.copy(selectedParked = emptyMap())
        val kept = state.selectedParked.filterKeys { it != kind && waits(it) }
        return if (kept.size == state.selectedParked.size) state else state.copy(selectedParked = kept)
    }

    /**
     * The mark of [kind] (null: every kind) is taken away: that work runs with the foreground, has finished, was stopped, or was taken off
     * the list. True when no kind is marked any more, and the notice is then taken down by the caller.
     */
    fun clear(store: com.markfoundry.gallery.data.JsonFileState<BackupWatchState>, kind: String?, waits: (String) -> Boolean = { true }): Boolean {
        if (cleared(store.flow.value, kind, waits) !== store.flow.value) store.update { cleared(it, kind, waits) }
        return store.flow.value.selectedParked.isEmpty()
    }

    /** [clear] on the phone, with the notice. Blocking: off the main thread. */
    fun clearOnPhone(context: android.content.Context, kind: String?, waits: (String) -> Boolean = { true }) {
        val app = context.applicationContext
        if (clear(BackupWatch.store(app), kind, waits)) BackupAlertPoster.clearSelected(app)
    }
}

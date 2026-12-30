package com.markfoundry.gallery.backup

import com.markfoundry.gallery.domain.SizeFormat
import java.util.Locale

/**
 * What the backup says beyond its count, on the page and in a notice: files that have waited more than a day, and Android's daily limit.
 * Pure, so the rule of "too long" and the words are unit tests ([BackupTruthTest]).
 */
internal object BackupTruth {
    /** Files that have waited this long, with nothing copied in that time, are stale. */
    const val STALE_MS = 24 * 60 * 60_000L

    /** Android's daily limit is said on the page for this long after it was reached. */
    const val LIMIT_SAID_MS = 24 * 60 * 60_000L

    /** Since when files wait: the first time [pending] was seen above zero, kept until it is zero again. [prev]: what was remembered, 0 for nothing. */
    fun pendingSince(prev: Long, pending: Int, nowMs: Long): Long = when {
        pending <= 0 -> 0
        prev in 1..nowMs -> prev
        else -> nowMs
    }

    /** [pending] files have waited [STALE_MS] or more and no run copied a file in that time. */
    fun stale(state: BackupWatchState, pending: Int, nowMs: Long): Boolean {
        if (pending <= 0 || state.pendingSinceMs <= 0 || nowMs - state.pendingSinceMs < STALE_MS) return false
        return state.lastCopiedAtMs <= 0 || nowMs - state.lastCopiedAtMs >= STALE_MS
    }

    /** "1 file has waited more than a day", "1,234 files have waited more than a day". */
    fun waited(pending: Int, locale: Locale = Locale.getDefault()): String =
        if (pending == 1) "1 file has waited more than a day" else "${SizeFormat.count(pending, locale)} files have waited more than a day"

    /**
     * The lines under the page's status card. [running]: a run goes now (its progress says how it is doing, so "waited" is left out).
     * Every line that names "Back up now" is left out while a run goes: the card then shows only Stop. No line guesses why files wait: what
     * holds a backup back is the card below it ("Keep backups going"). [bigWaiting]: files left to a run with the foreground ([BigFiles.count]).
     */
    fun lines(state: BackupWatchState, pending: Int, running: Boolean, nowMs: Long, locale: Locale = Locale.getDefault(), bigWaiting: Int = 0): List<String> = buildList {
        if (running) return@buildList
        if (pending > 0 && BackupStops.holds(state.foregroundLimitAtMs, LIMIT_SAID_MS, nowMs)) add(DAILY_LIMIT)
        if (BackupStops.holds(state.errorAtMs, LIMIT_SAID_MS, nowMs)) add(ERROR)
        if (pending > 0 && BackupStops.holds(state.noProgressAtMs, BackupAutoRule.NO_PROGRESS_HOLD_MS, nowMs)) add(NO_PROGRESS)
        if (pending > 0 && bigWaiting > 0) add(BigFiles.line(minOf(bigWaiting, pending), locale))
        if (stale(state, pending, nowMs)) add(waited(pending, locale) + ".")
    }

    const val NO_PROGRESS = "The backup stopped going on by itself: ten minutes in the background copied nothing. Tap Back up now."

    const val DAILY_LIMIT = "Android's daily limit for long transfers was reached. The backup goes on in short turns. Tap Back up now to run it at full speed."

    const val ERROR = "The last backup was stopped by an error. Tap Back up now to try again."

    /**
     * What is remembered after a run that copied [copied] files. [nothingLeft]: it ended complete with nothing failed and nothing left.
     * [wholePlan]: the run was for everything the backup covers; a run for a few chosen files says nothing of what else waits.
     */
    fun afterRun(state: BackupWatchState, copied: Int, nothingLeft: Boolean, nowMs: Long, wholePlan: Boolean = true): BackupWatchState {
        if (!wholePlan) return state
        val s = if (copied > 0) state.copy(lastCopiedAtMs = nowMs, noProgressAtMs = 0) else state
        return if (nothingLeft) s.copy(pendingSinceMs = 0) else s
    }
}

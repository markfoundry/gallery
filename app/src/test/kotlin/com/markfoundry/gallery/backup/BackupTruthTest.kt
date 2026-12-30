package com.markfoundry.gallery.backup

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Back up page says beyond its count: files that have waited too long, and Android's daily limit. And when "too long" is. */
class BackupTruthTest {
    private val hour = 60 * 60_000L
    private val now = 1_800_000_000_000L

    @Test
    fun waitingIsCountedFromTheFirstTimeSomethingWasSeenPendingAndEndsWhenNothingIs() {
        assertEquals("first seen now", now, BackupTruth.pendingSince(0, pending = 3, nowMs = now))
        assertEquals("still pending: the first time stays", now - hour, BackupTruth.pendingSince(now - hour, pending = 5, nowMs = now))
        assertEquals("nothing pending: nothing waits", 0, BackupTruth.pendingSince(now - hour, pending = 0, nowMs = now))
        assertEquals("a time in the future (the clock went back) starts again", now, BackupTruth.pendingSince(now + hour, pending = 1, nowMs = now))
    }

    @Test
    fun filesAreStaleAfterADayWithNothingCopiedInThatDay() {
        fun stale(sinceAgo: Long, copiedAgo: Long?) = BackupTruth.stale(BackupWatchState(pendingSinceMs = now - sinceAgo, lastCopiedAtMs = copiedAgo?.let { now - it } ?: 0), pending = 4, nowMs = now)
        assertFalse(stale(23 * hour, null))
        assertTrue(stale(24 * hour, null))
        assertTrue(stale(72 * hour, 30 * hour))
        // A first backup of days that copies every night is going, not stale.
        assertFalse(stale(72 * hour, 5 * hour))
        assertFalse("nothing pending is never stale", BackupTruth.stale(BackupWatchState(pendingSinceMs = now - 99 * hour), pending = 0, nowMs = now))
        assertFalse("never seen pending", BackupTruth.stale(BackupWatchState(), pending = 4, nowMs = now))
    }

    @Test
    fun thePageSaysThatTheLastBackupWasStoppedByAnErrorForADayUnlessARunIsGoing() {
        val now = 1_800_000_000_000L
        val s = BackupWatchState(errorAtMs = now - 60_000)
        assertEquals(listOf(BackupTruth.ERROR), BackupTruth.lines(s, pending = 4, running = false, firstBlocker = null, nowMs = now, locale = Locale.UK))
        assertEquals("The last backup was stopped by an error. Tap Back up now to try again.", BackupTruth.ERROR)
        assertEquals("a run that is going is the next try", emptyList<String>(), BackupTruth.lines(s, 4, running = true, firstBlocker = null, nowMs = now, locale = Locale.UK))
        assertEquals("a day later it is old news", emptyList<String>(), BackupTruth.lines(s, 4, false, null, now + BackupTruth.LIMIT_SAID_MS, Locale.UK))
        assertEquals("no error, no line", emptyList<String>(), BackupTruth.lines(BackupWatchState(), 4, false, null, now, Locale.UK))
    }

    @Test
    fun aRunOfAFewChosenFilesSaysNothingOfWhatElseWaits() {
        val now = 1_800_000_000_000L
        val waiting = BackupWatchState(pendingSinceMs = now - 5)
        // It copied its files and has none left, and the library's other files still wait: only the time of the copy is remembered.
        assertEquals(waiting.copy(lastCopiedAtMs = now), BackupTruth.afterRun(waiting, copied = 3, nothingLeft = true, nowMs = now, wholePlan = false))
        assertEquals(waiting.copy(lastCopiedAtMs = now, pendingSinceMs = 0), BackupTruth.afterRun(waiting, copied = 3, nothingLeft = true, nowMs = now))
    }

    @Test
    fun thePageSaysWhatWaitsAndWhy() {
        val state = BackupWatchState(pendingSinceMs = now - 30 * hour)
        assertEquals(
            listOf("12 files have waited more than a day. Battery saver is on."),
            BackupTruth.lines(state, pending = 12, running = false, firstBlocker = "Battery saver is on", nowMs = now, locale = Locale.UK),
        )
        assertEquals(listOf("1 file has waited more than a day."), BackupTruth.lines(state, pending = 1, running = false, firstBlocker = null, nowMs = now, locale = Locale.UK))
        assertEquals("a run that is going says its own progress", emptyList<String>(), BackupTruth.lines(state, pending = 12, running = true, firstBlocker = null, nowMs = now, locale = Locale.UK))
        assertEquals(emptyList<String>(), BackupTruth.lines(BackupWatchState(), pending = 12, running = false, firstBlocker = null, nowMs = now, locale = Locale.UK))
    }

    @Test
    fun androidsDailyLimitIsSaidForADayWhileFilesAreLeft() {
        val limited = BackupWatchState(foregroundLimitAtMs = now - 2 * hour)
        val line = "Android's daily limit for long transfers was reached. The backup goes on in short turns. Tap Back up now to run it at full speed."
        assertEquals(listOf(line), BackupTruth.lines(limited, pending = 40, running = false, firstBlocker = null, nowMs = now, locale = Locale.UK))
        assertEquals("also while a slice runs", listOf(line), BackupTruth.lines(limited, pending = 40, running = true, firstBlocker = null, nowMs = now, locale = Locale.UK))
        assertEquals("a day later it is over", emptyList<String>(), BackupTruth.lines(limited.copy(foregroundLimitAtMs = now - 24 * hour), pending = 40, running = false, firstBlocker = null, nowMs = now, locale = Locale.UK))
        assertEquals("nothing left, nothing to say", emptyList<String>(), BackupTruth.lines(limited, pending = 0, running = false, firstBlocker = null, nowMs = now, locale = Locale.UK))
    }

    @Test
    fun aRunsEndUpdatesWhatIsRemembered() {
        val before = BackupWatchState(pendingSinceMs = now - 50 * hour, lastCopiedAtMs = now - 40 * hour)
        assertEquals("copied some, some left", before.copy(lastCopiedAtMs = now), BackupTruth.afterRun(before, copied = 3, nothingLeft = false, nowMs = now))
        assertEquals("all done: nothing waits", before.copy(lastCopiedAtMs = now, pendingSinceMs = 0), BackupTruth.afterRun(before, copied = 3, nothingLeft = true, nowMs = now))
        assertEquals("copied nothing: nothing changes", before, BackupTruth.afterRun(before, copied = 0, nothingLeft = false, nowMs = now))
    }

    @Test
    fun theWordsHaveNoDash() {
        val all = BackupTruth.lines(BackupWatchState(pendingSinceMs = now - 30 * hour, foregroundLimitAtMs = now - hour), 5, false, "Battery saver is on", now, Locale.UK)
        assertEquals(2, all.size)
        for (w in all) assertFalse(w, '—' in w || '–' in w)
    }
}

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
        assertEquals(listOf(BackupTruth.ERROR), BackupTruth.lines(s, pending = 4, running = false, nowMs = now, locale = Locale.UK))
        assertEquals("The last backup was stopped by an error. Tap Back up now to try again.", BackupTruth.ERROR)
        assertEquals("a run that is going is the next try", emptyList<String>(), BackupTruth.lines(s, 4, running = true, nowMs = now, locale = Locale.UK))
        assertEquals("a day later it is old news", emptyList<String>(), BackupTruth.lines(s, 4, false, now + BackupTruth.LIMIT_SAID_MS, Locale.UK))
        assertEquals("no error, no line", emptyList<String>(), BackupTruth.lines(BackupWatchState(), 4, false, now, Locale.UK))
    }

    @Test
    fun aRunOfAFewChosenFilesSaysNothingOfWhatElseWaits() {
        val now = 1_800_000_000_000L
        val waiting = BackupWatchState(pendingSinceMs = now - 5)
        // It copied its files and has none left, and the library's other files still wait: only the time of the copy is remembered.
        // It copied its files and has none left, and the library's other files still wait: nothing is remembered of it, not even the copy, or a
        // few chosen files a day would hide for ever that the library's backup has gone stale.
        assertEquals(waiting, BackupTruth.afterRun(waiting, copied = 3, nothingLeft = true, nowMs = now, wholePlan = false))
        assertTrue(BackupTruth.stale(BackupTruth.afterRun(waiting.copy(pendingSinceMs = now - 30 * hour), 3, true, now, wholePlan = false), pending = 9, nowMs = now))
        assertEquals(waiting.copy(lastCopiedAtMs = now, pendingSinceMs = 0), BackupTruth.afterRun(waiting, copied = 3, nothingLeft = true, nowMs = now))
    }

    @Test
    fun thePageSaysWhatWaitsAndWhy() {
        val state = BackupWatchState(pendingSinceMs = now - 30 * hour)
        // No reason is guessed: what holds a backup back is the card below the line.
        assertEquals(listOf("12 files have waited more than a day."), BackupTruth.lines(state, pending = 12, running = false, nowMs = now, locale = Locale.UK))
        assertEquals(listOf("1 file has waited more than a day."), BackupTruth.lines(state, pending = 1, running = false, nowMs = now, locale = Locale.UK))
        assertEquals("a run that is going says its own progress", emptyList<String>(), BackupTruth.lines(state, pending = 12, running = true, nowMs = now, locale = Locale.UK))
        assertEquals(emptyList<String>(), BackupTruth.lines(BackupWatchState(), pending = 12, running = false, nowMs = now, locale = Locale.UK))
    }

    @Test
    fun androidsDailyLimitIsSaidForADayWhileFilesAreLeft() {
        val limited = BackupWatchState(foregroundLimitAtMs = now - 2 * hour)
        val line = "Android's daily limit for long transfers was reached. The backup goes on in short turns. Tap Back up now to run it at full speed."
        assertEquals(listOf(line), BackupTruth.lines(limited, pending = 40, running = false, nowMs = now, locale = Locale.UK))
        assertEquals("not while a run goes: the card then shows Stop, and no Back up now to tap", emptyList<String>(), BackupTruth.lines(limited, pending = 40, running = true, nowMs = now, locale = Locale.UK))
        assertEquals("a day later it is over", emptyList<String>(), BackupTruth.lines(limited.copy(foregroundLimitAtMs = now - 24 * hour), pending = 40, running = false, nowMs = now, locale = Locale.UK))
        assertEquals("nothing left, nothing to say", emptyList<String>(), BackupTruth.lines(limited, pending = 0, running = false, nowMs = now, locale = Locale.UK))
    }

    @Test
    fun largeFilesLeftToARunWithTheForegroundAndASliceThatCopiedNothingAreSaid() {
        val held = BackupWatchState(noProgressAtMs = now - hour)
        assertEquals(listOf(BackupTruth.NO_PROGRESS), BackupTruth.lines(held, pending = 3, running = false, nowMs = now, locale = Locale.UK))
        assertEquals("six hours later the automatic backup looks again", emptyList<String>(), BackupTruth.lines(held, 3, false, now + 5 * hour, Locale.UK))
        assertEquals(emptyList<String>(), BackupTruth.lines(held, 3, running = true, nowMs = now, locale = Locale.UK))
        val big = BackupTruth.lines(BackupWatchState(), pending = 40, running = false, nowMs = now, locale = Locale.UK, bigWaiting = 3)
        assertEquals(1, big.size)
        assertTrue(big[0], big[0].startsWith("3 large files need Back up now or Unrestricted battery use."))
        assertTrue(BigFiles.line(1, Locale.UK).startsWith("1 large file needs Back up now or Unrestricted battery use."))
        assertEquals("", BigFiles.line(0, Locale.UK))
        assertEquals("a copy ends the hold", 0L, BackupTruth.afterRun(held, copied = 1, nothingLeft = false, nowMs = now).noProgressAtMs)
    }

    @Test
    fun theLargeFilesLineIsSaidOnlyWhileTheAppStartsRunsThatGetNoForeground() {
        val s = BackupWatchState()
        assertEquals(1, BackupTruth.lines(s, 40, false, now, Locale.UK, bigWaiting = 3, autoOn = true, unrestricted = false).size)
        assertEquals("battery use is Unrestricted: an automatic run takes them", emptyList<String>(), BackupTruth.lines(s, 40, false, now, Locale.UK, bigWaiting = 3, autoOn = true, unrestricted = true))
        assertEquals("the automatic backup is off: every run is a press", emptyList<String>(), BackupTruth.lines(s, 40, false, now, Locale.UK, bigWaiting = 3, autoOn = false, unrestricted = false))
        assertFalse("the hold exists for turns shorter than ten minutes too", "ten minutes" in BackupTruth.NO_PROGRESS)
    }

    @Test
    fun aStopSaysOnThePageThatTheAutomaticBackupWaits() {
        val stopped = BackupWatchState(userStopAtMs = now - hour)
        assertEquals(listOf(BackupTruth.STOPPED), BackupTruth.lines(stopped, pending = 4, running = false, nowMs = now, locale = Locale.UK))
        assertTrue(BackupTruth.STOPPED.startsWith("You stopped the backup, so it does not start by itself for a day."))
        assertEquals("a day later it starts again", emptyList<String>(), BackupTruth.lines(stopped, 4, false, now + 23 * hour, Locale.UK))
        assertEquals("with the automatic backup off there is nothing that waits", emptyList<String>(), BackupTruth.lines(stopped, 4, false, now, Locale.UK, autoOn = false))
        assertEquals(emptyList<String>(), BackupTruth.lines(stopped, 0, false, now, Locale.UK))
    }

    @Test
    fun largeFilesThatWaitADayAreStaleOnTheirOwnCountWhateverElseWasCopied() {
        var s = BackupTruth.saw(BackupWatchState(), pending = 9, big = 2, nowMs = now)
        assertEquals(now, s.bigSinceMs)
        assertEquals(now, s.pendingSinceMs)
        assertTrue("nothing changed: the same object, so nothing is written", BackupTruth.saw(s, 9, 2, now + hour) === s)
        // New photos are copied every night: the backup as a whole is not stale, and the two large files still have not gone.
        s = s.copy(lastCopiedAtMs = now + 23 * hour)
        assertFalse(BackupTruth.stale(s, 9, now + 24 * hour))
        assertFalse(BackupTruth.bigStale(s, 2, now + 24 * hour - 1))
        assertTrue(BackupTruth.bigStale(s, 2, now + 24 * hour))
        assertFalse(BackupTruth.bigStale(s, 0, now + 24 * hour))
        assertEquals("none waits any more: the clock ends", 0L, BackupTruth.saw(s, 9, 0, now + 25 * hour).bigSinceMs)
    }

    @Test
    fun thePageSaysOnceThatTheAutomaticBackupIsOnUntilItWasToldOrDismissed() {
        assertTrue(BackupTruth.showsAutoOn(BackupWatchState(), autoOn = true))
        assertFalse(BackupTruth.showsAutoOn(BackupWatchState(autoToldAtMs = 5), autoOn = true))
        assertFalse(BackupTruth.showsAutoOn(BackupWatchState(), autoOn = false))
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
        val all = BackupTruth.lines(BackupWatchState(pendingSinceMs = now - 30 * hour, foregroundLimitAtMs = now - hour, errorAtMs = now - hour, noProgressAtMs = now - hour, userStopAtMs = now - hour), 5, false, now, Locale.UK, bigWaiting = 2)
        assertEquals(6, all.size)
        for (w in all) assertFalse(w, '—' in w || '–' in w)
    }
}

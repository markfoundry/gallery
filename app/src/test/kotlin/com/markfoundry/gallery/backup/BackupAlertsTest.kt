package com.markfoundry.gallery.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the backup tells the user when its page is not on screen: the words, and that it never becomes a stream of notices. */
class BackupAlertsTest {
    private val hour = 60 * 60_000L

    @Test
    fun theDailyLimitIsSaidInTheWordsTheOwnerChose() {
        val a = BackupAlerts.timeLimit()
        assertEquals(BackupAlert.Kind.TIME_LIMIT, a.kind)
        assertEquals("Backup paused by Android after 6 hours", a.title)
        assertEquals("It continues on its own.", a.text)
    }

    @Test
    fun theSameKindIsSaidOnceADay() {
        val t0 = 1_000_000_000L
        var state = BackupWatchState()
        assertTrue("never said before", BackupAlerts.mayPost(BackupAlert.Kind.TIME_LIMIT, state, t0))
        state = BackupAlerts.posted(BackupAlert.Kind.TIME_LIMIT, state, t0)
        assertFalse("an hour later", BackupAlerts.mayPost(BackupAlert.Kind.TIME_LIMIT, state, t0 + hour))
        assertFalse("just under a day", BackupAlerts.mayPost(BackupAlert.Kind.TIME_LIMIT, state, t0 + 24 * hour - 1))
        assertTrue("a day later", BackupAlerts.mayPost(BackupAlert.Kind.TIME_LIMIT, state, t0 + 24 * hour))
        // A clock that was set back does not silence it for good.
        assertTrue(BackupAlerts.mayPost(BackupAlert.Kind.TIME_LIMIT, state, t0 - hour))
    }

    @Test
    fun everyNoticeUsesTheOneIdSoANewOneReplacesTheOld() {
        // One id for all kinds: two notices never stack (NotificationIdsTest holds it apart from every other notice).
        assertEquals(4130, BackupAlerts.NOTIFICATION_ID)
        assertTrue(BackupAlerts.CHANNEL_ID != BackupNotices.CHANNEL_ID)
    }

    @Test
    fun theWordsHaveNoDashAndNameNoFile() {
        val words = listOf(BackupAlerts.timeLimit()).flatMap { listOf(it.title, it.text) } + BackupAlerts.CHANNEL_NAME + BackupAlerts.CHANNEL_DESCRIPTION
        for (w in words) {
            assertFalse(w, '\u2014' in w || '\u2013' in w)
            assertFalse(w, Regex("""\.(jpg|jpeg|heic|mp4|png)\b""", RegexOption.IGNORE_CASE).containsMatchIn(w))
        }
    }
}

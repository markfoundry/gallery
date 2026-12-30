package com.markfoundry.gallery.backup.cloud.restore

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.SourceScan
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreState
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The restore's notifications: counts only (safe on the lock screen), an end only when no screen shows it, and never for the user's own Stop. */
class RestoreNoticesTest {
    private val l = Locale.US

    @Test
    fun beforeTheCountIsKnownItIsGettingReady() {
        val n = RestoreNotices.progress(null, l)
        assertEquals("Restoring photos", n.title)
        assertEquals("Getting ready", n.text)
        assertTrue(n.indeterminate)
        assertTrue(RestoreNotices.progress(RestoreState(RestoreStatus.GOING), l).indeterminate)
    }

    @Test
    fun aPauseForTheNetworkSaysWhatWentAway() {
        val wifi = RestoreNotices.end(RestoreState(RestoreStatus.PAUSED_NETWORK, total = 9, restored = 3), l).text
        assertTrue(wifi, wifi.startsWith("Paused: the Wi-Fi went away. 6 left."))
        val any = RestoreNotices.end(RestoreState(RestoreStatus.PAUSED_NETWORK, total = 9, restored = 3, allowMetered = true), l).text
        assertTrue("mobile data was allowed: not the Wi-Fi: $any", any.startsWith("Paused: the connection went away. 6 left."))
    }

    @Test
    fun everyItemLookedAtCountsAndTheBytesNeverRunPast() {
        val s = RestoreState(
            RestoreStatus.GOING, total = 120, restored = 30, alreadyHere = 2, inTrash = 1, failed = mapOf(RestoreWhy.DAMAGED to 1),
            bytesTotal = 3_400_000_000, bytesDone = 1_100_000_000,
        )
        val n = RestoreNotices.progress(s, l)
        assertEquals("34 of 120, 1.1 GB of 3.4 GB", n.text)
        assertEquals(34, n.done)
        assertEquals(120, n.total)
        assertFalse(n.indeterminate)
        assertEquals("5 of 5, 50 B of 50 B", RestoreNotices.progress(RestoreState(RestoreStatus.GOING, total = 5, restored = 9, bytesTotal = 50, bytesDone = 99), l).text)
        assertEquals("no bytes known: the count alone", "1 of 2", RestoreNotices.progress(RestoreState(RestoreStatus.GOING, total = 2, restored = 1), l).text)
    }

    @Test
    fun anEndIsToldOnlyAwayFromTheScreenAndNeverForTheUsersStop() {
        for (status in RestoreStatus.entries) {
            assertFalse("$status on screen: the card says it", RestoreNotices.endWanted(status, appVisible = true))
            val wanted = status !in setOf(RestoreStatus.STOPPED, RestoreStatus.GOING, RestoreStatus.IDLE)
            assertEquals("$status away from the screen", wanted, RestoreNotices.endWanted(status, appVisible = false))
        }
    }

    @Test
    fun theEndSaysHowItEndedWithCountsOnly() {
        val done = RestoreNotices.end(RestoreState(RestoreStatus.DONE, total = 10, restored = 7, alreadyHere = 2, failed = mapOf(RestoreWhy.MISSING to 1)), l)
        assertEquals("Restore done", done.title)
        assertEquals("Restored 7. 2 were already on this phone. 1 could not be restored.", done.text)
        assertEquals("Restored 1. 1 was already on this phone.", RestoreNotices.end(RestoreState(RestoreStatus.DONE, total = 2, restored = 1, alreadyHere = 1), l).text)
        assertEquals(
            "a file the phone would not date is restored all the same, and said",
            "Restored 3. The original date of 2 could not be kept.",
            RestoreNotices.end(RestoreState(RestoreStatus.DONE, total = 3, restored = 3, datesNotKept = 2), l).text,
        )
        val paused = RestoreNotices.end(RestoreState(RestoreStatus.PAUSED_SYSTEM, total = 120, restored = 34), l)
        assertEquals("Restore paused", paused.title)
        assertEquals("Paused by Android. 86 left. Open ${AppInfo.NAME} to continue.", paused.text)
        assertTrue(RestoreNotices.end(RestoreState(RestoreStatus.PAUSED_BACKUP, total = 3), l).text.startsWith("Paused: a backup is going."))
        assertTrue(RestoreNotices.end(RestoreState(RestoreStatus.CANNOT_TELL, total = 3), l).text.startsWith("Paused: this phone cannot tell now what is on it."))
        val room = RestoreNotices.end(RestoreState(RestoreStatus.NO_ROOM, total = 3, needBytes = 640_000_000), l)
        assertEquals("Restore stopped", room.title)
        assertTrue(room.text, room.text.contains("640 MB more"))
        for (status in RestoreStatus.entries) {
            val n = RestoreNotices.end(RestoreState(status, total = 3, restored = 1), l)
            assertFalse("$status: no name, ever", n.text.contains("IMG") || n.text.contains("DCIM"))
            assertFalse("$status: no em dash", n.text.contains('—') || n.title.contains('—'))
        }
    }

    @Test
    fun theAppIsNamedOnlyThroughAppInfo() {
        val code = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/restore/RestoreNotices.kt" }.second)
        assertTrue(code.contains("\${AppInfo.NAME}"))
        assertFalse("the app's name is never written out", code.contains("\"" + AppInfo.NAME) || code.contains(" " + AppInfo.NAME + "."))
    }
}

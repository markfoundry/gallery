package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreCheck
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreNetwork
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreRefusal
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreState
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreTextTest {
    private val uk = Locale.UK

    @Test
    fun theSheetTitleCountsWhatWasChosenAndSaysHowBig() {
        assertEquals("Restore 120 photos and videos (3.4 GB)", RestoreText.title(100, 20, 3_400_000_000, uk))
        assertEquals("Restore 1 photo (3.1 MB)", RestoreText.title(1, 0, 3_100_000, uk))
        assertEquals("Restore 12 photos (40.0 MB)", RestoreText.title(12, 0, 40_000_000, uk))
        assertEquals("Restore 1 video (48.0 MB)", RestoreText.title(0, 1, 48_000_000, uk))
        assertEquals("Restore 3 videos (140 MB)", RestoreText.title(0, 3, 140_000_000, uk))
        assertEquals("Restore 1,200 photos (3.4 GB)", RestoreText.title(1200, 0, 3_400_000_000, uk))
        assertEquals("Restore 2 photos", RestoreText.title(2, 0, 0, uk))
    }

    @Test
    fun theRoomAndTheMobileDataLinesNameTheSizes() {
        assertEquals("Needs 3.4 GB. 21.0 GB free.", RestoreText.needs(3_400_000_000, 21_000_000_000, uk))
        assertEquals("Needs 3.4 GB, 1.2 GB free. Choose fewer, or free up space first.", RestoreText.noRoom(3_400_000_000, 1_200_000_000, uk))
        assertEquals("Use mobile data for this restore (about 3.4 GB)", RestoreText.mobileData(3_400_000_000, uk))
        assertEquals("Use mobile data for this restore", RestoreText.mobileData(0, uk))
        assertEquals("6 of these are already on this phone and are left out.", RestoreText.alreadyHereOfChosen(6, uk))
        assertEquals("1 of these is already on this phone and is left out.", RestoreText.alreadyHereOfChosen(1, uk))
    }

    @Test
    fun everyRefusalHasItsOwnWords() {
        val check = RestoreCheck(photos = 10, videos = 0, bytes = 3_400_000_000, freeBytes = 1_200_000_000)
        val words = RestoreRefusal.entries.associateWith { RestoreText.refusal(it, check, uk) }
        assertEquals("Allow access to all photos first, so the app can tell what is on this phone already.", words[RestoreRefusal.PARTIAL_ACCESS])
        assertEquals("Allow photo locations first, so photos are compared as the camera saved them.", words[RestoreRefusal.NO_LOCATION_ACCESS])
        assertEquals("Needs 3.4 GB, 1.2 GB free. Choose fewer, or free up space first.", words[RestoreRefusal.NO_ROOM])
        assertEquals("A backup is going. Stop it, or wait until it ends.", words[RestoreRefusal.BACKUP_RUNNING])
        assertEquals("A restore is going already. Its card shows how far it is.", words[RestoreRefusal.RESTORE_RUNNING])
        assertEquals("Restore cannot be used right now. Restart the app and try again.", words[RestoreRefusal.UNAVAILABLE])
        assertEquals(RestoreRefusal.entries.size, words.values.toSet().size)
    }

    @Test
    fun theProgressDropsTheUnitWhenBothSidesShareIt() {
        assertEquals("1.1 of 3.4 GB", RestoreText.progressOf(1_100_000_000, 3_400_000_000, uk))
        assertEquals("640 MB of 3.4 GB", RestoreText.progressOf(640_000_000, 3_400_000_000, uk))
        assertEquals("0 B of 12.0 MB", RestoreText.progressOf(0, 12_000_000, uk))
        assertEquals("Restoring 34 of 120 (1.1 of 3.4 GB)", RestoreText.going(RestoreState(RestoreStatus.GOING, total = 120, restored = 34, bytesTotal = 3_400_000_000, bytesDone = 1_100_000_000), uk))
        assertEquals("Restoring 34 of 1,200", RestoreText.going(RestoreState(RestoreStatus.GOING, total = 1200, restored = 34), uk))
    }

    @Test
    fun aPauseSaysWhyAndHowManyAreLeft() {
        val state = RestoreState(RestoreStatus.PAUSED_NETWORK, total = 120, restored = 30, alreadyHere = 4)
        assertEquals("Paused: the Wi-Fi went away. 86 left.", RestoreText.pausedNetwork(state, uk))
        assertEquals("Paused: the connection went away. 86 left.", RestoreText.pausedNetwork(state.copy(allowMetered = true), uk))
        assertEquals("Paused: Android allows long transfers about 6 hours a day, or the app was closed. 86 left.", RestoreText.pausedSystem(state, uk))
        assertEquals("Paused: a backup got in first. Tap Continue when it is done. 86 left.", RestoreText.pausedBackup(state, uk))
        assertEquals(
            "Paused: the phone did not answer, or access to photos or their locations changed. Tap Continue to try again. 86 left.",
            RestoreText.cannotTell(state, uk),
        )
    }

    @Test
    fun aStopSaysWhatItNeedsOrWhatWasDone() {
        assertEquals("Stopped: this phone needs 640 MB more for the next file.", RestoreText.noRoomStopped(640_000_000, uk))
        assertEquals("Stopped: this phone needs more free space for the next file.", RestoreText.noRoomStopped(0, uk))
        assertEquals("The original date of 1 could not be kept.", RestoreText.datesNotKept(1, uk))
        assertEquals("The original date of 1,200 could not be kept.", RestoreText.datesNotKept(1200, uk))
        assertEquals("Stopped. Restored 34 of 120.", RestoreText.stopped(RestoreState(RestoreStatus.STOPPED, total = 120, restored = 34), uk))
        val refused = RestoreState(RestoreStatus.REFUSED, total = 120, restored = 34, refused = CloudWhy.NOT_ALLOWED)
        assertEquals("Stopped. " + CloudLibraryText.refusedTitle(CloudWhy.NOT_ALLOWED) + ". 86 left.", RestoreText.refused(CloudWhy.NOT_ALLOWED, refused, uk))
        assertEquals("Stopped. The cloud cannot be used now. 86 left.", RestoreText.refused(null, refused, uk))
        // A saved queue that could not be read has no count: how many are left is not said, and never "0 left".
        assertEquals("Stopped. The cloud cannot be used now.", RestoreText.refused(null, RestoreState(RestoreStatus.REFUSED), uk))
        assertEquals("Stopped. This cloud's answers cannot be used to restore files. 86 left.", RestoreText.badAnswers(refused, uk))
    }

    @Test
    fun theEndCountsWhatWasRestoredAndWhatWasAlreadyHere() {
        assertEquals("Restored 114. 6 were already on this phone.", RestoreText.done(RestoreState(RestoreStatus.DONE, total = 120, restored = 114, alreadyHere = 6), uk))
        assertEquals("Restored 119. 1 was already on this phone.", RestoreText.done(RestoreState(RestoreStatus.DONE, total = 120, restored = 119, alreadyHere = 1), uk))
        assertEquals("Restored 120.", RestoreText.done(RestoreState(RestoreStatus.DONE, total = 120, restored = 120), uk))
        assertEquals("Nothing was restored. 6 were already on this phone.", RestoreText.done(RestoreState(RestoreStatus.DONE, total = 6, alreadyHere = 6), uk))
        assertEquals("Nothing was restored.", RestoreText.done(RestoreState(RestoreStatus.DONE), uk))
    }

    @Test
    fun aPartialFailureSaysHowManyAndWhy() {
        val state = RestoreState(
            RestoreStatus.DONE, total = 120, restored = 110, alreadyHere = 6,
            failed = mapOf(RestoreWhy.NOT_WRITTEN to 1, RestoreWhy.DAMAGED to 2, RestoreWhy.MISSING to 1),
        )
        assertEquals(
            "Restored 110, 6 already on this phone. 4 could not be restored: 2 are damaged in the cloud, 1 is missing, 1 could not be written.",
            RestoreText.done(state, uk),
        )
        assertEquals("Restored 118. 2 could not be restored: 2 are missing.", RestoreText.done(RestoreState(RestoreStatus.DONE, total = 120, restored = 118, failed = mapOf(RestoreWhy.MISSING to 2)), uk))
        assertEquals("1 is damaged in the cloud", RestoreText.reasons(mapOf(RestoreWhy.DAMAGED to 1, RestoreWhy.MISSING to 0), uk))
        assertEquals("", RestoreText.reasons(emptyMap(), uk))
        // Deleted on purpose is said as that, in plain words, and never as missing.
        assertEquals("1 is missing, 2 were deleted from the cloud", RestoreText.reasons(mapOf(RestoreWhy.DELETED_FROM_BACKUP to 2, RestoreWhy.MISSING to 1), uk))
        assertEquals("1 was deleted from the cloud", RestoreText.reasons(mapOf(RestoreWhy.DELETED_FROM_BACKUP to 1), uk))
    }

    @Test
    fun theLiveRegionSpeaksEveryTenPercentWhileGoingAndTheHeadlineOtherwise() {
        fun going(done: Long) = RestoreState(RestoreStatus.GOING, total = 100, restored = 1, bytesTotal = 100, bytesDone = done)
        assertEquals("Restoring, 0 percent", RestoreText.spoken(going(0), "x"))
        assertEquals("Restoring, 30 percent", RestoreText.spoken(going(30), "x"))
        assertEquals("the percent does not change inside a ten", RestoreText.spoken(going(30), "a"), RestoreText.spoken(going(39), "b"))
        assertNotEquals(RestoreText.spoken(going(39), "a"), RestoreText.spoken(going(40), "a"))
        assertEquals("Restoring, 100 percent", RestoreText.spoken(going(100), "x"))
        assertEquals("Paused: the Wi-Fi went away. 1 left.", RestoreText.spoken(RestoreState(RestoreStatus.PAUSED_NETWORK), "Paused: the Wi-Fi went away. 1 left."))
    }

    @Test
    fun thePercentIsByBytesWhenTheTotalIsKnownAndByItemsOtherwise() {
        assertEquals(32, RestoreText.percent(RestoreState(RestoreStatus.GOING, total = 120, bytesTotal = 3_400_000_000, bytesDone = 1_100_000_000)))
        assertEquals(100, RestoreText.percent(RestoreState(RestoreStatus.GOING, total = 120, bytesTotal = 100, bytesDone = 500)))
        assertEquals(0, RestoreText.percent(RestoreState(RestoreStatus.GOING, total = 120, bytesTotal = 100, bytesDone = -5)))
        assertEquals(25, RestoreText.percent(RestoreState(RestoreStatus.GOING, total = 100, restored = 20, alreadyHere = 5)))
        assertEquals(0, RestoreText.percent(RestoreState(RestoreStatus.GOING)))
        assertTrue(RestoreText.percent(RestoreState(RestoreStatus.GOING, total = 4, restored = 1, failed = mapOf(RestoreWhy.DAMAGED to 1))) == 50)
    }

    /** Restore and Continue queue work only on a network the restore may use (the queue's networkNow); otherwise these words, and nothing is queued. */
    @Test
    fun theNetworkRuleAtATapAndItsWords() {
        for (start in listOf(true, false)) assertEquals(null, RestoreText.network(null, atStart = start))
        assertEquals(RestoreText.ON_MOBILE_DATA, RestoreText.network(RestoreNetwork.NEEDS_UNMETERED, atStart = true))
        assertEquals(RestoreText.CONTINUE_ON_MOBILE_DATA, RestoreText.network(RestoreNetwork.NEEDS_UNMETERED, atStart = false))
        assertEquals(RestoreText.OFFLINE_NOW, RestoreText.network(RestoreNetwork.OFFLINE, atStart = true))
        assertEquals(RestoreText.CONTINUE_OFFLINE, RestoreText.network(RestoreNetwork.OFFLINE, atStart = false))
        assertTrue(RestoreText.ON_MOBILE_DATA, "Use mobile data for this restore" in RestoreText.ON_MOBILE_DATA && "Nothing was queued" in RestoreText.ON_MOBILE_DATA)
    }

    /** A destination that does not open as the run would open it is said in the sheet, in the backup's words; nothing is queued. */
    @Test
    fun aRestoreThatCannotBeginSaysWhy() {
        assertEquals(CloudLibraryText.refusedTitle(CloudWhy.NO_SECRETS) + ". Nothing was queued.", RestoreText.cannotBegin(CloudWhy.NO_SECRETS))
        assertEquals(RestoreText.SETTINGS_UNREADABLE, RestoreText.cannotBegin(null))
        for (why in CloudWhy.entries) assertTrue(why.name, RestoreText.cannotBegin(why).endsWith("Nothing was queued."))
    }
}

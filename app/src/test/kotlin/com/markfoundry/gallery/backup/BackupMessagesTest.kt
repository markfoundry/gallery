package com.markfoundry.gallery.backup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupResult
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupMessagesTest {
    private fun result(end: BackupEnd, copied: Int = 0, failed: Int = 0, remaining: Int = 0) = BackupResult(end, copied, 0, failed, 0, remaining)

    private fun say(end: BackupEnd, copied: Int = 0, failed: Int = 0) =
        BackupMessages.finish(result(end, copied, failed), "Backup drive", Locale.US)

    @Test
    fun aCleanRunNeedsNoMessage() {
        assertNull(say(BackupEnd.Complete, copied = 10))
    }

    @Test
    fun failuresAreCounted() {
        assertEquals(BackupMessage(BackupMessage.Tone.WARNING, "1 file could not be copied", "It is still in the not-backed-up count. Back up again to try it once more."), say(BackupEnd.Complete, copied = 9, failed = 1))
        assertEquals("3 files could not be copied", say(BackupEnd.Complete, failed = 3)!!.title)
    }

    @Test
    fun notEnoughRoomSaysBothNumbers() {
        val m = BackupMessages.finish(result(BackupEnd.Refused(12_400_000_000, 3_100_000_000)), "Backup drive", Locale.US)!!
        assertEquals(BackupMessage.Tone.ERROR, m.tone)
        assertEquals("Not enough room on Backup drive", m.title)
        assertEquals("This backup needs 12.4 GB and the drive has 3.1 GB free. Choose fewer folders or free up space on the drive.", m.body)
    }

    @Test
    fun aFullDriveSaysWhatWasCopied() {
        val m = say(BackupEnd.DriveFull, copied = 40)!!
        assertEquals("Backup drive is full", m.title)
        assertEquals("40 files were copied before it filled up. Free up space on the drive and back up again to go on.", m.body)
    }

    @Test
    fun aDisconnectedDriveKeepsWhatWasDone() {
        val m = say(BackupEnd.Unavailable, copied = 1)!!
        assertEquals("Backup drive was disconnected", m.title)
        assertEquals("1 file was copied before it stopped. Plug it back in and back up again to go on. Nothing was lost.", m.body)
    }

    @Test
    fun aDisconnectedDriveWithNothingCopiedYet() {
        assertEquals("Plug it back in and try again.", say(BackupEnd.Unavailable)!!.body)
    }

    @Test
    fun aTakenBackGrantAsksToChooseAgain() {
        val m = say(BackupEnd.NoAccess)!!
        assertEquals("${AppInfo.NAME} can no longer write to Backup drive", m.title)
        assertEquals("Android took the permission back. Choose the folder or drive again.", m.body)
    }

    @Test
    fun stoppedSaysItGoesOn() {
        val m = say(BackupEnd.Stopped, copied = 12)!!
        assertEquals(BackupMessage.Tone.INFO, m.tone)
        assertEquals("Stopped", m.title)
        assertEquals("12 files were copied. Back up again to go on from there.", m.body)
    }

    @Test
    fun stoppedBeforeAnythingWasCopied() {
        assertEquals("Back up again whenever you like.", say(BackupEnd.Stopped)!!.body)
    }

    @Test
    fun aMissingNameStillReads() {
        assertEquals("Not enough room on the drive", BackupMessages.finish(result(BackupEnd.Refused(2, 1)), "", Locale.US)!!.title)
    }

    @Test
    fun aFileTooBigForTheDriveSaysSoAndSaysTheRestWasCopied() {
        val m = BackupMessages.finish(BackupResult(BackupEnd.Complete, 5, 0, 0, 0, 0, skipped = 1), "Backup drive", Locale.US)!!
        assertEquals("1 file is too big for this drive", m.title)
        assertEquals(true, "FAT32" in m.body && "Everything else was copied" in m.body)
        assertEquals("3 files are too big for this drive", BackupMessages.finish(BackupResult(BackupEnd.Complete, 0, 0, 0, 0, 0, skipped = 3), "d", Locale.US)!!.title)
        val both = BackupMessages.finish(BackupResult(BackupEnd.Complete, 5, 0, 2, 0, 0, skipped = 1), "d", Locale.US)!!
        assertEquals("2 files could not be copied", both.title)
        assertEquals(true, "FAT32" in both.body)
    }

    @Test
    fun aFileTooBigForABucketDoesNotTalkAboutADriveOrFat32() {
        val one = BackupMessages.finish(BackupResult(BackupEnd.Complete, 5, 0, 0, 0, 0, skipped = 1), "bucket", Locale.US, cloud = true)!!
        assertEquals("1 file is too big for the cloud", one.title)
        assertFalse(one.body, "FAT32" in one.body || "drive" in one.body)
        assertEquals("3 files are too big for the cloud", BackupMessages.finish(BackupResult(BackupEnd.Complete, 0, 0, 0, 0, 0, skipped = 3), "bucket", Locale.US, cloud = true)!!.title)
        val both = BackupMessages.finish(BackupResult(BackupEnd.Complete, 5, 0, 2, 0, 0, skipped = 1), "bucket", Locale.US, cloud = true)!!
        assertFalse(both.body, "FAT32" in both.body)
        val oneFailed = BackupMessages.finish(BackupResult(BackupEnd.Complete, 5, 0, 1, 0, 0, skipped = 1), "bucket", Locale.US, cloud = true)!!
        assertFalse(oneFailed.body, "FAT32" in oneFailed.body)
        assertTrue(oneFailed.body, "604 GB" in oneFailed.body && "9,000 parts" in oneFailed.body && "500 GB" !in oneFailed.body && "limit of the app's and not of your cloud" in oneFailed.body)
    }

    @Test
    fun anUnfinishedVaultImportHasItsOwnWords() {
        val m = say(BackupEnd.Held)!!
        assertEquals("Finish adding to the Vault first", m.title)
        assertEquals(BackupMessage.Tone.WARNING, m.tone)
    }

    @Test
    fun whatTheBucketsOwnListNamesAndTheBucketLacksIsSaidOnEveryRunNotOnlyOnABadOne() {
        val clean = BackupMessages.finish(BackupResult(BackupEnd.Complete, 3, 0, 0, 10, 0, lost = 2), "")!!
        assertEquals(BackupMessage.Tone.WARNING, clean.tone)
        assertEquals("2 files in the cloud are missing or unreadable", clean.title)
        assertTrue(clean.body, "older versions" in clean.body)
        assertTrue("only a file that is still on the phone can be copied again: ${clean.body}", "still on this phone" in clean.body && "stays missing" in clean.body)
        assertEquals("1 file in the cloud is missing or unreadable", BackupMessages.finish(BackupResult(BackupEnd.Complete, 0, 0, 0, 0, 0, lost = 1), "")!!.title)
        // Added to another ending, never replacing it.
        val withFailure = BackupMessages.finish(BackupResult(BackupEnd.Complete, 3, 0, 1, 10, 0, lost = 2), "")!!
        assertEquals("1 file could not be copied", withFailure.title)
        assertTrue(withFailure.body, "2 files in the cloud are missing or unreadable" in withFailure.body)
        val stopped = BackupMessages.finish(BackupResult(BackupEnd.Cloud(com.markfoundry.sealedbucket.backup.cloud.CloudWhy.NO_CONNECTION), 0, 0, 0, 0, 0, lost = 1), "")!!
        assertEquals("Could not reach the cloud", stopped.title)
        assertTrue(stopped.body, "missing or unreadable" in stopped.body)
        assertNull(BackupMessages.finish(BackupResult(BackupEnd.Complete, 3, 0, 0, 10, 0, lost = 0), ""))
    }

    @Test
    fun anIndexPartThatCannotBeReadIsNotSaidToBeAFileThatIsCopiedAgain() {
        val m = BackupMessages.finish(BackupResult(BackupEnd.Complete, 0, 0, 0, 0, 0, damaged = 2), "")!!
        assertEquals(BackupMessage.Tone.WARNING, m.tone)
        assertEquals("The cloud backup's list of files is incomplete (2 parts of it cannot be read)", m.title)
        assertTrue(m.body, "files themselves are not affected" in m.body)
        // A cloud run starts only when the user presses Back up now, so it is not said to go on by itself: 500 each time, until every file is back.
        assertTrue(m.body, "up to 500 each time you back up, until every file is back in it" in m.body && "a few hundred" !in m.body)
        assertFalse("a part of a list is not copied again: ${m.body}", "copied again" in m.body)
        assertEquals("The cloud backup's list of files is incomplete (1 part of it cannot be read)", BackupMessages.finish(BackupResult(BackupEnd.Complete, 0, 0, 0, 0, 0, damaged = 1), "")!!.title)
        // Both together: the files first, then the list.
        val both = BackupMessages.finish(BackupResult(BackupEnd.Complete, 0, 0, 0, 0, 0, lost = 1, damaged = 1), "")!!
        assertEquals("1 file in the cloud is missing or unreadable", both.title)
        assertTrue(both.body, "copied again" in both.body && "list of files is incomplete" in both.body)
    }

    @Test
    fun aDriveBackupThatCannotBeUsedSaysNothingOfTheCloudItsKeyOrItsCode() {
        val r = BackupResult(BackupEnd.Cloud(com.markfoundry.sealedbucket.backup.cloud.CloudWhy.FORMAT_UNAVAILABLE), 0, 0, 0, 0, 4)
        val m = BackupMessages.finish(r, "Backup drive", Locale.US)!!
        assertEquals(BackupMessage(BackupMessage.Tone.ERROR, "Backup cannot be used right now", "Nothing was copied. Restart the app and try again."), m)
        assertEquals("the notice too", m.title, BackupAlerts.ending(r, cloud = false)!!.title)
        assertEquals("the cloud keeps its own words", com.markfoundry.gallery.ui.backup.CloudText.FORMAT_UNAVAILABLE_TITLE, BackupAlerts.ending(r, cloud = true)!!.title)
    }

    @Test
    fun everyCloudReasonHasWordsThatNameWhatToDo() {
        val titles = com.markfoundry.sealedbucket.backup.cloud.CloudWhy.entries.map { why ->
            val m = BackupMessages.cloud(why, BackupResult(BackupEnd.Cloud(why), 0, 0, 0, 0, 0))
            assertEquals(BackupMessage.Tone.ERROR, m.tone)
            assertTrue("$why: ${m.body}", m.body.length > 40)
            m.title
        }
        assertEquals("every reason has its own title", titles.size, titles.toSet().size)
        // A signature that does not match is the key, the endpoint or the phone's clock: all three are named.
        val key = BackupMessages.cloud(com.markfoundry.sealedbucket.backup.cloud.CloudWhy.WRONG_KEY, BackupResult(BackupEnd.Cloud(com.markfoundry.sealedbucket.backup.cloud.CloudWhy.WRONG_KEY), 0, 0, 0, 0, 0))
        assertTrue(key.body, "key ID" in key.body && "endpoint" in key.body && "date and time" in key.body)
        val clock = BackupMessages.cloud(com.markfoundry.sealedbucket.backup.cloud.CloudWhy.CLOCK, BackupResult(BackupEnd.Cloud(com.markfoundry.sealedbucket.backup.cloud.CloudWhy.CLOCK), 0, 0, 0, 0, 0))
        assertTrue(clock.title, clock.title.contains("date and time") && clock.title.contains("certificate"))
        assertTrue("it is not blamed on the phone's clock alone, and says how to tell: ${clock.body}", "server's certificate" in clock.body && "To tell which" in clock.body && "browser" in clock.body && "automatic" in clock.body)
        for (why in com.markfoundry.sealedbucket.backup.cloud.CloudWhy.entries) {
            val m = BackupMessages.cloud(why, BackupResult(BackupEnd.Cloud(why), 5, 0, 0, 0, 0))
            assertFalse("$why leaks a name", Regex("(?i)key id: |secret|\\bcode: ").containsMatchIn(m.title + m.body))
        }
    }

    @Test
    fun filesSkippedAsDuplicatesAreSaidAfterAnyEndingAndAloneAfterACleanOne() {
        val clean = BackupResult(BackupEnd.Complete, 3, 0, 0, 0, 0, duplicates = 12, duplicateBytes = 1_400_000_000)
        assertEquals(
            BackupMessage(BackupMessage.Tone.INFO, "Backed up", "12 files were already in the cloud and were skipped (1.4 GB)."),
            BackupMessages.finish(clean, "b on h", Locale.US, cloud = true),
        )
        assertEquals("1 file was already in the cloud and was skipped (4.2 MB).", BackupMessages.duplicates(clean.copy(duplicates = 1, duplicateBytes = 4_200_000), Locale.US))
        assertEquals("1,234 files were already in the cloud and were skipped (40.0 GB).", BackupMessages.duplicates(clean.copy(duplicates = 1234, duplicateBytes = 40_000_000_000), Locale.US))
        assertNull("none skipped: nothing to say", BackupMessages.finish(clean.copy(duplicates = 0, duplicateBytes = 0), "b on h", Locale.US, cloud = true))
        val stopped = BackupMessages.finish(clean.copy(end = BackupEnd.Stopped, duplicates = 2, duplicateBytes = 9_000_000), "b on h", Locale.US, cloud = true)!!
        assertEquals("Stopped", stopped.title)
        assertEquals("3 files were copied. Back up again to go on from there. 2 files were already in the cloud and were skipped (9.0 MB).", stopped.body)
        val lost = BackupMessages.finish(clean.copy(lost = 1), "b on h", Locale.US, cloud = true)!!
        assertTrue(lost.body, lost.body.endsWith(" 12 files were already in the cloud and were skipped (1.4 GB)."))
        for (m in listOf(stopped, lost)) assertFalse("no em dash", '—' in m.body)
    }

    @Test
    fun theWordsForAFolderThatCannotBeUsedNameEveryOneOfTheBackupsOwnNames() {
        val why = com.markfoundry.sealedbucket.backup.cloud.CloudWhy.BAD_FOLDER
        val body = BackupMessages.cloud(why, BackupResult(BackupEnd.Cloud(why), 0, 0, 0, 0, 0)).body
        val names = com.markfoundry.sealedbucket.backup.cloud.CloudFormat.TOP_NAMES
        assertTrue(body, "(${names.dropLast(1).joinToString()} or ${names.last()})" in body)
    }

    @Test
    fun aFullPhoneAWriteProtectedDriveAndNoPhotoAccessAreNotCalledADisconnectedDrive() {
        assertEquals("Not enough room on this phone", say(BackupEnd.PhoneFull)!!.title)
        assertEquals("Backup drive is write-protected", say(BackupEnd.ReadOnly)!!.title)
        assertEquals("${AppInfo.NAME} cannot read your photos and videos", say(BackupEnd.NoLibraryAccess)!!.title)
    }
}

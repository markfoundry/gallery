package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.backup.BackupMessages
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import java.io.File
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudLibraryTextTest {
    private val uk = Locale.UK
    private val utc = ZoneId.of("UTC")

    // 27 Dec 2026, 14:02 UTC.
    private val saved = 1_798_380_120_000L

    /** The saved list is what a restore reads: "Clear saved copies" is off, with its reason, while any restore is on its card (until it is cleared). */
    @Test
    fun clearSavedCopiesIsOffWithItsReasonWhileThereIsARestore() {
        assertEquals(null, CloudLibraryText.clearSavedOff(RestoreStatus.IDLE))
        for (status in RestoreStatus.entries - RestoreStatus.IDLE) assertEquals(status.name, CloudLibraryText.CLEAR_SAVED_WHILE_RESTORE, CloudLibraryText.clearSavedOff(status))
        val screen = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/cloudlib/CloudLibraryScreen.kt" }.second)
        // Clear is offered in one place, the Saved copies sheet: the screen hands it the reason, and the sheet's button is off with it.
        assertTrue("the sheet is given it", screen.contains("clearOff = CloudLibraryText.clearSavedOff(restoreState.status),"))
        val sheet = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/cloudlib/SavedCopies.kt" }.second)
        assertTrue("the sheet's Clear asks it", sheet.contains("enabled = clearOff == null,"))
        assertTrue("and so does the dialog's Clear", screen.contains("if (CloudLibraryText.clearSavedOff(restore.state.value.status) == null) {"))
        // Review of 28 Dec: a going restore's card offers Stop only, and Stop alone leaves it on its card; the reason was drawn at the disabled alpha.
        assertTrue(CloudLibraryText.CLEAR_SAVED_WHILE_RESTORE.endsWith("On its card, stop the restore if it is going, then clear it."))
        assertTrue("the reason at full secondary contrast", sheet.contains("if (clearOff != null) Text(clearOff, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)"))
    }

    @Test
    fun aReadSaysWhatItDoesInPlainWords() {
        assertEquals("Loading your cloud photos", CloudLibraryText.WORKING_TITLE)
        assertEquals("Checking for new items", CloudLibraryText.CHECKING_NEW)
    }

    @Test
    fun offlineNamesTheDayOfTheSavedList() {
        // Saved copies: offline, what is saved on this phone opens (the list, the thumbnails, the copies of what was opened), said once at the top.
        assertEquals("Offline: showing what is saved on this phone (as of 27 Dec, 14:02).", CloudLibraryText.offline(saved, utc, uk))
        assertEquals("Offline: showing what is saved on this phone.", CloudLibraryText.offline(0, utc, uk))
        assertEquals("Could not check the cloud for new items. Showing the list saved on this phone on 27 Dec, 14:02.", CloudLibraryText.notFresh(saved, utc, uk))
    }

    @Test
    fun mobileDataSaysWhatIsLoadedAndHowMuch() {
        assertEquals(
            "On mobile data. Nothing is loaded until you say so. The list is about 4.0 MB, pictures about 30 KB each.",
            CloudLibraryText.metered(4_000_000, uk),
        )
        assertTrue(CloudLibraryText.metered(0, uk).contains("The list is some megabytes"))
        assertEquals("Nothing is loaded until you say so. The list is about 4.0 MB, pictures about 30 KB each.", CloudLibraryText.meteredBody(4_000_000, uk))
    }

    @Test
    fun connectionsOffNamesTheHostOnlyWhenItIsKnown() {
        assertEquals("Connections to s3.example.invalid are off. Turn them on in Back up.", CloudLibraryText.connectionsOff("s3.example.invalid"))
        assertEquals("Connections to this cloud are off. Turn them on in Back up.", CloudLibraryText.connectionsOff(null))
        assertEquals("Connections to this cloud are off. Turn them on in Back up.", CloudLibraryText.connectionsOff("  "))
        assertEquals("Connections to this cloud are off", CloudLibraryText.connectionsOffTitle(null))
    }

    @Test
    fun aRefusedBucketIsSaidInTheWordsOfTheBackupPage() {
        val none = BackupResult(BackupEnd.Complete, 0, 0, 0, 0, 0)
        for (why in CloudWhy.entries) {
            val v1 = BackupMessages.cloud(why, none)
            assertEquals(why.name, v1.title, CloudLibraryText.refusedTitle(why))
            assertEquals(why.name, v1.body, CloudLibraryText.refusedBody(why))
        }
        assertEquals("This cloud holds a different backup", CloudLibraryText.refusedTitle(CloudWhy.WRONG_CODE))
        assertEquals(
            "Could not reach the cloud. Showing what is saved on this phone (as of 27 Dec, 14:02).",
            CloudLibraryText.refusedBanner(CloudWhy.NO_CONNECTION, saved, utc, uk),
        )
    }

    @Test
    fun aPartOfTheListThatCannotBeReadSaysFilesAreNotNecessarilyGone() {
        assertEquals("Part of the list cannot be read. Files it named may be missing here; they are not necessarily gone.", CloudLibraryText.INCOMPLETE_LIST)
        assertEquals("1 item is missing in the cloud. It is marked and cannot be restored.", CloudLibraryText.lost(1, uk))
        assertEquals("5 items are missing in the cloud. They are marked and cannot be restored.", CloudLibraryText.lost(5, uk))
        assertEquals("${CloudLibraryText.INCOMPLETE_LIST} Also, 5 items are missing in the cloud. They are marked and cannot be restored.", CloudLibraryText.partialAndLost(5, uk))
        // The comparison with the bucket's own files (sealed-bucket/spec/LIBRARY_CHECK.md).
        assertEquals("1 item is shown here, and the next backup adds it to the list.", CloudLibraryText.repairing(1, uk))
        assertEquals("1,204 items are shown here, and the next backup adds them to the list.", CloudLibraryText.repairing(1204, uk))
        assertEquals("1 item in your cloud is not shown here yet. It is not gone.", CloudLibraryText.notShown(1, uk))
        assertEquals("1 item in your cloud is not shown here yet. It is not gone, and the next backups add it.", CloudLibraryText.notShownForNow(1, uk))
        assertEquals("A key file is missing in your cloud. The next backup writes it again.", CloudLibraryText.KEY_OBJECT_MISSING)
        assertEquals("Checking your library", CloudLibraryText.CHECKING_LIBRARY)
        assertEquals("31 items so far, 48.4 MB", CloudLibraryText.soFar(31, 48_396_083, uk))
        assertEquals("Checking your library. 31 items so far, 48.4 MB.", CloudLibraryText.checkingSoFar(31, 48_396_083, uk))
    }

    @Test
    fun theStateLineOfAWholeListHasTheCountAndTheSize() {
        assertEquals("18,204 items in your cloud, 96.1 GB", CloudLibraryText.inCloud(18_204, 96_100_000_000L, uk))
        assertEquals("1 item in your cloud, 820 B", CloudLibraryText.inCloud(1, 820, uk))
    }

    @Test
    fun theRestoreButtonCarriesTheCountAndTheSize() {
        assertEquals("Restore 12 (340 MB)", CloudLibraryText.restoreButton(12, 340_000_000L, uk))
        assertEquals("Restore 1,200 (3.4 GB)", CloudLibraryText.restoreButton(1200, 3_400_000_000L, uk))
        assertEquals("Restore", CloudLibraryText.restoreButton(0, 0, uk))
    }

    @Test
    fun aTileIsSpokenWithItsDateAndMarksAndNoName() {
        assertEquals("Photo, 27 December 2026, on this phone", CloudLibraryText.tileLabel(false, saved, true, false, false, 0, utc, uk))
        assertEquals("Video, 27 December 2026, in a private folder", CloudLibraryText.tileLabel(true, saved, false, true, false, 0, utc, uk))
        assertEquals("Photo, 27 December 2026, missing in the cloud", CloudLibraryText.tileLabel(false, saved, false, false, true, 0, utc, uk))
        assertEquals("Photo, 27 December 2026, 2 older copies", CloudLibraryText.tileLabel(false, saved, false, false, false, 2, utc, uk))
        assertEquals("Photo, 27 December 2026, 1 older copy", CloudLibraryText.tileLabel(false, saved, false, false, false, 1, utc, uk))
        assertEquals("Video", CloudLibraryText.tileLabel(true, 0, false, false, false, 0, utc, uk))
    }

    @Test
    fun noWordIsWrittenWithADashOrNamesWhatIsInAPhoto() {
        val dir = File("src/main/kotlin/com/markfoundry/gallery/ui/cloudlib")
        assertTrue("run from the app module: ${dir.absolutePath}", dir.isDirectory)
        val text = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.joinToString("\n") { it.readText() }
        assertFalse("an em dash or an en dash in the screens' words", text.contains('\u2014') || text.contains('\u2013'))
        // What a string says (not the code around it): nothing about recognising people, faces or what a photo shows.
        val strings = Regex(""""((?:[^"\\]|\\.)*)"""").findAll(text).map { it.groupValues[1] }.toList()
        assertTrue(strings.size > 50)
        val forbidden = Regex("""\b(recognis|recogniz|faces?\b|who is in|people in)""", RegexOption.IGNORE_CASE)
        assertEquals(emptyList<String>(), strings.filter { forbidden.containsMatchIn(it) })
    }
}

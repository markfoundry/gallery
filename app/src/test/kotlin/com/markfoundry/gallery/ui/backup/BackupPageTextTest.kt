package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.backup.BackupWorkState
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupPageTextTest {
    private val us = Locale.US

    @Test
    fun theFoldersLine() {
        assertEquals("No folders chosen", BackupPageText.folders(emptyList()))
        assertEquals("Camera", BackupPageText.folders(listOf("Camera")))
        assertEquals("Camera and Screenshots", BackupPageText.folders(listOf("Screenshots", "Camera")))
        assertEquals("Camera and 2 more", BackupPageText.folders(listOf("WhatsApp Images", "Camera", "Screenshots")))
    }

    @Test
    fun theFoldersLineKeepsCameraFirstAndTheRestInOrder() {
        assertEquals("Camera and 2 more", BackupPageText.folders(listOf("Zebra", "Apple", "Camera")))
    }

    @Test
    fun theDestinationLine() {
        assertEquals("Connected, 112 GB free", BackupPageText.destination(DestState.CONNECTED, 112_000_000_000L, us))
        assertEquals("Connected", BackupPageText.destination(DestState.CONNECTED, null, us))
        assertEquals("Not connected. Plug it in to back up.", BackupPageText.destination(DestState.NOT_CONNECTED, null, us))
        assertEquals("${AppInfo.NAME} can no longer write here. Choose it again.", BackupPageText.destination(DestState.NO_ACCESS, null, us))
        assertEquals("Checking", BackupPageText.destination(DestState.CHECKING, null, us))
    }

    @Test
    fun theProgressLine() {
        assertEquals("Getting ready", BackupPageText.progress(BackupWorkState(queued = true), us))
        assertEquals("Getting ready", BackupPageText.progress(BackupWorkState(running = true), us))
        assertEquals(
            "12 of 214 files, 40.0 MB of 1.2 GB",
            BackupPageText.progress(BackupWorkState(running = true, done = 12, total = 214, bytesDone = 40_000_000, bytesTotal = 1_200_000_000), us),
        )
        assertEquals("3 of 3 files", BackupPageText.progress(BackupWorkState(running = true, done = 3, total = 3), us))
    }

    @Test
    fun theProgressFraction() {
        assertEquals(0f, BackupPageText.fraction(BackupWorkState(running = true)), 0f)
        assertEquals(0.5f, BackupPageText.fraction(BackupWorkState(running = true, done = 1, total = 2)), 0f)
        assertEquals(0.25f, BackupPageText.fraction(BackupWorkState(running = true, done = 1, total = 4, bytesDone = 25, bytesTotal = 100)), 0f)
    }

    @Test
    fun aLibraryWithNothingToBackUpIsSaidSo() {
        assertEquals("Everything is backed up", BackupPageText.pending(0, us))
        assertEquals("Not backed up yet: 1", BackupPageText.pending(1, us))
        assertEquals("Not backed up yet: 1,204", BackupPageText.pending(1_204, us))
    }

    @Test
    fun theLayoutExample() {
        assertEquals("Files go in folders like 2026/12/IMG_1.jpg", BackupPageText.layout(com.markfoundry.gallery.domain.BackupArrangement.BY_DATE))
        assertEquals("Files go in folders like DCIM/Camera/IMG_1.jpg", BackupPageText.layout(com.markfoundry.gallery.domain.BackupArrangement.MIRROR))
    }

    @Test
    fun thePlacesNoteNamesThePermissionAndTheEffect() {
        assertTrue(BackupPageText.PLACES_HIDDEN.contains("Photo locations"))
        assertTrue(BackupPageText.PLACES_HIDDEN.contains("copies would have no place"))
    }

    @Test
    fun filesTheDriveRefusedAreCountedInTheirOwnLine() {
        assertEquals("", BackupPageText.tooBig(0))
        assertEquals("1 file is too big for this drive", BackupPageText.tooBig(1))
        assertEquals("1,204 files are too big for this drive", BackupPageText.tooBig(1_204, java.util.Locale.US))
    }

    @Test
    fun aPausedLineSaysTheBackupGoesOnByItselfAndOtherLinesAreLeftAlone() {
        assertEquals("Paused: phone is warm. It will continue on its own.", BackupPageText.pausedLine("Paused: phone is warm"))
        assertEquals("Paused: battery saver is on. It will continue on its own.", BackupPageText.pausedLine("Paused: battery saver is on"))
        assertEquals("Slowed: low memory", BackupPageText.pausedLine("Slowed: low memory"))
    }
}

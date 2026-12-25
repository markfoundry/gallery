package com.markfoundry.gallery.backup

import com.markfoundry.gallery.domain.BackupArrangement
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupRecord
import com.markfoundry.gallery.domain.BackupRun
import com.markfoundry.gallery.testItem
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupStatusTest {
    private val configured = BackupConfig(treeUri = "content://x/tree/y", destName = "Backup drive")
    private val camera = (1L..5L).map { testItem(it, sizeBytes = 1_000).copy(relativePath = "DCIM/Camera/", bucket = "Camera") }
    private val trips = listOf(testItem(9, sizeBytes = 5_000).copy(relativePath = "Pictures/Trips/", bucket = "Trips"))

    private fun record(i: com.markfoundry.gallery.data.MediaItem) = BackupRecord(i.relativePath + i.name, i.sizeBytes, i.modifiedSec * 1000, "2026/12/${i.name}", 1)

    @Test
    fun noDestinationIsNotConfigured() {
        val o = BackupStatus.overview(BackupConfig(), camera, emptyMap(), null)
        assertFalse(o.configured)
        assertEquals(0, o.pending)
    }

    @Test
    fun everythingInTheChosenFoldersIsPendingWithAnEmptyLedger() {
        val o = BackupStatus.overview(configured, camera + trips, emptyMap(), null)
        assertTrue(o.configured)
        assertEquals("Backup drive", o.destName)
        assertEquals(5, o.pending)
        assertEquals(5_000L, o.pendingBytes)
    }

    @Test
    fun copiedFilesAreNotPending() {
        val ledger = camera.take(3).associate { it.relativePath + it.name to record(it) }
        val o = BackupStatus.overview(configured, camera, ledger, null)
        assertEquals(2, o.pending)
    }

    @Test
    fun otherFoldersCountWhenChosen() {
        val both = configured.copy(albums = setOf("DCIM/Camera/", "Pictures/Trips/"))
        assertEquals(6, BackupStatus.overview(both, camera + trips, emptyMap(), null).pending)
    }

    @Test
    fun theLastRunIsPassedThrough() {
        val run = BackupRun(1, 3, 4, 0, true)
        assertEquals(run, BackupStatus.overview(configured, camera, emptyMap(), run).lastRun)
    }

    @Test
    fun theCardLineSaysWhatIsLeftAndWhenItWasLastDone() {
        val run = BackupRun(1_798_106_400_000L, 312, 1_400_000_000, 0, true)
        val o = BackupStatus.overview(configured, camera, emptyMap(), run)
        assertEquals(
            "Not backed up yet: 5\nLast backup: 24 Dec 2026, 312 files, 1.4 GB",
            BackupStatus.cardLine(o, java.time.ZoneId.of("UTC"), Locale.US),
        )
    }

    @Test
    fun theCardLineBeforeAnySetup() {
        assertEquals("Copy new photos to a drive or folder", BackupStatus.cardLine(BackupOverview(configured = false), java.time.ZoneId.of("UTC"), Locale.US))
    }

    @Test
    fun whenEverythingIsDoneTheCardSaysSo() {
        val ledger = camera.associate { it.relativePath + it.name to record(it) }
        val run = BackupRun(1_798_106_400_000L, 5, 5_000, 0, true)
        val o = BackupStatus.overview(configured, camera, ledger, run)
        assertEquals("Everything is backed up\nLast backup: 24 Dec 2026, 5 files, 5.0 KB", BackupStatus.cardLine(o, java.time.ZoneId.of("UTC"), Locale.US))
    }

    @Test
    fun theSettingsRowIsOneShortLine() {
        val run = BackupRun(1_798_106_400_000L, 312, 1_400_000_000, 0, true)
        assertEquals("Last backup: 24 Dec 2026, 312 files, 1.4 GB", BackupStatus.settingsLine(true, run, java.time.ZoneId.of("UTC"), Locale.US))
        assertEquals("No backup yet", BackupStatus.settingsLine(true, null, java.time.ZoneId.of("UTC"), Locale.US))
        assertEquals("Copy new photos to a drive or folder", BackupStatus.settingsLine(false, null, java.time.ZoneId.of("UTC"), Locale.US))
    }

    @Test
    fun theArrangementIsNotPartOfTheOverview() {
        // The overview depends on what is chosen and what was copied, not on how copies are arranged.
        val a = BackupStatus.overview(configured.copy(arrangement = BackupArrangement.MIRROR), camera, emptyMap(), null)
        val b = BackupStatus.overview(configured, camera, emptyMap(), null)
        assertEquals(a, b)
    }
}

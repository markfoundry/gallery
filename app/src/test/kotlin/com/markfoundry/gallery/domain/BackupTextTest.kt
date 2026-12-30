package com.markfoundry.gallery.domain

import com.markfoundry.sealedbucket.domain.BackupRun
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/** The words of the backup page for the last run and what is not backed up yet. */
class BackupTextTest {
    @Test
    fun lastBackupReadsLikeADate() {
        val run = BackupRun(finishedMs = 1_798_106_400_000L, copied = 312, bytes = 1_400_000_000, failed = 0, complete = true)
        assertEquals("Last backup: 24 Dec 2026, 312 files, 1.4 GB", BackupText.lastBackup(run, java.time.ZoneId.of("UTC"), Locale.US))
    }

    @Test
    fun aRunThatFoundNothingNewSaysSo() {
        val run = BackupRun(finishedMs = 1_798_106_400_000L, copied = 0, bytes = 0, failed = 0, complete = true)
        assertEquals("Last backup: 24 Dec 2026, nothing new", BackupText.lastBackup(run, java.time.ZoneId.of("UTC"), Locale.US))
    }

    @Test
    fun oneFileIsNotPlural() {
        val run = BackupRun(finishedMs = 1_798_106_400_000L, copied = 1, bytes = 4_200_000, failed = 0, complete = true)
        assertEquals("Last backup: 24 Dec 2026, 1 file, 4.2 MB", BackupText.lastBackup(run, java.time.ZoneId.of("UTC"), Locale.US))
    }

    @Test
    fun noRunYetSaysNotBackedUpYet() {
        assertEquals("No backup yet", BackupText.lastBackup(null, java.time.ZoneId.of("UTC"), Locale.US))
    }

    @Test
    fun theNotBackedUpCount() {
        assertEquals("Not backed up yet: 214", BackupText.notBackedUp(214, Locale.US))
        assertEquals("Not backed up yet: 12,214", BackupText.notBackedUp(12_214, Locale.US))
        assertEquals("Everything is backed up", BackupText.notBackedUp(0, Locale.US))
    }
}

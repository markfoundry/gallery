package com.markfoundry.gallery.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * "Back up now" and an automatic start are two pieces of work under two names, both started with KEEP: neither can cancel
 * the other, so a press never ends a run that has just begun (the check of what is running and the replace could not be
 * one step). Only one run is ever inside its work at a time ([BackupRunning.tryEnter]); a second piece of work that finds
 * one going ends at once.
 */
class BackupSchedulerTest {
    @Test
    fun backUpNowAndAnAutomaticStartAreNotTheSameUniqueWork() {
        assertNotEquals(BackupScheduler.uniqueFor(auto = false), BackupScheduler.uniqueFor(auto = true))
    }

    @Test
    fun theTagOfBothIsTheOneStopAndThePageFollow() {
        assertEquals("photo-backup-now", BackupScheduler.TAG)
        assertNotEquals(BackupScheduler.TAG, BackupScheduler.uniqueFor(auto = true))
    }
}

package com.markfoundry.gallery.backup

import androidx.work.NetworkType
import androidx.work.WorkInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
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
    fun aRunToADriveWaitsForNothingButAnAutomaticOneForTheBatteryAndACloudRunForWifiAndTheCharger() {
        val drive = BackupScheduler.constraints(auto = false, cloud = false, chargingOnly = true)
        assertEquals(NetworkType.NOT_REQUIRED, drive.requiredNetworkType)
        assertFalse(drive.requiresCharging())
        assertFalse(drive.requiresBatteryNotLow())
        assertTrue(BackupScheduler.constraints(auto = true, cloud = false, chargingOnly = true).requiresBatteryNotLow())
        val cloud = BackupScheduler.constraints(auto = false, cloud = true, chargingOnly = true)
        assertEquals("Wi-Fi only: an unmetered network", NetworkType.UNMETERED, cloud.requiredNetworkType)
        assertTrue(cloud.requiresCharging())
        val onBattery = BackupScheduler.constraints(auto = false, cloud = true, chargingOnly = false)
        assertEquals(NetworkType.UNMETERED, onBattery.requiredNetworkType)
        assertFalse(onBattery.requiresCharging())
    }

    @Test
    fun theTagOfBothIsTheOneStopAndThePageFollow() {
        assertEquals("photo-backup-now", BackupScheduler.TAG)
        assertNotEquals(BackupScheduler.TAG, BackupScheduler.uniqueFor(auto = true))
    }

    @Test
    fun aStartIsWaitingWhileItIsQueuedOrBlockedAndNotWhileItRunsOrIsOver() {
        assertTrue(BackupScheduler.waiting(listOf(WorkInfo.State.ENQUEUED)))
        assertTrue(BackupScheduler.waiting(listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.BLOCKED)))
        assertFalse("a running copy is never cancelled by the switch", BackupScheduler.waiting(listOf(WorkInfo.State.RUNNING)))
        assertFalse(BackupScheduler.waiting(listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED, WorkInfo.State.FAILED)))
        assertFalse(BackupScheduler.waiting(emptyList()))
    }

    @Test
    fun theSharedPausedLineGoesWithACancelledStartOnlyWhenNoBackUpNowIsQueuedOrRunning() {
        assertTrue(BackupScheduler.clearsLine(emptyList()))
        assertTrue(BackupScheduler.clearsLine(listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED)))
        // A queued "Back up now" that was deferred owns the line as much as the start that was cancelled.
        assertFalse(BackupScheduler.clearsLine(listOf(WorkInfo.State.ENQUEUED)))
        assertFalse(BackupScheduler.clearsLine(listOf(WorkInfo.State.BLOCKED)))
        assertFalse(BackupScheduler.clearsLine(listOf(WorkInfo.State.RUNNING)))
    }
}

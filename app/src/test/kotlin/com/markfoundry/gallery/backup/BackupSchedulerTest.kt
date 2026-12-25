package com.markfoundry.gallery.backup

import androidx.work.ExistingWorkPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class BackupSchedulerTest {
    @Test
    fun aRunThatIsGoingIsLeftAloneWhateverIsPressed() {
        assertEquals(ExistingWorkPolicy.KEEP, BackupScheduler.policy(running = true, auto = false))
        assertEquals(ExistingWorkPolicy.KEEP, BackupScheduler.policy(running = true, auto = true))
    }

    @Test
    fun backUpNowReplacesAnAutomaticRunStillWaitingForTheBattery() {
        assertEquals(ExistingWorkPolicy.REPLACE, BackupScheduler.policy(running = false, auto = false))
    }

    @Test
    fun anAutomaticStartNeverReplacesWhatTheUserQueued() {
        assertEquals(ExistingWorkPolicy.KEEP, BackupScheduler.policy(running = false, auto = true))
    }
}

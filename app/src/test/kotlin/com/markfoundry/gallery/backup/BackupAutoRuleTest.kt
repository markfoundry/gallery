package com.markfoundry.gallery.backup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupAutoRuleTest {
    private val now = 10_000_000L

    @Test
    fun offByDefaultNeverLooks() {
        assertFalse(BackupAutoRule.shouldLook(autoOn = false, hasDestination = true, lastLookMs = 0, nowMs = now))
    }

    @Test
    fun withNoDestinationThereIsNothingToLookAt() {
        assertFalse(BackupAutoRule.shouldLook(autoOn = true, hasDestination = false, lastLookMs = 0, nowMs = now))
    }

    @Test
    fun theFirstLookHappensAtOnce() {
        assertTrue(BackupAutoRule.shouldLook(autoOn = true, hasDestination = true, lastLookMs = 0, nowMs = now))
    }

    @Test
    fun aSecondLookWaitsFifteenMinutes() {
        assertFalse(BackupAutoRule.shouldLook(true, true, lastLookMs = now - 60_000, nowMs = now))
        assertTrue(BackupAutoRule.shouldLook(true, true, lastLookMs = now - BackupAutoRule.MIN_GAP_MS, nowMs = now))
    }

    @Test
    fun aClockThatWentBackLooksAgain() {
        assertTrue(BackupAutoRule.shouldLook(true, true, lastLookMs = now + 5_000, nowMs = now))
    }

    @Test
    fun itStartsOnlyWithTheDriveInAccessAndSomethingNew() {
        assertTrue(BackupAutoRule.shouldStart(reachable = true, canWrite = true, pending = 3, running = false))
        assertFalse(BackupAutoRule.shouldStart(reachable = false, canWrite = true, pending = 3, running = false))
        assertFalse(BackupAutoRule.shouldStart(reachable = true, canWrite = false, pending = 3, running = false))
        assertFalse(BackupAutoRule.shouldStart(reachable = true, canWrite = true, pending = 0, running = false))
        assertFalse(BackupAutoRule.shouldStart(reachable = true, canWrite = true, pending = 3, running = true))
    }
}

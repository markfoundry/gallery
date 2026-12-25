package com.markfoundry.gallery.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupAutoRuleTest {
    private val now = 10_000_000L
    private val gb = 1_000_000_000L

    private fun ended(end: BackupEnd, copied: Int = 0, failed: Int = 0, freeAtEnd: Long? = null) =
        BackupFinish(BackupResult(end, copied, 0, failed, 0, 0), now - 1, freeAtEnd)

    private fun start(last: BackupFinish? = null, freeNow: Long? = 5 * gb, pending: Int = 3, held: Boolean = false, running: Boolean = false) =
        BackupAutoRule.shouldStart(reachable = true, canWrite = true, pending = pending, running = running, held = held, last = last, freeNow = freeNow)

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
        assertTrue(start())
        assertFalse(BackupAutoRule.shouldStart(reachable = false, canWrite = true, pending = 3, running = false))
        assertFalse(BackupAutoRule.shouldStart(reachable = true, canWrite = false, pending = 3, running = false))
        assertFalse(start(pending = 0))
        assertFalse(start(running = true))
    }

    @Test
    fun anUnfinishedVaultImportNeverStartsARunHoweverMuchIsNew() {
        assertFalse(start(held = true, pending = 500))
    }

    @Test
    fun aRunTheUserStoppedIsNotStartedAgainByOpeningTheApp() {
        assertFalse(start(last = ended(BackupEnd.Stopped, copied = 4)))
    }

    @Test
    fun aDriveThatWasTooFullWaitsUntilItHasMoreRoom() {
        val full = ended(BackupEnd.DriveFull, copied = 9, freeAtEnd = 1 * gb)
        assertFalse(start(last = full, freeNow = 1 * gb))
        assertFalse(start(last = full, freeNow = null))
        assertTrue(start(last = full, freeNow = 2 * gb))
        val refused = ended(BackupEnd.Refused(needed = 10 * gb, free = 3 * gb), freeAtEnd = 3 * gb)
        assertFalse(start(last = refused, freeNow = 3 * gb))
        assertFalse("more room, but still not enough", start(last = refused, freeNow = 5 * gb))
        assertTrue(start(last = refused, freeNow = 11 * gb))
    }

    @Test
    fun aRunThatCopiedNothingAndOnlyFailedIsNotStartedAgainBlindly() {
        assertFalse(start(last = ended(BackupEnd.Complete, copied = 0, failed = 4), pending = 4))
        assertTrue("something new came", start(last = ended(BackupEnd.Complete, copied = 0, failed = 4), pending = 5))
        assertTrue("it made progress last time", start(last = ended(BackupEnd.Complete, copied = 7, failed = 1)))
        assertTrue(start(last = ended(BackupEnd.Complete, copied = 7)))
    }

    @Test
    fun aFullPhoneAWriteProtectedDriveAndNoPhotoAccessWaitForTheUser() {
        assertFalse(start(last = ended(BackupEnd.PhoneFull)))
        assertFalse(start(last = ended(BackupEnd.ReadOnly)))
        assertFalse(start(last = ended(BackupEnd.NoLibraryAccess)))
        assertFalse(start(last = ended(BackupEnd.NoAccess)))
    }

    @Test
    fun aDrivePluggedBackInAndAFinishedVaultImportStartAgain() {
        assertTrue(start(last = ended(BackupEnd.Unavailable, copied = 3)))
        assertTrue(start(last = ended(BackupEnd.VaultImportOpen)))
    }

    @Test
    fun theRoomRuleCountsOnlyWhatTheLastRunSaw() {
        assertEquals(true, BackupAutoRule.roomGrew(ended(BackupEnd.DriveFull, freeAtEnd = 100), freeNow = 101))
        assertEquals(false, BackupAutoRule.roomGrew(ended(BackupEnd.DriveFull, freeAtEnd = 100), freeNow = 100))
    }
}

package com.markfoundry.gallery.backup

import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupFinish
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupAutoRuleTest {
    private val now = 10_000_000L
    private val gb = 1_000_000_000L

    private fun ended(end: BackupEnd, copied: Int = 0, failed: Int = 0, freeAtEnd: Long? = null) =
        BackupFinish(BackupResult(end, copied, 0, failed, 0, 0), now - 1, freeAtEnd)

    private fun start(
        last: BackupFinish? = null,
        freeNow: Long? = 5 * gb,
        pending: Int = 3,
        held: Boolean = false,
        running: Boolean = false,
        nowMs: Long = now,
        takesFiles: Boolean = false,
    ) = BackupAutoRule.shouldStart(
        reachable = true, canWrite = true, pending = pending, running = running, held = held, last = last, freeNow = freeNow, nowMs = nowMs,
        takesNewFiles = takesFiles,
    )

    @Test
    fun aDriveWhoseLastRunFoundNoEngineIsTriedAgainOnceWhatWaitsCanBeCounted() {
        assertTrue(start(last = ended(BackupEnd.Cloud(CloudWhy.FORMAT_UNAVAILABLE))))
        assertFalse("every other reason is a cloud's, which has a rule of its own", start(last = ended(BackupEnd.Cloud(CloudWhy.NO_CONNECTION))))
    }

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
        assertTrue(start(last = full, freeNow = 2 * gb))
        val refused = ended(BackupEnd.Refused(needed = 10 * gb, free = 3 * gb), freeAtEnd = 3 * gb)
        assertFalse(start(last = refused, freeNow = 3 * gb))
        assertFalse("more room, but still not enough", start(last = refused, freeNow = 5 * gb))
        assertTrue(start(last = refused, freeNow = 11 * gb))
    }

    @Test
    fun aFullDriveThatDoesNotSayHowMuchRoomItHasIsTriedAgainOnceADay() {
        // Room that cannot be compared: waiting for it to grow would be waiting for ever.
        val full = ended(BackupEnd.DriveFull, copied = 9, freeAtEnd = null)
        assertFalse(start(last = full, freeNow = null))
        assertFalse(start(last = full, freeNow = 5 * gb, nowMs = full.atMs + BackupAutoRule.RETRY_UNKNOWN_ROOM_MS - 1))
        assertTrue(start(last = full, freeNow = null, nowMs = full.atMs + BackupAutoRule.RETRY_UNKNOWN_ROOM_MS))
        assertTrue(start(last = full, freeNow = 5 * gb, nowMs = full.atMs + BackupAutoRule.RETRY_UNKNOWN_ROOM_MS))
        val known = ended(BackupEnd.DriveFull, freeAtEnd = 1 * gb)
        assertFalse("the drive does say now, and it has no more room", start(last = known, freeNow = 1 * gb, nowMs = known.atMs + BackupAutoRule.RETRY_UNKNOWN_ROOM_MS * 3))
        assertTrue("a drive that says nothing now is tried once a day too", start(last = known, freeNow = null, nowMs = known.atMs + BackupAutoRule.RETRY_UNKNOWN_ROOM_MS))
    }

    @Test
    fun aRunThatCopiedNothingAndOnlyFailedIsNotStartedAgainBlindly() {
        assertFalse(start(last = ended(BackupEnd.Complete, copied = 0, failed = 4), pending = 4))
        assertTrue("something new came", start(last = ended(BackupEnd.Complete, copied = 0, failed = 4), pending = 5))
        assertTrue("it made progress last time", start(last = ended(BackupEnd.Complete, copied = 7, failed = 1)))
        assertTrue(start(last = ended(BackupEnd.Complete, copied = 7)))
    }

    @Test
    fun aFullPhoneWaitsForTheUser() {
        assertFalse(start(last = ended(BackupEnd.PhoneFull)))
    }

    @Test
    fun aWriteProtectedDriveWaitsUntilItsRootTakesNewFilesAgain() {
        // The lock was switched off or the card was put back: the look sees the drive take files, and that is the reason to go on.
        assertFalse(start(last = ended(BackupEnd.ReadOnly), takesFiles = false))
        assertTrue(start(last = ended(BackupEnd.ReadOnly), takesFiles = true))
        assertTrue("another ending does not need the answer", start(last = ended(BackupEnd.Complete, copied = 2), takesFiles = false))
    }

    @Test
    fun aGrantOrAPhotoPermissionThatCameBackIsNotWaitedFor() {
        // The look already checked both live (canWrite, and the library's access before it asked): what the last run said is old news.
        assertTrue(start(last = ended(BackupEnd.NoAccess)))
        assertTrue(start(last = ended(BackupEnd.NoLibraryAccess)))
    }

    @Test
    fun aDrivePluggedBackInAndAFinishedVaultImportStartAgain() {
        assertTrue(start(last = ended(BackupEnd.Unavailable, copied = 3)))
        assertTrue(start(last = ended(BackupEnd.Held)))
    }

    @Test
    fun theRoomRuleCountsOnlyWhatTheLastRunSaw() {
        assertEquals(true, BackupAutoRule.roomGrew(ended(BackupEnd.DriveFull, freeAtEnd = 100), freeNow = 101))
        assertEquals(false, BackupAutoRule.roomGrew(ended(BackupEnd.DriveFull, freeAtEnd = 100), freeNow = 100))
    }
}

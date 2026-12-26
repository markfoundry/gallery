package com.markfoundry.gallery.vault

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThrottleAndLockTest {
    private val env = TestEnv()
    private val file = File(env.dir, "attempts.json")

    @After
    fun tearDown() = env.cleanup()

    private fun throttle() = AttemptThrottle(file, env.clock, env.durability)

    private fun AttemptThrottle.fail(n: Int) = repeat(n) { assertTrue(begin() is AttemptThrottle.Gate.Open) }

    /** Five failures, the 30 s wait, a sixth: the wait is now 60 s from this moment. */
    private fun AttemptThrottle.sixFailures() {
        fail(5)
        env.clock.advance(30_000)
        fail(1)
    }

    @Test
    fun fiveTriesAreFreeThenThirtySeconds() {
        val t = throttle()
        t.fail(4)
        assertEquals(0, t.remainingMs())
        t.fail(1)
        assertEquals(30_000, t.remainingMs())
        assertEquals(AttemptThrottle.Gate.Wait(30_000), t.begin())
        env.clock.advance(30_000)
        assertTrue(t.begin() is AttemptThrottle.Gate.Open)
    }

    @Test
    fun theWaitDoublesUpToFifteenMinutes() {
        val waits = (4..13).map { AttemptThrottle.lockoutMs(it) / 1000 }
        assertEquals(listOf(0L, 30, 60, 120, 240, 480, 900, 900, 900, 900), waits)
        assertEquals(900_000, AttemptThrottle.lockoutMs(500))
    }

    @Test
    fun forceStoppingTheAppDoesNotResetTheCount() {
        throttle().fail(5)
        val again = throttle() // a new process reads the file
        assertEquals(5, again.failures)
        assertEquals(30_000, again.remainingMs())
    }

    @Test
    fun anAttemptCountsBeforeThePinIsChecked() {
        val t = throttle()
        t.begin() // the process dies during the key derivation: no succeeded() call
        assertEquals(1, throttle().failures)
    }

    @Test
    fun aTryThatCannotBeWrittenDownIsRefusedAndNeverCounted() {
        val t = throttle()
        t.fail(4)
        env.durability.failSync = { true } // the disk is full: the note of this try cannot be written
        env.durability.failMessage = "write failed: ENOSPC (No space left on device)"
        assertEquals(AttemptThrottle.Gate.NotRecorded(outOfSpace = true), t.begin())
        assertEquals(AttemptThrottle.Gate.NotRecorded(outOfSpace = true), t.begin()) // as often as asked: no try is ever made
        assertEquals(4, t.failures)
        env.durability.failSync = null
        assertEquals(AttemptThrottle.Gate.Open(5), t.begin()) // room again: this one try is counted, once
    }

    @Test
    fun aTryThatCannotBeWrittenForAnotherReasonIsRefusedToo() {
        val t = throttle()
        env.durability.failSync = { true } // an I/O error, not a full disk
        assertEquals(AttemptThrottle.Gate.NotRecorded(outOfSpace = false), t.begin())
        assertEquals(0, t.failures)
    }

    @Test
    fun killingTheAppOnAFullDiskGivesNoFreshTries() {
        val t = throttle()
        t.fail(5)
        env.clock.advance(30_000) // the wait is over: the next try is due
        env.durability.failSync = { true }
        env.durability.failMessage = "write failed: ENOSPC (No space left on device)"
        assertEquals(AttemptThrottle.Gate.NotRecorded(outOfSpace = true), t.begin())
        val restarted = throttle() // the app was killed and started again over the same file
        assertEquals(5, restarted.failures)
        assertEquals(AttemptThrottle.Gate.NotRecorded(outOfSpace = true), restarted.begin())
        assertEquals(5, throttle().failures)
        env.durability.failSync = null
        assertEquals(AttemptThrottle.Gate.Open(6), restarted.begin()) // counted on top of the five, not from zero
    }

    @Test
    fun aClearThatCannotBeWrittenDeletesTheFileSoARestartLoadsZero() {
        val t = throttle()
        t.fail(3)
        env.durability.failSync = { true } // the disk is full: the zero cannot be written
        t.succeeded() // never throws
        assertEquals(0, t.failures)
        assertFalse(file.exists()) // deleting needs no room, and a missing file loads as zero
        assertEquals(0, throttle().failures)
        env.durability.failSync = null
        t.fail(2)
        env.durability.failSync = { true }
        t.reset() // the same for a reset
        assertEquals(0, throttle().failures)
    }

    @Test
    fun aFileThatCannotBeDeletedEitherNeverThrowsAndKeepsTheStricterCount() {
        val t = throttle()
        t.fail(3)
        env.durability.failSync = { true }
        env.durability.failRemove = true
        t.succeeded()
        t.reset()
        assertEquals(0, t.failures)
        assertEquals(3, throttle().failures) // nothing could be changed on disk: never a lower count than the file holds
    }

    @Test
    fun successClearsTheCount() {
        val t = throttle()
        t.fail(3)
        t.succeeded()
        assertEquals(0, throttle().failures)
    }

    @Test
    fun movingTheClockBackRestartsTheWaitInsteadOfEndingIt() {
        val t = throttle()
        t.fail(5)
        env.clock.wall -= 3_600_000
        assertEquals(30_000, t.remainingMs())
        env.clock.advance(10_000) // real time: both clocks move
        assertEquals(20_000, t.remainingMs())
    }

    @Test
    fun movingTheClockForwardDoesNotEndTheWait() {
        val t = throttle()
        t.fail(5)
        env.clock.wall += 86_400_000 // a day ahead in the phone's settings
        assertEquals(30_000, t.remainingMs())
        assertEquals(AttemptThrottle.Gate.Wait(30_000), t.begin())
        env.clock.elapsed += 30_000 // only real time ends it
        assertTrue(t.begin() is AttemptThrottle.Gate.Open)
    }

    @Test
    fun theMonotonicWaitIsSavedAndSurvivesARestartOfTheApp() {
        throttle().fail(5)
        env.clock.elapsed += 10_000
        env.clock.wall += 86_400_000
        assertEquals(20_000, throttle().remainingMs()) // a new process reads both stamps
    }

    @Test
    fun afterARebootTheWaitCountsFromBootSoTheClockStillCannotEndIt() {
        env.clock.elapsed = 3_600_000 // up for an hour
        val t = throttle()
        t.sixFailures() // a 60 s wait
        env.clock.reboot(downMs = 30_000, uptimeMs = 20_000)
        env.clock.wall += 86_400_000 // and the clock set a day ahead
        assertEquals(40_000, t.remainingMs()) // 60 s minus the 20 s known to have passed since boot
        env.clock.elapsed += 40_000
        assertEquals(0, t.remainingMs())
    }

    @Test
    fun aRebootNeverShortensTheWait() {
        env.clock.elapsed = 0
        val t = throttle()
        t.sixFailures() // a 60 s wait, stamped at uptime 30 s
        env.clock.reboot(downMs = 10_000, uptimeMs = 45_000) // uptime now past the old stamp
        // 55 s really passed; the monotonic clock can only vouch for 15 of them.
        assertEquals(45_000, t.remainingMs())
    }

    @Test
    fun aFileWithoutTheMonotonicStampStillWaitsOnTheWallClock() {
        file.parentFile?.mkdirs()
        file.writeText("{\"failures\":5,\"last\":${env.clock.wall}}") // written by the earlier version
        env.clock.elapsed = 600_000
        assertEquals(30_000, throttle().remainingMs())
    }

    @Test
    fun lockAfterZeroLocksTheMomentTheAppLeaves() {
        val lock = AutoLock(env.clock::elapsedMs, 0)
        assertEquals(0, lock.onBackground())
        assertTrue(lock.onForeground())
    }

    @Test
    fun locksOnlyOnceTheTimeoutPassed() {
        val lock = AutoLock(env.clock::elapsedMs, 30_000)
        assertEquals(30_000, lock.onBackground())
        env.clock.advance(29_999)
        assertFalse(lock.isDue())
        assertFalse(lock.onForeground())
        lock.onBackground()
        env.clock.advance(30_000)
        assertTrue(lock.isDue())
        assertTrue(lock.onForeground())
    }

    @Test
    fun changingTheWallClockDoesNotUnlockOrLock() {
        val lock = AutoLock(env.clock::elapsedMs, 60_000)
        lock.onBackground()
        env.clock.wall += 86_400_000 // only the monotonic clock counts
        assertFalse(lock.onForeground())
    }

    @Test
    fun aHoldForTheSystemPickerGivesAGracePeriod() {
        val lock = AutoLock(env.clock::elapsedMs, 0)
        val hold = lock.hold()
        assertEquals(AutoLock.HOLD_GRACE_MS, lock.onBackground())
        env.clock.advance(10_000)
        assertFalse(lock.onForeground())
        lock.release(hold)
        assertEquals(0, lock.onBackground())
    }

    @Test
    fun anAbandonedPickerHoldIsGoneOnceTheAppIsBack() {
        // The picker stays open past the grace, the vault locks and the picker's callback never runs.
        val lock = AutoLock(env.clock::elapsedMs, 0)
        lock.hold()
        assertEquals(AutoLock.HOLD_GRACE_MS, lock.onBackground())
        env.clock.advance(AutoLock.HOLD_GRACE_MS + 1_000)
        assertTrue(lock.onForeground())
        assertEquals(0, lock.onBackground())
    }

    @Test
    fun aHoldGivesOneGraceOnly() {
        val lock = AutoLock(env.clock::elapsedMs, 0)
        lock.hold() // never released
        lock.onBackground()
        env.clock.advance(5_000)
        assertFalse(lock.onForeground())
        assertEquals(0, lock.onBackground())
    }

    @Test
    fun releaseAllDropsEveryHold() {
        val lock = AutoLock(env.clock::elapsedMs, 30_000)
        lock.hold()
        lock.hold()
        lock.releaseAll()
        assertEquals(30_000, lock.onBackground())
    }

    @Test
    fun aLateReleaseOfADroppedHoldDoesNotEndANewOne() {
        val lock = AutoLock(env.clock::elapsedMs, 0)
        val old = lock.hold()
        lock.releaseAll()
        lock.hold()
        lock.release(old) // the import's finally block, after a lock dropped its hold
        assertEquals(AutoLock.HOLD_GRACE_MS, lock.onBackground())
    }

    @Test
    fun aHoldTakenWhileAwayStillCountsForTheNextTrip() {
        val lock = AutoLock(env.clock::elapsedMs, 0)
        lock.onBackground()
        assertTrue(lock.onForeground())
        lock.hold()
        assertEquals(AutoLock.HOLD_GRACE_MS, lock.onBackground())
    }

    @Test
    fun foregroundWithoutBackgroundNeverLocks() {
        assertFalse(AutoLock(env.clock::elapsedMs, 0).onForeground())
    }

    @Test
    fun secureFlagGoesOnWithTheFirstScreenAndOffWithTheLast() {
        val calls = mutableListOf<Boolean>()
        val c = SecureFlagCounter { calls += it }
        c.acquire()
        c.acquire()
        c.release()
        assertTrue(c.isSecure)
        c.release()
        c.release() // extra release is ignored
        assertEquals(listOf(true, false), calls)
        assertFalse(c.isSecure)
    }
}

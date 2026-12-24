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
        env.clock.wall += 10_000
        assertEquals(20_000, t.remainingMs())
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
        lock.hold()
        assertEquals(AutoLock.HOLD_GRACE_MS, lock.onBackground())
        env.clock.advance(10_000)
        assertFalse(lock.onForeground())
        lock.release()
        assertEquals(0, lock.onBackground())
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

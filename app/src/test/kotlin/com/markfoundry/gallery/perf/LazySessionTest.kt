package com.markfoundry.gallery.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LazySessionTest {
    private class Fake : AutoCloseable {
        var closed = false
        override fun close() {
            closed = true
        }
    }

    private var t = 0L
    private val made = ArrayList<Fake>()
    private fun session(idleMs: Long = 45_000, minOpenMs: Long = 0, open: () -> Fake = { Fake().also { made += it } }) = LazySession(idleMs, { t }, minOpenMs, open)

    @Test
    fun itOpensOnFirstUseOnceAndKeepsTheSameSession() {
        val s = session()
        assertFalse(s.isOpen)
        val a = s.use { it }
        val b = s.use { it }
        assertSame(a, b)
        assertEquals(1, made.size)
        assertTrue(s.isOpen)
    }

    @Test
    fun itStaysOpenUntilItHasBeenIdleLongEnough() {
        val s = session(idleMs = 45_000)
        s.use { }
        t = 44_999
        assertFalse(s.closeIfIdle())
        assertFalse(made[0].closed)
        t = 45_000
        assertTrue(s.closeIfIdle())
        assertTrue(made[0].closed)
        assertFalse(s.isOpen)
    }

    @Test
    fun usingItAgainRestartsTheIdleClock() {
        val s = session(idleMs = 45_000)
        s.use { }
        t = 40_000
        s.use { }
        t = 80_000 // 40 s after the last use
        assertFalse(s.closeIfIdle())
        t = 85_000
        assertTrue(s.closeIfIdle())
    }

    @Test
    fun aClosedSessionIsOpenedAgainOnTheNextUse() {
        val s = session()
        val first = s.use { it }
        s.closeNow()
        assertTrue(first.closed)
        val second = s.use { it }
        assertNotSame(first, second)
        assertEquals(2, made.size)
        assertFalse(second.closed)
    }

    @Test
    fun aSessionInUseIsNeverClosedUnderTheCaller_butClosesWhenTheCallerIsDone() {
        val s = session()
        s.use { fake ->
            t = 1_000_000
            assertFalse(s.closeIfIdle())
            s.closeNow() // a memory trim in the middle of a photo
            assertFalse("closed while in use", fake.closed)
        }
        assertTrue(made[0].closed)
        assertFalse(s.isOpen)
    }

    @Test
    fun theIdleMinimumCanBeOverriddenForAMemoryEmergency() {
        val s = session(idleMs = 45_000)
        s.use { }
        t = 10
        assertTrue(s.closeIfIdle(minIdleMs = 0))
        assertTrue(made[0].closed)
    }

    @Test
    fun aFailedOpenLeavesItClosedAndTheNextUseTriesAgain() {
        var fail = true
        val s = LazySession<Fake>(1_000, { t }) { if (fail) throw IllegalStateException("no model") else Fake().also { made += it } }
        try {
            s.use { }
            fail("expected the open to fail")
        } catch (_: IllegalStateException) {
        }
        assertFalse(s.isOpen)
        fail = false
        s.use { }
        assertTrue(s.isOpen)
    }

    @Test
    fun aBlockThatThrowsStillReleasesTheSession() {
        val s = session()
        try {
            s.use { throw IllegalArgumentException("boom") }
        } catch (_: IllegalArgumentException) {
        }
        t = 50_000
        assertTrue(s.closeIfIdle())
    }

    @Test
    fun closingAnUnopenedSessionIsHarmless() {
        val s = session()
        s.closeNow()
        assertFalse(s.closeIfIdle())
        assertEquals(0, made.size)
    }

    // --- A session that was just opened is not closed again at once (no 100 MB open/close every few seconds) ---

    @Test
    fun aSessionOpenedASecondAgoIsNotClosedByThePauseHandlerButAnEmergencyCloseStillWorks() {
        val s = session(idleMs = 0, minOpenMs = 60_000)
        s.use { }
        t = 5_000
        assertFalse("open for 5 s only", s.closeIfIdle(minIdleMs = 0))
        assertTrue(s.isOpen)
        t = 60_001
        assertTrue(s.closeIfIdle(minIdleMs = 0))
        assertFalse(s.isOpen)
        s.use { }
        t = 61_000
        s.closeNow()
        assertFalse("closeNow is for the end of a pass and for real shortage", s.isOpen)
    }

    @Test
    fun theOpenTimeIsCountedFromTheLastOpenNotTheLastUse() {
        val s = session(idleMs = 0, minOpenMs = 60_000)
        s.use { }
        t = 59_000
        s.use { }
        t = 61_000
        assertTrue("opened 61 s ago", s.closeIfIdle(minIdleMs = 0))
    }
}

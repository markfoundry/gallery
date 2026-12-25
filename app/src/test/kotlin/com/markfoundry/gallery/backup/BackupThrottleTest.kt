package com.markfoundry.gallery.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupThrottleTest {
    @Test
    fun theFirstUpdateGoesThroughThenOneAnInterval() {
        var clock = 10_000L
        val throttle = BackupThrottle(1_000) { clock }
        assertTrue(throttle.due())
        repeat(100) {
            clock += 5
            assertFalse(throttle.due())
        }
        clock += 1_000
        assertTrue(throttle.due())
    }

    @Test
    fun aHundredThousandUpdatesInAMinuteReachTheNotificationOncePerSecond() {
        var clock = 0L
        val throttle = BackupThrottle(1_000) { clock }
        var sent = 0
        repeat(100_000) {
            clock = it * 60_000L / 100_000
            if (throttle.due()) sent++
        }
        assertEquals(60, sent)
    }

    @Test
    fun aClockThatWentBackDoesNotMuteTheNotificationForGood() {
        var clock = 50_000L
        val throttle = BackupThrottle(1_000) { clock }
        assertTrue(throttle.due())
        clock = 10_000
        assertTrue(throttle.due())
    }
}

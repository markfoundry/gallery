package com.markfoundry.sealedbucket.backup.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one "not before" time every request of a client waits for (docs/CLOUD_BACKUP.md 13.11), on a fake clock. */
class ThrottleGateTest {
    private var clock = 5_000_000L
    private val gate = ThrottleGate { clock }

    @Test
    fun nothingWaitsUntilABucketAsksForLess() {
        assertTrue(gate.leftMs() <= 0)
    }

    @Test
    fun aHoldIsWaitedOutByEveryoneAndCountsDownWithTheClock() {
        assertEquals(3_000L, gate.hold(3_000))
        assertEquals(3_000L, gate.leftMs())
        clock += 1_200
        assertEquals(1_800L, gate.leftMs())
        clock += 1_800
        assertEquals(0L, gate.leftMs())
    }

    @Test
    fun aShorterHoldNeverShortensALongerOneAndALongerOneStretchesIt() {
        gate.hold(8_000)
        clock += 1_000
        assertEquals("the earlier answer asked for longer", 7_000L, gate.hold(2_000))
        assertEquals(7_000L, gate.leftMs())
        assertEquals(16_000L, gate.hold(16_000))
        assertEquals(16_000L, gate.leftMs())
    }
}

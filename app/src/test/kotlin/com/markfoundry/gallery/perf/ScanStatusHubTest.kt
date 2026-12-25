package com.markfoundry.gallery.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScanStatusHubTest {
    private var now = 1_000_000L
    private val saved = ArrayList<SavedPause?>()

    private fun hub(initial: SavedPause? = null) = ScanStatusHub(initial, { saved += it }, { now })

    @Test
    fun eachScanHasItsOwnLineAndNothingToSayWhileItRunsFine() {
        val hub = hub()
        assertNull(hub.line("Smart search"))
        hub.report("Smart search", ScanCondition.Running)
        assertNull(hub.line("Smart search"))
        hub.report("Smart search", ScanCondition.Paused(Reason.THERMAL), backoffMs = 5_000)
        hub.report("People", ScanCondition.Waiting("Smart search"))
        assertEquals("Paused: phone is warm", hub.line("Smart search"))
        assertEquals("Waiting: Smart search is scanning", hub.line("People"))
        hub.clear("Smart search")
        assertNull(hub.line("Smart search"))
        assertEquals(ScanCondition.Waiting("Smart search"), hub.conditions.value["People"])
    }

    @Test
    fun aPauseIsSavedWithItsStartAndNextBackoffAndForgottenWhenTheScanRunsAgain() {
        val hub = hub()
        hub.report("Smart search", ScanCondition.Paused(Reason.THERMAL), backoffMs = 5_000)
        assertEquals(listOf<SavedPause?>(SavedPause(Reason.THERMAL, sinceMs = 1_000_000, backoffMs = 5_000)), saved)
        now += 5_000
        hub.report("Smart search", ScanCondition.Paused(Reason.THERMAL), backoffMs = 10_000)
        // Still the same pause: the start stays, the backoff moves.
        assertEquals(SavedPause(Reason.THERMAL, sinceMs = 1_000_000, backoffMs = 10_000), saved.last())
        hub.report("Smart search", ScanCondition.Running)
        assertNull(saved.last())
    }

    @Test
    fun reportingTheSameThingTwiceWritesNothingNew() {
        val hub = hub()
        hub.report("Smart search", ScanCondition.Running)
        hub.report("Smart search", ScanCondition.Running)
        hub.report("Smart search", ScanCondition.Slowed(Reason.USING_APP))
        hub.report("Smart search", ScanCondition.Slowed(Reason.USING_APP))
        assertEquals(emptyList<SavedPause?>(), saved)
    }

    @Test
    fun aNewRunContinuesTheBackoffOfARecentSavedPauseButNotAnOldOne() {
        val recent = SavedPause(Reason.THERMAL, sinceMs = now - 60_000, backoffMs = 20_000)
        assertEquals(20_000L, hub(recent).resumeBackoffMs())
        val old = SavedPause(Reason.THERMAL, sinceMs = now - 11 * 60_000, backoffMs = 20_000)
        assertNull(hub(old).resumeBackoffMs())
        assertNull(hub(null).resumeBackoffMs())
    }

    @Test
    fun theSavedPauseSurvivesTheFileFormatAndABadFileIsIgnored() {
        val p = SavedPause(Reason.LOW_MEMORY, sinceMs = 123_456_789L, backoffMs = 40_000)
        assertEquals(p, ScanStateCodec.decode(ScanStateCodec.encode(p)))
        assertEquals("{\"version\":1}", ScanStateCodec.encode(null))
        assertNull(ScanStateCodec.decode(ScanStateCodec.encode(null)))
        assertNull(ScanStateCodec.decode(null))
        assertNull(ScanStateCodec.decode("not json"))
        assertNull(ScanStateCodec.decode("{\"version\":1,\"reason\":\"ON_FIRE\",\"since\":5,\"backoff\":5}"))
        // A newer file is not read.
        assertNull(ScanStateCodec.decode("{\"version\":2,\"reason\":\"THERMAL\",\"since\":5,\"backoff\":5}"))
    }
}

package com.markfoundry.gallery.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScanStatusHubTest {
    private var now = 1_000_000L
    private val saved = ArrayList<SavedPause?>()

    private fun hub(initial: SavedPause? = null) = ScanStatusHub(initial, { saved += it }, { now })
    private val owner1 = Any()
    private val owner2 = Any()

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
        assertEquals(listOf<SavedPause?>(SavedPause(Reason.THERMAL, sinceMs = 1_000_000, backoffMs = 5_000, job = "Smart search")), saved)
        now += 5_000
        hub.report("Smart search", ScanCondition.Paused(Reason.THERMAL), backoffMs = 10_000)
        // Still the same pause: the start stays, the backoff moves.
        assertEquals(SavedPause(Reason.THERMAL, sinceMs = 1_000_000, backoffMs = 10_000, job = "Smart search"), saved.last())
        hub.report("Smart search", ScanCondition.Running)
        assertNull(saved.last())
    }

    @Test
    fun aPauseOfAnotherScanIsNotThisOnesStart() {
        val hub = hub()
        hub.report("People", ScanCondition.Paused(Reason.THERMAL), backoffMs = 5_000)
        now += 1_000
        hub.report("Backup", ScanCondition.Paused(Reason.THERMAL), backoffMs = 5_000)
        now += 1_000
        // People is still paused for the same reason, but the file now holds Backup's pause: its start is not People's.
        hub.report("People", ScanCondition.Paused(Reason.THERMAL), backoffMs = 10_000)
        assertEquals(SavedPause(Reason.THERMAL, sinceMs = now, backoffMs = 10_000, job = "People"), saved.last())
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
        val p = SavedPause(Reason.LOW_MEMORY, sinceMs = 123_456_789L, backoffMs = 40_000, job = "Backup")
        assertEquals(p, ScanStateCodec.decode(ScanStateCodec.encode(p)))
        // A file an older build wrote has no name for the scan: it still reads, as nobody's pause.
        assertEquals(SavedPause(Reason.THERMAL, 5, 5, job = null), ScanStateCodec.decode("{\"version\":1,\"reason\":\"THERMAL\",\"since\":5,\"backoff\":5}"))
        assertEquals("{\"version\":1}", ScanStateCodec.encode(null))
        assertNull(ScanStateCodec.decode(ScanStateCodec.encode(null)))
        assertNull(ScanStateCodec.decode(null))
        assertNull(ScanStateCodec.decode("not json"))
        assertNull(ScanStateCodec.decode("{\"version\":1,\"reason\":\"ON_FIRE\",\"since\":5,\"backoff\":5}"))
        // A newer file is not read.
        assertNull(ScanStateCodec.decode("{\"version\":2,\"reason\":\"THERMAL\",\"since\":5,\"backoff\":5}"))
    }

    // --- A pause that outlives the process: the line comes back for the scan it belonged to ---

    @Test
    fun aRestartedProcessPutsBackThePausedLineOfTheScanThatWasPausedAndOfNoOther() {
        val hub = hub(SavedPause(Reason.BATTERY_SAVER, sinceMs = now - 60_000, backoffMs = 5_000, job = "Backup"))
        assertNull("nothing is shown until a page asks", hub.line("Backup"))
        assertEquals("another scan's pause is not Backup's", false, hub.restore("People"))
        assertNull(hub.line("People"))
        assertEquals(true, hub.restore("Backup"))
        assertEquals("Paused: battery saver is on", hub.line("Backup"))
        assertEquals("the saved file is as it was", emptyList<SavedPause?>(), saved)
    }

    @Test
    fun aPausedLineIsNotPutBackOverALineThatIsThereOrFromAnOldOrNamelessPause() {
        val fresh = SavedPause(Reason.THERMAL, sinceMs = now - 60_000, backoffMs = 5_000, job = "Backup")
        val shown = hub(fresh)
        shown.report("Backup", ScanCondition.Paused(Reason.THERMAL), backoffMs = 5_000)
        assertEquals("a line already shown is newer than the file", false, shown.restore("Backup"))
        assertEquals(false, hub(fresh.copy(sinceMs = now - ScanStatusHub.RESTORE_MS - 1)).restore("Backup"))
        assertEquals(false, hub(fresh.copy(job = null)).restore("Backup"))
        assertEquals(false, hub(null).restore("Backup"))
        assertEquals("at the limit it still counts", true, hub(fresh.copy(sinceMs = now - ScanStatusHub.RESTORE_MS)).restore("Backup"))
    }

    @Test
    fun aLineIsClearedOnlyWhileItIsStillTheOneAskedFor() {
        val hub = hub()
        hub.take("Live Text", owner1, ScanCondition.VaultImport)
        hub.clearIf("Live Text", ScanCondition.Waiting("People"))
        assertEquals(ScanCondition.VaultImport, hub.conditions.value["Live Text"])
        hub.clearIf("Live Text", ScanCondition.VaultImport)
        assertNull(hub.conditions.value["Live Text"])
    }

    // --- The saved pause goes whenever the scan is no longer paused, by whatever road ---

    @Test
    fun theSavedPauseGoesWhenAPausedScanIsOnlySlowedAndStaysGoneWhenItThenRuns() {
        val hub = hub()
        hub.report("Smart search", ScanCondition.Paused(Reason.LOW_MEMORY), backoffMs = 5_000)
        hub.report("Smart search", ScanCondition.Slowed(Reason.LOW_MEMORY))
        assertNull(saved.last())
        val writes = saved.size
        hub.report("Smart search", ScanCondition.Running)
        assertEquals("nothing left to clear", writes, saved.size)
    }

    @Test
    fun theSavedPauseGoesWhenAPausedScanIsWaitingForTheGateOrIdle() {
        val a = hub()
        a.report("Smart search", ScanCondition.Paused(Reason.THERMAL), backoffMs = 5_000)
        a.report("Smart search", ScanCondition.Waiting("People"))
        assertNull(saved.last())
        val b = hub()
        b.report("Smart search", ScanCondition.Paused(Reason.THERMAL), backoffMs = 5_000)
        b.report("Smart search", ScanCondition.Idle)
        assertNull(saved.last())
    }

    @Test
    fun aPauseSavedByAnEarlierRunGoesAsSoonAsAScanReportsItRuns() {
        val hub = hub(SavedPause(Reason.THERMAL, sinceMs = now - 1_000, backoffMs = 20_000))
        hub.report("People", ScanCondition.Running)
        assertEquals(listOf<SavedPause?>(null), saved)
    }

    // --- Two runs under one name (an automatic pass and the Scan now that took over) ---

    @Test
    fun aRunThatIsNoLongerTheOwnerCannotClearOrChangeTheLineOfTheOneThatTookOver() {
        val hub = hub()
        hub.take("Smart search", owner1, ScanCondition.Running)
        hub.take("Smart search", owner2, ScanCondition.Waiting("People"))
        hub.report("Smart search", ScanCondition.Paused(Reason.THERMAL), backoffMs = 5_000, owner = owner1)
        assertEquals(ScanCondition.Waiting("People"), hub.conditions.value["Smart search"])
        hub.clear("Smart search", owner1)
        assertEquals(ScanCondition.Waiting("People"), hub.conditions.value["Smart search"])
        hub.report("Smart search", ScanCondition.Running, owner = owner2)
        assertEquals(ScanCondition.Running, hub.conditions.value["Smart search"])
        hub.clear("Smart search", owner2)
        assertNull(hub.conditions.value["Smart search"])
    }

    @Test
    fun differentNamesNeverTouchEachOther() {
        val hub = hub()
        hub.take("Smart search", owner1, ScanCondition.Waiting("People"))
        hub.take("People", owner2, ScanCondition.Running)
        hub.clear("People", owner2)
        assertEquals(ScanCondition.Waiting("People"), hub.conditions.value["Smart search"])
    }

    // --- Nothing reads the file until a scan needs it (the first reader of the hub is a screen on the main thread) ---

    @Test
    fun theSavedFileIsNotReadWhileTheLinesAreShown() {
        var reads = 0
        val hub = ScanStatusHub({ reads++; null }, { saved += it }, { now })
        hub.conditions.value
        hub.line("Smart search")
        hub.clear("Smart search")
        assertEquals(0, reads)
        hub.resumeBackoffMs()
        assertEquals(1, reads)
        hub.report("Smart search", ScanCondition.Paused(Reason.THERMAL), backoffMs = 5_000)
        hub.report("Smart search", ScanCondition.Running)
        assertEquals("read once", 1, reads)
    }
}

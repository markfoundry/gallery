package com.markfoundry.gallery.data

import com.markfoundry.gallery.perf.DeviceState
import com.markfoundry.gallery.perf.JobPriority
import com.markfoundry.gallery.perf.Pacing
import com.markfoundry.gallery.perf.Reason
import com.markfoundry.gallery.perf.SavedPause
import com.markfoundry.gallery.perf.ScanCondition
import com.markfoundry.gallery.perf.ScanGate
import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.gallery.perf.ScanPacer
import com.markfoundry.gallery.perf.ScanRunner
import com.markfoundry.gallery.perf.ScanStatusHub
import com.markfoundry.gallery.perf.Thermal
import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One pass of the location index: what it reads, when it saves, and when the phone or a newer list stops it. */
class PlacePassTest {
    private val items = (1L..10L).map { testItem(it) }
    private val reads = ArrayList<Long>()
    private val saves = ArrayList<Int>()

    private fun read(item: MediaItem) = LocationTable.Entry(item.modifiedSec, item.id.toFloat(), 1f).also { reads += item.id }

    private fun pacing(stopAfter: Int = Int.MAX_VALUE, mayStart: Boolean = true) = object : Pacing {
        var n = 0
        override fun mayStart() = mayStart
        override fun between(whenPaused: (Reason, Long) -> Unit): Boolean = ++n < stopAfter
    }

    private fun run(start: LocationTable = LocationTable.EMPTY, pacing: Pacing = Pacing.NONE, newer: () -> Boolean = { false }, list: List<MediaItem> = items, batch: Int = 4) =
        PlacePass.run(list, start, ::read, pacing, newer, { saves += it.size }, batch)

    @Test
    fun itReadsEveryNewPhotoOnceAndSavesAfterEachBatchAndAtTheEnd() {
        val t = run()
        assertEquals(10, t.size)
        assertEquals(items.map { it.id }, reads)
        assertEquals("saved at 4 and 8, then the last 2", listOf(4, 8, 10), saves)
    }

    @Test
    fun knownPhotosAndVideosAreNotRead_andAPhotoThatLeftTheLibraryIsForgotten() {
        val known = LocationTable.of(mapOf(1L to LocationTable.Entry(items[0].modifiedSec, 1f, 1f), 99L to LocationTable.Entry(5, 1f, 1f)))
        val withVideo = items + testItem(11, isVideo = true)
        val t = run(known, list = withVideo)
        assertFalse(1L in reads)
        assertFalse(11L in reads)
        assertEquals(9, reads.size)
        assertNull("gone from the library: gone from the table", t[99])
        assertEquals(10, t.size)
    }

    @Test
    fun aPassTheBudgetStopsKeepsWhatWasReadAndReadsNoMore() {
        val t = run(pacing = pacing(stopAfter = 3))
        assertEquals(listOf(1L, 2L, 3L), reads)
        assertEquals(3, t.size)
        assertEquals("what was read was saved", listOf(3), saves)
    }

    @Test
    fun aPhoneThatIsToBeLeftAloneCostsNothingButStillForgetsGonePhotos() {
        val known = LocationTable.of(mapOf(99L to LocationTable.Entry(5, 1f, 1f)))
        val t = run(known, pacing = pacing(mayStart = false))
        assertTrue(reads.isEmpty())
        assertEquals(0, t.size)
        assertEquals(listOf(0), saves)
    }

    @Test
    fun aNewerListStopsThePassAtOnce() {
        var calls = 0
        val t = run(newer = { ++calls > 2 })
        assertEquals(listOf(1L, 2L), reads)
        assertEquals(2, t.size)
    }

    @Test
    fun withNothingNewNothingIsSavedOrPaced() {
        val all = LocationTable.of(items.associate { it.id to LocationTable.Entry(it.modifiedSec, 1f, 1f) })
        assertFalse(PlacePass.hasWork(items, all))
        run(all, pacing = pacing(stopAfter = 1))
        assertTrue(reads.isEmpty())
        assertTrue(saves.isEmpty())
    }

    // --- Through the runner, as PlaceIndex.pass does it ---

    @Test
    fun placesIsPacedAtAutomaticPriorityAndLeavesThePausedLineWhenThePhoneIsHotButNeverTakesTheGate() {
        val hub = ScanStatusHub(null as SavedPause?, { }, { 0L })
        var device = DeviceState(thermalStatus = Thermal.SEVERE)
        val runner = ScanRunner(ScanGate(), hub) { job, owner, stop ->
            ScanPacer(job, { device }, { 0L }, { 0L }, { }, stop, { c, b -> hub.report(job.name, c, b, owner) }).also { it.begin() }
        }
        val other = runner.gate.tryAcquire(ScanJob("Smart search", JobPriority.MANUAL))!!
        val job = ScanJob("Places", JobPriority.AUTOMATIC)
        runner.paced(job, { false }) { pacing ->
            PlacePass.run(items, LocationTable.EMPTY, ::read, pacing, { false }, { saves += it.size })
        }
        assertTrue("another scan holds the gate and Places did not wait for it, nor push it out", !other.shouldYield())
        assertTrue(reads.isEmpty())
        assertEquals(ScanCondition.Paused(Reason.THERMAL), hub.conditions.value["Places"])
        // The phone cooled: the next sync reads, and the line goes.
        device = DeviceState()
        runner.paced(job, { false }) { pacing -> PlacePass.run(items, LocationTable.EMPTY, ::read, pacing, { false }, { saves += it.size }) }
        assertEquals(10, reads.size)
        assertNull(hub.conditions.value["Places"])
        other.close()
    }
}

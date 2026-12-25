package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.CleanupKind
import com.markfoundry.gallery.edit.IntRaster
import com.markfoundry.gallery.edit.Raster
import com.markfoundry.gallery.edit.TestImages
import com.markfoundry.gallery.testItem
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CleanupScannerTest {
    /** A library in memory: bytes per id, thumbnails per id, generations per id. */
    private class FakeSource : ScanSource {
        val bytes = HashMap<Long, ByteArray>()
        val thumbs = HashMap<Long, IntRaster>()
        val gens = HashMap<Long, Long>()
        val gps = HashSet<Long>()
        var opens = 0
        var thumbsRead = 0
        var onOpen: (Long) -> Unit = {}

        override fun generations(): Map<Long, Long> = gens
        override fun open(item: MediaItem): InputStream? {
            opens++
            onOpen(item.id)
            return bytes[item.id]?.let(::ByteArrayInputStream)
        }
        override fun thumbnail(item: MediaItem): Raster? {
            thumbsRead++
            return thumbs[item.id]
        }
        override fun hasLocation(item: MediaItem) = item.id in gps
    }

    private val burst = TestImages.scene(96, 72, seed = 3)

    /** 1, 2, 3 are byte-identical; 4 is the same size but different bytes; 5 and 6 are a burst; 7 is unique. */
    private fun library(source: FakeSource): List<MediaItem> {
        val same = ByteArray(1000) { (it % 7).toByte() }
        val other = ByteArray(1000) { (it % 5).toByte() }
        val items = listOf(
            testItem(1, sizeBytes = 1000, takenMs = 10_000_000).copy(relativePath = "Pictures/WhatsApp/"),
            testItem(2, sizeBytes = 1000, takenMs = 20_000_000),
            testItem(3, sizeBytes = 1000, takenMs = 30_000_000).copy(relativePath = "Download/"),
            testItem(4, sizeBytes = 1000, takenMs = 40_000_000),
            testItem(5, sizeBytes = 5000, takenMs = 50_000_000),
            testItem(6, sizeBytes = 6000, takenMs = 50_002_000),
            testItem(7, sizeBytes = 7000, takenMs = 90_000_000),
        )
        listOf(1L, 2L, 3L).forEach { source.bytes[it] = same }
        source.bytes[4] = other
        for (it in items) {
            source.gens[it.id] = 1
            source.thumbs[it.id] = TestImages.scene(96, 72, seed = 100 + it.id.toInt())
        }
        source.thumbs[5] = burst
        source.thumbs[6] = TestImages.recompress(burst, 0.5f)
        return items
    }

    /** Design 5.35: same resolution and size, so the oldest copy is kept even outside the Camera folder. */
    @Test
    fun findsExactDuplicatesAndKeepsTheOldestCopy() = runBlocking {
        val source = FakeSource()
        val report = CleanupScanner(source, MemoryHashStore()).scan(library(source))
        val set = report.duplicates.single()
        assertEquals(1L, set.keeper.id)
        assertEquals(setOf(2L, 3L), set.others.map { it.id }.toSet())
        assertEquals(2000L, report.defaultBytes)
        // Only the four same-size files were read; 5, 6 and 7 never were.
        assertEquals(4, source.opens)
    }

    @Test
    fun findsTheBurstButNotTheDuplicateCopiesAgain() = runBlocking {
        val source = FakeSource()
        val report = CleanupScanner(source, MemoryHashStore()).scan(library(source))
        assertEquals(listOf(listOf(5L, 6L)), report.similar.map { s -> s.items.map { it.id } })
        val inSimilar = report.similar.flatMap { it.items }.map { it.id }
        assertFalse(1L in inSimilar || 3L in inSimilar)
    }

    @Test
    fun aRescanReadsNothingThatDidNotChange() = runBlocking {
        val source = FakeSource()
        val store = MemoryHashStore()
        val items = library(source)
        CleanupScanner(source, store).scan(items)
        val scanner = CleanupScanner(source, store)
        val again = scanner.scan(items)
        assertEquals(0, scanner.lastReads)
        assertEquals(1, again.duplicates.size)
    }

    @Test
    fun aNewOrChangedFileIsTheOnlyOneReadAgain() = runBlocking {
        val source = FakeSource()
        val store = MemoryHashStore()
        val items = library(source)
        CleanupScanner(source, store).scan(items)
        // Item 4 is rewritten in place (new bytes, new generation, new time); item 8 is new.
        source.bytes[4] = ByteArray(1000) { (it % 7).toByte() }
        source.gens[4] = 2
        source.gens[8] = 1
        source.thumbs[8] = TestImages.scene(96, 72, seed = 8)
        val changed = items.map { if (it.id == 4L) it.copy(modifiedSec = it.modifiedSec + 60) else it } + testItem(8, sizeBytes = 8000)
        val scanner = CleanupScanner(source, store)
        val report = scanner.scan(changed)
        // Item 4: hash + thumbnail; item 8: thumbnail only.
        assertEquals(3, scanner.lastReads)
        assertEquals(setOf(1L, 2L, 3L, 4L), report.duplicates.single().items.map { it.id }.toSet())
    }

    @Test
    fun aFavouriteToggleDoesNotCauseARehash() = runBlocking {
        val source = FakeSource()
        val store = MemoryHashStore()
        val items = library(source)
        CleanupScanner(source, store).scan(items)
        // Any row update bumps the generation; size and modified time stay.
        source.gens[2] = 9
        val scanner = CleanupScanner(source, store)
        scanner.scan(items.map { if (it.id == 2L) it.copy(favorite = true) else it })
        assertEquals(0, scanner.lastReads)
    }

    @Test
    fun removedItemsLeaveTheIndex() = runBlocking {
        val source = FakeSource()
        val store = MemoryHashStore()
        val items = library(source)
        CleanupScanner(source, store).scan(items)
        CleanupScanner(source, store).scan(items.filter { it.id != 3L })
        assertFalse(3L in store.records)
    }

    @Test
    fun aCancelledScanKeepsItsWorkAndResumes() = runBlocking {
        val source = FakeSource()
        val store = MemoryHashStore()
        val items = library(source)
        source.onOpen = { id -> if (id == 3L) throw CancellationException("left the screen") }
        try {
            CleanupScanner(source, store, batchSize = 2).scan(items)
            fail("expected cancellation")
        } catch (_: CancellationException) {
        }
        val hashed = store.records.values.count { it.sha256 != null }
        assertTrue("kept $hashed", hashed >= 2)
        source.onOpen = {}
        source.opens = 0
        val report = CleanupScanner(source, store, batchSize = 2).scan(items)
        assertEquals(4 - hashed, source.opens)
        assertEquals(1, report.duplicates.size)
    }

    @Test
    fun unreadableFilesAreSkippedNotFatal() = runBlocking {
        val source = FakeSource()
        val items = library(source)
        source.bytes.remove(4)
        source.onOpen = { id -> if (id == 1L) throw java.io.IOException("gone") }
        val report = CleanupScanner(source, MemoryHashStore()).scan(items)
        assertEquals(setOf(2L, 3L), report.duplicates.single().items.map { it.id }.toSet())
    }

    @Test
    fun progressRisesToDoneInOrder() = runBlocking {
        val source = FakeSource()
        val seen = ArrayList<ScanProgress>()
        CleanupScanner(source, MemoryHashStore(), batchSize = 2).scan(library(source)) { seen += it }
        assertEquals(ScanPhase.DONE, seen.last().phase)
        val phases = seen.map { it.phase }
        assertEquals(phases.sortedBy { it.ordinal }, phases)
        for (phase in ScanPhase.entries) {
            val done = seen.filter { it.phase == phase }.map { it.done }
            assertEquals(done.sorted(), done)
        }
    }

    @Test
    fun locationIsReadOnlyForDuplicateMembersAndDecidesOnlyTies() = runBlocking {
        val source = FakeSource()
        // 2 and 3 are added in the same second, both in the camera folder: the location decides between them.
        val items = library(source).filter { it.id != 1L }.map { if (it.id == 3L) it.copy(relativePath = "DCIM/Camera/", addedSec = 20_000) else it }
        source.gps += 3L
        val store = MemoryHashStore()
        val report = CleanupScanner(source, store).scan(items)
        assertEquals(3L, report.duplicates.single().keeper.id)
        assertEquals(null, store.records.getValue(7).hasLocation)
    }

    @Test
    fun upToCountsEachItemOnceAndNeverAKeeper() {
        val a = testItem(1, sizeBytes = 100)
        val b = testItem(2, sizeBytes = 100)
        val big = testItem(3, sizeBytes = 20_000_000)
        val report = CleanupReport(
            duplicates = listOf(com.markfoundry.gallery.domain.DuplicateSet("x", a, listOf(b))),
            large = listOf(big, b),
            screenshots = listOf(b),
        )
        assertEquals(20_000_100L, report.upToBytes)
        assertEquals(100L, report.defaultBytes)
    }

    @Test
    fun partialReportsArriveInTheDesignOrder() = runBlocking {
        val source = FakeSource()
        val partials = ArrayList<CleanupReport>()
        val final = CleanupScanner(source, MemoryHashStore()).scan(library(source), onPartial = { partials += it })
        // Screenshots and large files first (no reading), then duplicates; similar and blurry only in the finished one.
        assertEquals(listOf(setOf(CleanupKind.SCREENSHOTS, CleanupKind.LARGE), setOf(CleanupKind.SCREENSHOTS, CleanupKind.LARGE, CleanupKind.DUPLICATES)), partials.map { it.ready })
        assertEquals(1, partials[1].duplicates.size)
        assertTrue(partials.none { it.complete })
        assertTrue(final.complete)
        assertEquals(1, final.similar.size)
    }

    @Test
    fun theLiveReportDropsWhatLeftTheLibraryAndIgnoredSets() = runBlocking {
        val source = FakeSource()
        val items = library(source)
        val report = CleanupScanner(source, MemoryHashStore()).scan(items)
        fun byId(list: List<MediaItem>) = list.associateBy { it.id }
        // The keeper (1) went to Trash: the next copy in keeper order keeps the set.
        val noKeeper = report.live(byId(items.filter { it.id != 1L }))
        assertEquals(2L, noKeeper.duplicates.single().keeper.id)
        assertEquals(listOf(3L), noKeeper.duplicates.single().others.map { it.id })
        // Two of three copies gone: nothing left to compare.
        assertTrue(report.live(byId(items.filter { it.id != 1L && it.id != 2L })).duplicates.isEmpty())
        // One frame of the burst gone: the set goes too.
        assertTrue(report.live(byId(items.filter { it.id != 6L })).similar.isEmpty())
        // The library's current copy is shown (a favourite set since the scan).
        val fav = items.map { if (it.id == 5L) it.copy(favorite = true) else it }
        assertTrue(report.live(byId(fav)).similar.single().items.first { it.id == 5L }.favorite)
        val ignored = report.live(byId(items), ignored = setOf(report.duplicates.single().key, report.similar.single().key))
        assertTrue(ignored.duplicates.isEmpty() && ignored.similar.isEmpty())
        assertEquals(0L, ignored.upToBytes - ignored.screenshots.sumOf { it.sizeBytes } - ignored.large.sumOf { it.sizeBytes } - ignored.blurry.sumOf { it.item.sizeBytes })
    }

    /** Review P1 #13: a copy edited elsewhere since it was hashed is no longer "byte-identical". */
    @Test
    fun theLiveReportDropsMembersThatChangedSinceTheyWereHashed() = runBlocking {
        val source = FakeSource()
        val items = library(source)
        val report = CleanupScanner(source, MemoryHashStore()).scan(items)
        fun byId(list: List<MediaItem>) = list.associateBy { it.id }
        // Copy 3 was rewritten in place (same size, new time): it leaves the set, the other two stay.
        val edited = items.map { if (it.id == 3L) it.copy(modifiedSec = it.modifiedSec + 60) else it }
        val set = report.live(byId(edited)).duplicates.single()
        assertEquals(listOf(1L, 2L), set.items.map { it.id })
        // The keeper changed size: it is dropped before the keeper is chosen, so 2 keeps and 3 is the copy.
        val keeperEdited = items.map { if (it.id == 1L) it.copy(sizeBytes = 999) else it }
        val next = report.live(byId(keeperEdited)).duplicates.single()
        assertEquals(2L, next.keeper.id)
        assertEquals(listOf(3L), next.others.map { it.id })
        // Similar shots and blurry photos are judged on what was hashed too.
        val frameEdited = items.map { if (it.id == 6L) it.copy(modifiedSec = it.modifiedSec + 1) else it }
        assertTrue(report.live(byId(frameEdited)).similar.isEmpty())
        val blurred = report.blurry.firstOrNull()?.item
        if (blurred != null) {
            val changed = items.map { if (it.id == blurred.id) it.copy(sizeBytes = it.sizeBytes + 1) else it }
            assertTrue(report.live(byId(changed)).blurry.none { it.item.id == blurred.id })
        }
        // A favourite toggle changes neither size nor time: nothing is dropped.
        val fav = items.map { if (it.id == 2L) it.copy(favorite = true) else it }
        assertEquals(3, report.live(byId(fav)).duplicates.single().items.size)
    }

    /** Design 5.34: "The total equals the sum of what would be removed with default selections". */
    @Test
    fun theHeadlineCountsTheDefaultSelectionAndOnlyFallsBackWhenNothingIsPreselected() {
        val a = testItem(1, sizeBytes = 100)
        val b = testItem(2, sizeBytes = 100)
        val big = testItem(3, sizeBytes = 20_000_000)
        val withCopies = CleanupReport(
            duplicates = listOf(com.markfoundry.gallery.domain.DuplicateSet("x", a, listOf(b))),
            large = listOf(big),
            screenshots = listOf(testItem(4, sizeBytes = 5_000)),
        )
        assertEquals(CleanupTotal(100L, preselected = true), withCopies.total)
        // No duplicates: nothing is pre-selected, so the headline says what there is to review instead of "0 B".
        val reviewOnly = CleanupReport(large = listOf(big))
        assertEquals(CleanupTotal(20_000_000L, preselected = false), reviewOnly.total)
        assertEquals(CleanupTotal(0L, preselected = false), CleanupReport().total)
    }

    @Test
    fun ignoredSetsAreKeptByTheStore() {
        val store = MemoryHashStore()
        store.setIgnored("d:x", true)
        store.setIgnored("s:5", true)
        store.setIgnored("d:x", false)
        assertEquals(setOf("s:5"), store.ignoredSets())
    }

    @Test
    fun toolStatusFollowsTheAnalysis() {
        val a = testItem(1, sizeBytes = 2_000_000)
        val b = testItem(2, sizeBytes = 2_000_000)
        assertEquals(null, CleanupState().toolStatus())
        assertEquals("Checking...", CleanupState(running = true, report = CleanupReport(ready = setOf(CleanupKind.LARGE))).toolStatus())
        val found = CleanupReport(duplicates = listOf(com.markfoundry.gallery.domain.DuplicateSet("x", a, listOf(b))), large = listOf(testItem(3, sizeBytes = 200_000_000)))
        // The Library card shows the same number as the overview headline (the default selection).
        assertEquals("2 MB found", CleanupState(report = found, running = true).toolStatus())
        assertEquals("200 MB to review", CleanupState(report = CleanupReport(large = listOf(testItem(3, sizeBytes = 200_000_000)))).toolStatus())
        assertEquals("Nothing to clean", CleanupState(report = CleanupReport()).toolStatus())
    }

    @Test
    fun freshnessNeedsTheSizeAndOneOfGenerationOrTime() {
        val item = testItem(1, sizeBytes = 10, modifiedSec = 5)
        val r = HashRecord(1, generation = 3, size = 10, modifiedSec = 5)
        assertTrue(ScanDiff.isFresh(r, item, 3))
        assertTrue(ScanDiff.isFresh(r, item, 4))
        assertFalse(ScanDiff.isFresh(r, item.copy(modifiedSec = 6), 4))
        assertFalse(ScanDiff.isFresh(r, item.copy(sizeBytes = 11), 3))
        assertFalse(ScanDiff.isFresh(null, item, 3))
    }

    // --- Pacing (perf/): the phone-friendly layer must never change what the analysis finds ---

    @Test
    fun aThrottledScanReportsAndStoresExactlyWhatAnUnthrottledScanDoes() = runBlocking {
        val plainSource = FakeSource()
        val plainStore = MemoryHashStore()
        val plain = CleanupScanner(plainSource, plainStore, batchSize = 2).scan(library(plainSource))

        var wall = 0L
        var cpu = 0L
        val sleeps = ArrayList<Long>()
        val pacer = com.markfoundry.gallery.perf.ScanPacer(
            job = com.markfoundry.gallery.perf.ScanJob("Cleanup", com.markfoundry.gallery.perf.JobPriority.USER),
            state = { com.markfoundry.gallery.perf.DeviceState() }, now = { wall }, cpuMs = { cpu },
            sleep = { ms ->
                sleeps += ms
                wall += ms
            },
        )
        val source = FakeSource().also { s ->
            // Reading a file or a thumbnail costs 15 ms of wall time and 15 ms of CPU.
            s.onOpen = {
                wall += 15
                cpu += 15
            }
        }
        val store = MemoryHashStore()
        val paced = CleanupScanner(source, store, batchSize = 2, pacing = pacer).scan(library(source))

        assertTrue("the pacer never slept", sleeps.isNotEmpty())
        assertEquals(plain.duplicates.map { it.keeper.id to it.others.map { o -> o.id } }, paced.duplicates.map { it.keeper.id to it.others.map { o -> o.id } })
        assertEquals(plain.similar.map { s -> s.items.map { it.id } }, paced.similar.map { s -> s.items.map { it.id } })
        assertEquals(plain.blurry.map { it.item.id to it.level }, paced.blurry.map { it.item.id to it.level })
        assertEquals(plainStore.records, store.records)
    }

    @Test
    fun aScanThatYieldsKeepsWhatItHashedAndTheNextScanOnlyReadsTheRest() = runBlocking {
        val source = FakeSource()
        val items = library(source)
        val store = MemoryHashStore()
        var asked = 0
        val yieldAfterTwo = object : com.markfoundry.gallery.perf.Pacing {
            override fun between(whenPaused: (com.markfoundry.gallery.perf.Reason, Long) -> Unit) = ++asked < 3
        }
        try {
            CleanupScanner(source, store, batchSize = 50, pacing = yieldAfterTwo).scan(items)
            fail("expected the scan to yield")
        } catch (_: com.markfoundry.gallery.perf.ScanYielded) {
        }
        assertEquals(3, store.records.size)
        source.opens = 0
        source.thumbsRead = 0
        val finished = CleanupScanner(source, store).scan(items)
        // Four same-size files in all, three already hashed; every photo's thumbnail is still to read.
        assertEquals(1, source.opens)
        assertEquals(7, source.thumbsRead)
        assertEquals(1, finished.duplicates.size)
    }
}

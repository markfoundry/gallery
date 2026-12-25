package com.markfoundry.gallery.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannerTest {
    private val s = Synth(7)
    private val asha = s.unit()
    private val rohan = s.unit()

    /** Photos 1..n, Asha in every photo, Rohan in every third. */
    private fun world(n: Int) = FakeWorld(
        (1L..n).associateWith { p -> listOfNotNull(result(s.face(asha), slot(0)), if (p % 3 == 0L) result(s.face(rohan), slot(1)) else null) }.toMutableMap(),
    )

    private fun scanner(h: EngineHarness, lib: FakeLibrary, w: FakeWorld, batch: Int = 10) =
        Scanner({ h.enabled }, lib, w, w, h.engine, batchSize = batch, mergeEvery = 2)

    @Test
    fun nothingRunsBeforeConsent() {
        val h = EngineHarness(enabled = false)
        val w = world(5)
        val lib = FakeLibrary((5L downTo 1L).toList())
        assertEquals(ScanOutcome.NOT_ENABLED, scanner(h, lib, w).run())
        assertEquals(0, w.opened)
        assertEquals(0, w.decodes)
        assertEquals(0, h.opens)
        assertEquals(ScanPhase.NOT_ENABLED, h.engine.progress.value.phase)
    }

    @Test
    fun missingModelsStopBeforeAnyWork() {
        val h = EngineHarness()
        val w = world(5).also { it.status = ModelStatus.MISSING }
        assertEquals(ScanOutcome.MODEL_MISSING, scanner(h, FakeLibrary(listOf(1L)), w).run())
        assertEquals(0, w.decodes)
        assertEquals(0, h.opens)
        w.status = ModelStatus.BROKEN
        assertEquals(ScanOutcome.MODEL_FAILED, scanner(h, FakeLibrary(listOf(1L)), w).run())
    }

    @Test
    fun withoutPhotoAccessNothingIsForgotten() {
        val h = EngineHarness()
        val w = world(6)
        val lib = FakeLibrary((6L downTo 1L).toList())
        scanner(h, lib, w).run()
        val before = h.tables.faces.size
        lib.access = false
        lib.ids = emptyList()
        assertEquals(ScanOutcome.NO_ACCESS, scanner(h, lib, w).run())
        assertEquals(before, h.tables.faces.size)
    }

    @Test
    fun anUnreadableLibraryForgetsNothingAndAsksForARetry() {
        val h = EngineHarness()
        val w = world(6)
        val lib = FakeLibrary((6L downTo 1L).toList())
        scanner(h, lib, w).run()
        val p = h.engine.people().first().id
        h.engine.rename(p, "Asha")
        val faces = h.tables.faces.size
        lib.unreadable = true
        w.decodes = 0
        assertEquals(ScanOutcome.LIBRARY_UNREADABLE, scanner(h, lib, w).run())
        assertEquals(faces, h.tables.faces.size)
        assertEquals(6, h.tables.photos.size)
        assertEquals("Asha", h.engine.person(p)!!.summary.name)
        assertEquals(0, w.decodes)
        // Not reported as a wipe: the screens keep showing People.
        assertEquals(ScanPhase.IDLE, h.engine.progress.value.phase)
    }

    @Test
    fun aLibraryThatReadsAsEmptyKeepsEveryFace() {
        val h = EngineHarness()
        val w = world(9)
        val lib = FakeLibrary((9L downTo 1L).toList())
        scanner(h, lib, w).run()
        val faces = h.tables.faces.size
        lib.ids = emptyList()
        assertEquals(ScanOutcome.DONE, scanner(h, lib, w).run())
        assertEquals(faces, h.tables.faces.size)
        assertEquals(listOf(9, 3), h.engine.people().map { it.photoCount })
    }

    @Test
    fun underPartialAccessADeletedPhotoLosesItsFacesAfterTheGrace() {
        val h = EngineHarness(now = 5_000_000_000L)
        val w = world(9)
        val lib = FakeLibrary((9L downTo 1L).toList())
        scanner(h, lib, w).run()
        lib.full = false
        // Photos 1..3 were deleted in another app (or unselected: the app cannot tell).
        lib.ids = (9L downTo 4L).toList()
        scanner(h, lib, w).run()
        assertEquals(9, h.tables.photos.size)
        h.now += ForgetGuard.PARTIAL_GRACE_MS
        scanner(h, lib, w).run()
        assertEquals((4L..9L).toSet(), h.tables.photos.keys)
        assertTrue(h.tables.faces.values.none { it.photoId <= 3L })
    }

    @Test
    fun scansInBatchesWithOneTransactionAndCheckpointEach() {
        val h = EngineHarness()
        val w = world(25)
        val seen = ArrayList<ScanProgress>()
        assertEquals(ScanOutcome.DONE, scanner(h, FakeLibrary((25L downTo 1L).toList()), w).run(onProgress = { seen += it }))
        assertEquals(25, h.tables.photos.size)
        assertEquals(listOf(0, 10, 20, 25), seen.filter { it.phase == ScanPhase.RUNNING }.map { it.done })
        assertEquals(ScanProgress(ScanPhase.DONE, 25, 25), seen.last())
        val people = h.engine.people()
        assertEquals(listOf(25, 8), people.map { it.photoCount })
        assertEquals(1, w.opened)
    }

    @Test
    fun aStoppedScanResumesFromItsCheckpoint() {
        val h = EngineHarness()
        val w = world(30)
        val lib = FakeLibrary((30L downTo 1L).toList())
        var decodes = 0
        assertEquals(ScanOutcome.STOPPED, scanner(h, lib, w).run(shouldStop = { ++decodes > 14 }))
        // The batch in progress was kept (14 photos), nothing else.
        assertEquals(14, h.tables.photos.size)
        assertEquals(ScanPhase.IDLE, h.engine.progress.value.phase)
        assertEquals(14, h.engine.progress.value.done)
        w.decodes = 0
        assertEquals(ScanOutcome.DONE, scanner(h, lib, w).run())
        assertEquals(16, w.decodes)
        assertEquals(30, h.tables.photos.size)
    }

    @Test
    fun aKilledProcessLosesOnlyTheBatchInProgress() {
        val h = EngineHarness()
        val w = world(30)
        val lib = FakeLibrary((30L downTo 1L).toList())
        w.beforeDecode = { if (it == 15L) throw OutOfMemoryError("killed") }
        try {
            scanner(h, lib, w).run()
        } catch (_: OutOfMemoryError) {
        }
        // Photos 30..21 were one committed batch; 20..16 were in memory only.
        assertEquals((21L..30L).toSet(), h.tables.photos.keys)
        // A new process loads only what was committed and carries on.
        val h2 = EngineHarness(tables = h.tables, cipher = h.cipher)
        w.beforeDecode = {}
        w.decodes = 0
        assertEquals(ScanOutcome.DONE, scanner(h2, lib, w).run())
        assertEquals(20, w.decodes)
        assertEquals(30, h2.tables.photos.size)
    }

    @Test
    fun photosThatLeaveTheLibraryLoseTheirFaces() {
        val h = EngineHarness()
        val w = world(9)
        val lib = FakeLibrary((9L downTo 1L).toList())
        scanner(h, lib, w).run()
        assertEquals(listOf(9, 3), h.engine.people().map { it.photoCount })
        // Trashed, hidden or vaulted photos are still seen but no longer scannable: they go at once.
        lib.ids = (9L downTo 4L).toList()
        lib.excluded = setOf(1L, 2L, 3L)
        assertEquals(ScanOutcome.DONE, scanner(h, lib, w).run())
        assertEquals(6, h.engine.people().first().photoCount)
        assertTrue(h.tables.faces.values.none { it.photoId <= 3L })
        assertFalse(3L in h.tables.photos)
    }

    @Test
    fun photosDeletedElsewhereKeepTheirFacesForTheGrace() {
        val h = EngineHarness(now = 1_000 * 86_400_000L)
        val w = world(9)
        val lib = FakeLibrary((9L downTo 1L).toList())
        scanner(h, lib, w).run()
        // Gone from every list (deleted by another app, or on a card that is out): owner decision 25 Dec, never at once.
        lib.ids = (9L downTo 4L).toList()
        scanner(h, lib, w).run()
        assertEquals(9, h.tables.photos.size)
        h.now += ForgetGuard.PARTIAL_GRACE_MS
        scanner(h, lib, w).run()
        assertEquals(6, h.tables.photos.size)
        assertFalse(3L in h.tables.photos)
    }

    @Test
    fun underPartialAccessUnselectedPhotosKeepTheirFaces() {
        val h = EngineHarness()
        val w = world(9)
        val lib = FakeLibrary((9L downTo 1L).toList())
        scanner(h, lib, w).run()
        // The user picks "selected photos only": 1..3 are no longer visible, 4 is in a hidden album.
        lib.full = false
        lib.ids = (9L downTo 5L).toList()
        lib.excluded = setOf(4L)
        scanner(h, lib, w).run()
        assertEquals(8, h.tables.photos.size)
        assertFalse(4L in h.tables.photos)
        assertEquals(8, h.engine.people().first().photoCount)
    }

    @Test
    fun anEditedPhotoIsScannedAgainAndUnreadableOnesAreNotRetried() {
        val h = EngineHarness()
        val w = world(6)
        w.unreadable += 2L
        val lib = FakeLibrary((6L downTo 1L).toList())
        scanner(h, lib, w).run()
        assertTrue(h.tables.photos.getValue(2L).failed)
        w.decodes = 0
        scanner(h, lib, w).run()
        assertEquals(0, w.decodes)
        lib.versions[4L] = 2
        scanner(h, lib, w).run()
        assertEquals(1, w.decodes)
        assertEquals(2L, h.tables.photos.getValue(4L).version)
    }

    @Test
    fun deleteAllDuringAScanNeverRecreatesData() {
        val h = EngineHarness()
        val w = world(30)
        val lib = FakeLibrary((30L downTo 1L).toList())
        w.beforeDecode = { photo ->
            if (photo == 15L) {
                // The user confirms "Delete all face data" while photo 15 is being read.
                h.enabled = false
                h.engine.wipe { h.tables = InMemoryFaceTables() }
            }
        }
        assertEquals(ScanOutcome.WIPED, scanner(h, lib, w).run())
        assertTrue(h.tables.faces.isEmpty())
        assertTrue(h.tables.photos.isEmpty())
        assertTrue(h.engine.people().isEmpty())
    }

    @Test
    fun aLateBatchFromBeforeTheWipeIsRefused() {
        val h = EngineHarness()
        val oldEpoch = h.engine.epoch
        h.engine.wipe { h.tables = InMemoryFaceTables() }
        val batch = listOf(PhotoOutcome(ScanItem(1, 1), listOf(result(s.face(asha)))))
        assertFalse(h.engine.applyBatch(oldEpoch, batch))
        assertTrue(h.tables.faces.isEmpty())
        assertTrue(h.engine.applyBatch(h.engine.epoch, batch))
        assertEquals(1, h.tables.faces.size)
    }

    @Test
    fun anotherEmbeddingModelStartsOver() {
        val h = EngineHarness()
        val w = world(6)
        val lib = FakeLibrary((6L downTo 1L).toList())
        scanner(h, lib, w).run()
        val p = h.engine.people().first().id
        h.engine.rename(p, "Asha")
        w.fingerprintValue = "sface-v2"
        w.decodes = 0
        scanner(h, lib, w).run()
        assertEquals(6, w.decodes)
        assertNull(h.engine.people().firstOrNull { it.name == "Asha" })
        assertEquals("sface-v2", h.tables.meta[FaceStore.META_MODEL])
    }

    @Test
    fun aModelErrorMidScanKeepsWhatWasDone() {
        val h = EngineHarness()
        val w = world(12).also { it.modelErrorOn = 5L }
        val lib = FakeLibrary((12L downTo 1L).toList())
        assertEquals(ScanOutcome.MODEL_FAILED, scanner(h, lib, w, batch = 4).run())
        // 12..9 was a full batch; 8..6 were done before photo 5 failed and are kept too.
        assertEquals((6L..12L).toSet(), h.tables.photos.keys)
        assertEquals(ScanPhase.MODEL_FAILED, h.engine.progress.value.phase)
    }

    // --- Pacing (perf/): the phone-friendly layer must never change what a scan finds ---

    private fun pacedScanner(
        h: EngineHarness, lib: FakeLibrary, w: FakeWorld, pacing: com.markfoundry.gallery.perf.Pacing, batch: Int = 4,
        clock: () -> Long = { 0L }, minOpenMs: Long = 0L,
    ) = Scanner({ h.enabled }, lib, w, w, h.engine, batchSize = batch, mergeEvery = 2, pacing = pacing, now = clock, minOpenMs = minOpenMs)

    private fun summary(h: EngineHarness) = h.tables.faces.values.map { "${it.photoId}:${it.box.x},${it.box.y}:${it.personId != null}" }.sorted() +
        h.engine.people().map { "person:${it.name}:${h.engine.photosOfPerson(it.id).sorted()}" }.sorted()

    @Test
    fun aThrottledScanFindsExactlyWhatAnUnthrottledScanFinds() {
        val plain = EngineHarness()
        pacedScanner(plain, FakeLibrary((12L downTo 1L).toList()), world(12), com.markfoundry.gallery.perf.Pacing.NONE).run()

        val paced = EngineHarness()
        var wall = 0L
        var cpu = 0L
        val sleeps = ArrayList<Long>()
        val pacer = com.markfoundry.gallery.perf.ScanPacer(
            job = com.markfoundry.gallery.perf.ScanJob("People", com.markfoundry.gallery.perf.JobPriority.AUTOMATIC),
            state = { com.markfoundry.gallery.perf.DeviceState() }, now = { wall }, cpuMs = { cpu },
            sleep = { ms ->
                sleeps += ms
                wall += ms
            },
        )
        val w = world(12)
        // Each photo costs 30 ms of wall time and 50 ms of CPU.
        w.beforeDecode = {
            wall += 30
            cpu += 50
        }
        assertEquals(ScanOutcome.DONE, pacedScanner(paced, FakeLibrary((12L downTo 1L).toList()), w, pacer).run())
        assertTrue("the pacer never slept", sleeps.sum() > 12 * 30)
        assertEquals(summary(plain), summary(paced))
        assertEquals(12, paced.tables.photos.size)
    }

    @Test
    fun aPacerThatStopsTheScanKeepsEveryPhotoDoneAndTheNextScanResumes() {
        val h = EngineHarness()
        val w = world(10)
        val lib = FakeLibrary((10L downTo 1L).toList())
        var seen = 0
        val stopAfterSix = object : com.markfoundry.gallery.perf.Pacing {
            override fun between(whenPaused: (com.markfoundry.gallery.perf.Reason, Long) -> Unit) = ++seen < 6
        }
        assertEquals(ScanOutcome.STOPPED, pacedScanner(h, lib, w, stopAfterSix).run())
        // Four in the first batch, two in the second: all six are in the database.
        assertEquals((5L..10L).toSet(), h.tables.photos.keys)
        w.decodes = 0
        assertEquals(ScanOutcome.DONE, pacedScanner(h, lib, w, com.markfoundry.gallery.perf.Pacing.NONE).run())
        assertEquals(4, w.decodes)
        assertEquals(10, h.tables.photos.size)
    }

    @Test
    fun theTwoModelsAreLetGoOfAfterALongPauseAndOpenedAgain() {
        val h = EngineHarness()
        val w = world(8)
        var photo = 0
        val pacing = object : com.markfoundry.gallery.perf.Pacing {
            override fun between(whenPaused: (com.markfoundry.gallery.perf.Reason, Long) -> Unit): Boolean {
                photo++
                if (photo == 2) whenPaused(com.markfoundry.gallery.perf.Reason.THERMAL, 10_000)
                if (photo == 5) whenPaused(com.markfoundry.gallery.perf.Reason.THERMAL, 90_000)
                return true
            }
        }
        assertEquals(ScanOutcome.DONE, pacedScanner(h, FakeLibrary((8L downTo 1L).toList()), w, pacing).run())
        assertEquals(2, w.opened)
        assertEquals(8, h.tables.photos.size)
    }

    @Test
    fun aModelThatCannotBeOpenedAgainStopsTheScanToTryLaterAndKeepsEarlierPhotos() {
        val h = EngineHarness()
        val w = world(8)
        val provider = object : ModelProvider by w {
            var opens = 0
            override fun open(): FacePipeline = if (++opens > 1) throw IllegalStateException("ONNX: out of memory") else w.open()
        }
        var photo = 0
        val pacing = object : com.markfoundry.gallery.perf.Pacing {
            override fun between(whenPaused: (com.markfoundry.gallery.perf.Reason, Long) -> Unit): Boolean {
                if (++photo == 3) whenPaused(com.markfoundry.gallery.perf.Reason.LOW_MEMORY, 0)
                return true
            }
        }
        val out = Scanner({ h.enabled }, FakeLibrary((8L downTo 1L).toList()), w, provider, h.engine, batchSize = 4, pacing = pacing, minOpenMs = 0).run()
        // Memory was short a moment ago: a reopen that fails is a reason to try again later, not a broken model.
        assertEquals(ScanOutcome.STOPPED, out)
        assertEquals((6L..8L).toSet(), h.tables.photos.keys)
        assertTrue(h.engine.progress.value.phase != ScanPhase.MODEL_FAILED)
        // The next scan opens the models again and finishes.
        assertEquals(ScanOutcome.DONE, pacedScanner(h, FakeLibrary((8L downTo 1L).toList()), w, com.markfoundry.gallery.perf.Pacing.NONE).run())
        assertEquals(8, h.tables.photos.size)
    }

    @Test
    fun theFirstPausedRoundSavesWhatTheBatchHoldsSoAKillDuringTheWaitLosesNothing() {
        val h = EngineHarness()
        val w = world(8)
        var photo = 0
        val savedAtPause = ArrayList<Int>()
        val pacing = object : com.markfoundry.gallery.perf.Pacing {
            override fun between(whenPaused: (com.markfoundry.gallery.perf.Reason, Long) -> Unit): Boolean {
                if (++photo == 3) {
                    whenPaused(com.markfoundry.gallery.perf.Reason.THERMAL, 0)
                    // The scan waits here, with three photos of a batch of four analysed: they must already be saved.
                    savedAtPause += h.tables.photos.size
                    whenPaused(com.markfoundry.gallery.perf.Reason.THERMAL, 5_000)
                }
                return true
            }
        }
        assertEquals(ScanOutcome.DONE, pacedScanner(h, FakeLibrary((8L downTo 1L).toList()), w, pacing).run())
        assertEquals(listOf(3), savedAtPause)
        assertEquals(8, h.tables.photos.size)
    }

    @Test
    fun aMemoryBlipRightAfterTheModelsOpenedDoesNotCloseAndReopenThem() {
        val h = EngineHarness()
        val w = world(12)
        var wall = 0L
        var photo = 0
        val pacing = object : com.markfoundry.gallery.perf.Pacing {
            override fun between(whenPaused: (com.markfoundry.gallery.perf.Reason, Long) -> Unit): Boolean {
                wall += 3_000
                if (++photo % 2 == 0) whenPaused(com.markfoundry.gallery.perf.Reason.LOW_MEMORY, 0)
                return true
            }
        }
        assertEquals(ScanOutcome.DONE, pacedScanner(h, FakeLibrary((12L downTo 1L).toList()), w, pacing, clock = { wall }, minOpenMs = 60_000).run())
        assertEquals("opened once, not every blip", 1, w.opened)
    }
}

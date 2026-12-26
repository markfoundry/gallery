package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.data.TextRecord
import com.markfoundry.gallery.ml.ForgetGuard
import com.markfoundry.gallery.ml.ModelLoadException
import com.markfoundry.gallery.ml.ScanItem
import com.markfoundry.gallery.perf.Pacing
import com.markfoundry.gallery.perf.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextScannerTest {
    private val store = InMemoryTextStore()
    private fun items(vararg ids: Long) = ids.map { ScanItem(it, 100 + it) }
    private var clock = 1_000_000L

    private fun scanner(
        library: FakeLibrary,
        recognizer: FakeRecognizer = FakeRecognizer { "text of photo $it" },
        decoder: FakeDecoder = FakeDecoder(),
        enabled: () -> Boolean = { true },
        opened: MutableList<FakeRecognizer> = ArrayList(),
        checkpoint: Int = 2,
        pacing: Pacing = Pacing.NONE,
        releaseModels: () -> Unit = {},
        modelClosures: () -> Long = { 0L },
    ) = TextScanner(enabled, library, decoder, { recognizer.also { opened += it } }, store, now = { clock }, checkpoint = checkpoint, pacing = pacing, releaseModels = releaseModels, modelClosures = modelClosures)

    /** A pacer that says go on [goOn] times, then stop; each call may first report a pause round to the scan, as the real one does. */
    private class FakePacing(private val goOn: Int = Int.MAX_VALUE, private val pauses: (Int) -> Pair<Reason, Long>? = { null }) : Pacing {
        var calls = 0
        override fun between(whenPaused: (Reason, Long) -> Unit): Boolean {
            calls++
            pauses(calls)?.let { (reason, ms) -> whenPaused(reason, ms) }
            return calls <= goOn
        }
    }

    @Test
    fun nothingTouchesTheLibraryOrTheModelsWhileOff() {
        val decoder = FakeDecoder()
        val opened = ArrayList<FakeRecognizer>()
        val out = scanner(FakeLibrary(items(1, 2)), decoder = decoder, enabled = { false }, opened = opened).run()
        assertEquals(TextOutcome.NOT_ENABLED, out)
        assertTrue(decoder.decoded.isEmpty())
        assertTrue(opened.isEmpty())
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun withoutLibraryAccessOrAReadableLibraryNothingIsScannedOrForgotten() {
        store.put(listOf(TextRecord(9, 109, "old text", 1)))
        assertEquals(TextOutcome.NO_ACCESS, scanner(FakeLibrary(items(1), access = false)).run())
        assertEquals(TextOutcome.LIBRARY_UNREADABLE, scanner(FakeLibrary(items(1), readable = false)).run())
        assertEquals(setOf(9L), store.records.keys)
    }

    @Test
    fun newPhotosAreReadInOrderAndEveryPhotoLeavesAMarker() {
        val decoder = FakeDecoder()
        val rec = FakeRecognizer { if (it == 1) null else "text of photo $it" }
        val progress = ArrayList<TextProgress>()
        val out = scanner(FakeLibrary(items(30, 20, 10)), rec, decoder).run(onProgress = { progress += it })
        assertEquals(TextOutcome.DONE, out)
        assertEquals(listOf(30L, 20L, 10L), decoder.decoded)
        assertEquals("text of photo 0", store.records.getValue(30).raw)
        // A photo with no text is stored empty, so it is not read again.
        assertEquals("", store.records.getValue(20).raw)
        assertEquals(0, store.records.getValue(20).lines)
        assertEquals(130L, store.records.getValue(30).version)
        assertTrue(rec.closed)
        assertEquals(TextPhase.DONE, progress.last().phase)
        assertEquals(3, progress.last().done)
        assertEquals(3, progress.last().total)
        assertTrue(progress.any { it.phase == TextPhase.RUNNING && it.done == 2 })
    }

    @Test
    fun aSecondPassWithNothingNewDoesNotEvenOpenTheModels() {
        scanner(FakeLibrary(items(1, 2))).run()
        val opened = ArrayList<FakeRecognizer>()
        val decoder = FakeDecoder()
        val out = scanner(FakeLibrary(items(1, 2)), decoder = decoder, opened = opened).run()
        assertEquals(TextOutcome.DONE, out)
        assertTrue(opened.isEmpty())
        assertTrue(decoder.decoded.isEmpty())
    }

    @Test
    fun anEditedPhotoIsReadAgainAndANewOneIsAdded() {
        scanner(FakeLibrary(items(1, 2))).run()
        val decoder = FakeDecoder()
        val lib = FakeLibrary(listOf(ScanItem(3, 103), ScanItem(1, 999), ScanItem(2, 102)))
        scanner(lib, decoder = decoder).run()
        assertEquals(listOf(3L, 1L), decoder.decoded)
        assertEquals(999L, store.records.getValue(1).version)
    }

    @Test
    fun aPhotoThatCannotBeReadIsMarkedAndNotRetriedUntilItChanges() {
        val decoder = FakeDecoder(unreadable = setOf(2L))
        assertEquals(TextOutcome.DONE, scanner(FakeLibrary(items(1, 2)), decoder = decoder).run())
        assertTrue(store.records.getValue(2).failed)
        val again = FakeDecoder(unreadable = setOf(2L))
        scanner(FakeLibrary(items(1, 2)), decoder = again).run()
        assertTrue(again.decoded.isEmpty())
    }

    @Test
    fun photosThatLeftTheScannableSetAreForgottenAtOnceButVanishedOnesOnlyAfterTheGrace() {
        scanner(FakeLibrary(items(1, 2, 3))).run()
        assertEquals(3, store.records.size)
        // 2 is in the Trash (seen, not scannable): forgotten now. 3 is in no list at all: a timer starts.
        scanner(FakeLibrary(items(1), seen = setOf(2L))).run()
        assertEquals(setOf(1L, 3L), store.records.keys)
        assertEquals(setOf(3L), store.missing.keys)
        clock += ForgetGuard.PARTIAL_GRACE_MS - 1_000
        scanner(FakeLibrary(items(1))).run()
        assertEquals(setOf(1L, 3L), store.records.keys)
        clock += 2_000
        scanner(FakeLibrary(items(1))).run()
        assertEquals(setOf(1L), store.records.keys)
    }

    @Test
    fun aPassThatIsStoppedKeepsEveryFinishedGroupAndResumesWhereItWas() {
        val lib = FakeLibrary(items(5, 4, 3, 2, 1))
        var stopAfter = 2
        val first = scanner(lib).run(shouldStop = { stopAfter-- <= 0 })
        assertEquals(TextOutcome.STOPPED, first)
        // Groups of two: the first group was written before the stop was seen.
        assertEquals(setOf(5L, 4L), store.records.keys)
        val decoder = FakeDecoder()
        assertEquals(TextOutcome.DONE, scanner(lib, decoder = decoder).run())
        assertEquals(listOf(3L, 2L, 1L), decoder.decoded)
    }

    @Test
    fun aRecogniserThatBreaksStopsThePassWithAModelFailure() {
        val rec = FakeRecognizer { "x" }.apply { fail = { if (it == 1) ModelLoadException("ONNX: boom") else null } }
        val progress = ArrayList<TextProgress>()
        val out = scanner(FakeLibrary(items(4, 3, 2, 1)), rec).run(onProgress = { progress += it })
        assertEquals(TextOutcome.MODEL_FAILED, out)
        assertEquals(TextPhase.MODEL_FAILED, progress.last().phase)
        // The group in progress is not written half done; nothing earlier is lost.
        assertTrue(store.records.keys.none { it == 3L })
    }

    @Test
    fun aRecogniserThatCannotLoadIsAModelFailureToo() {
        val s = TextScanner({ true }, FakeLibrary(items(1)), FakeDecoder(), { throw ModelLoadException("no runtime") }, store, now = { clock })
        assertEquals(TextOutcome.MODEL_FAILED, s.run())
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun aCancelledReadStopsThePassWithoutStoringThatPhoto() {
        val rec = FakeRecognizer { "t" }.apply { cancelAt = 1 }
        val out = scanner(FakeLibrary(items(3, 2, 1)), rec, checkpoint = 1).run()
        assertEquals(TextOutcome.STOPPED, out)
        assertEquals(setOf(3L), store.records.keys)
    }

    @Test
    fun longTextIsCutAtALineBreakUnderTheLimit() {
        val long = (1..400).joinToString("\n") { "line number $it of a very long page" }
        scanner(FakeLibrary(items(1)), FakeRecognizer { long }).run()
        val raw = store.records.getValue(1).raw
        assertTrue(raw.length <= TextIndexTuning.MAX_CHARS)
        assertTrue(raw.length > TextIndexTuning.MAX_CHARS - 80)
        assertFalse(raw.endsWith("\n"))
        assertTrue(raw.lines().last().endsWith("page"))
        assertEquals(raw.lines().size, store.records.getValue(1).lines)
    }

    @Test
    fun theRecordFoldsItsTextOnce() {
        val r = TextRecord(1, 5, "Café Menu", 1)
        assertEquals("cafe menu", r.norm)
        assertEquals("", TextRecord(2, 5, "", 0).norm)
        assertNull(store.records[2])
    }

    // --- Pacing (docs/EFFICIENCY.md): asked after every photo, a stop saves the group and ends as STOPPED ---

    @Test
    fun thePacerIsAskedAfterEveryPhotoButTheLastOneBecauseNothingIsLeftToWaitFor() {
        val pacing = FakePacing()
        assertEquals(TextOutcome.DONE, scanner(FakeLibrary(items(5, 4, 3, 2, 1)), pacing = pacing).run())
        assertEquals(4, pacing.calls)
        val single = FakePacing(goOn = 0)
        assertEquals("a pacer that would stop does not turn a one-photo pass into a stopped one", TextOutcome.DONE, scanner(FakeLibrary(items(7)), pacing = single).run())
        assertEquals(0, single.calls)
    }

    @Test
    fun aPacerThatSaysStopEndsThePassAtThatPhotoWithTheGroupSavedAndNotAsAFailure() {
        val pacing = FakePacing(goOn = 3)
        val progress = ArrayList<TextProgress>()
        // Groups of 3: the stop comes in the middle of the second group, after its first photo.
        val decoder = FakeDecoder()
        val out = scanner(FakeLibrary(items(6, 5, 4, 3, 2, 1)), checkpoint = 3, pacing = pacing, decoder = decoder).run(onProgress = { progress += it })
        assertEquals(TextOutcome.STOPPED, out)
        assertEquals("the first group and the photo read before the stop", setOf(6L, 5L, 4L, 3L), store.records.keys)
        assertEquals("no photo is read after the stop", listOf(6L, 5L, 4L, 3L), decoder.decoded)
        assertTrue("no record is marked failed", store.records.values.none { it.failed })
        assertEquals(TextPhase.IDLE, progress.last().phase)
        assertEquals(4, progress.last().done)
        // The next pass goes on from there.
        val again = FakeDecoder()
        assertEquals(TextOutcome.DONE, scanner(FakeLibrary(items(6, 5, 4, 3, 2, 1)), decoder = again, checkpoint = 3).run())
        assertEquals(listOf(2L, 1L), again.decoded)
    }

    @Test
    fun aPassThatMustPauseLetsGoOfTheModelsOnLowMemoryAndAfterAPauseOf45SecondsButNotForAShortOne() {
        var released = 0
        val reports = mapOf(1 to (Reason.THERMAL to 5_000L), 2 to (Reason.LOW_MEMORY to 0L), 3 to (Reason.THERMAL to 44_999L), 4 to (Reason.THERMAL to 45_000L))
        val pacing = FakePacing(pauses = { reports[it] })
        scanner(FakeLibrary(items(6, 5, 4, 3, 2, 1)), pacing = pacing, releaseModels = { released++ }).run()
        assertEquals("low memory, and the round at 45 s", 2, released)
    }

    @Test
    fun modelsThatCannotBeOpenedAgainAfterAPauseStopThePassToBeTriedAgainNotAsBrokenModels() {
        val rec = FakeRecognizer { "x" }.apply { fail = { if (it == 2) ModelLoadException("OCR: reopen failed") else null } }
        val progress = ArrayList<TextProgress>()
        // The pause after the second photo closes the models; the third photo finds them gone.
        val pacing = FakePacing(pauses = { if (it == 2) Reason.THERMAL to 60_000L else null })
        val out = scanner(FakeLibrary(items(4, 3, 2, 1)), rec, pacing = pacing, releaseModels = {}, checkpoint = 4).run(onProgress = { progress += it })
        assertEquals(TextOutcome.STOPPED, out)
        assertEquals(TextPhase.IDLE, progress.last().phase)
        assertEquals("what was read before is kept", setOf(4L, 3L), store.records.keys)
    }

    @Test
    fun modelsThatAMemoryTrimClosedBetweenTwoPhotosAndWillNotOpenAgainStopThePassToo() {
        var closures = 0L
        // Nothing here asked for a release: the service's own trim or idle timer closed the models after the second photo was read.
        val rec = FakeRecognizer { "x" }.apply { fail = { if (it == 2) ModelLoadException("OCR: reopen failed").also { closures++ } else null } }
        val out = scanner(FakeLibrary(items(4, 3, 2, 1)), rec, pacing = FakePacing(), checkpoint = 4, modelClosures = { closures }).run()
        assertEquals("the close count grew since the last read: that was a failed reopen", TextOutcome.STOPPED, out)
        assertEquals(setOf(4L, 3L), store.records.keys)
    }

    @Test
    fun aTrimThatClosesTheModelsWhileAPhotoIsBeingReadCountsForTheNextPhotosFailedReopen() {
        var closures = 0L
        // The trim lands during the second photo's read (the read finishes, the close is counted at its end); the third photo
        // finds the models closed and cannot open them again. The count after that read already holds the close, so only the count
        // from before it tells that this was a failed reopen and not a broken model.
        val rec = FakeRecognizer { if (it == 1) closures++; "x" }.apply { fail = { if (it == 2) ModelLoadException("OCR: reopen failed") else null } }
        val out = scanner(FakeLibrary(items(4, 3, 2, 1)), rec, pacing = FakePacing(), checkpoint = 4, modelClosures = { closures }).run()
        assertEquals("tried again next time, not reported as broken models", TextOutcome.STOPPED, out)
        assertEquals("what was read before is kept", setOf(4L, 3L), store.records.keys)
    }

    @Test
    fun modelsThatNeverClosedAndBreakAreStillBroken() {
        val rec = FakeRecognizer { "x" }.apply { fail = { if (it == 2) ModelLoadException("ONNX: boom") else null } }
        assertEquals(TextOutcome.MODEL_FAILED, scanner(FakeLibrary(items(4, 3, 2, 1)), rec, pacing = FakePacing(), checkpoint = 4, modelClosures = { 5L }).run())
    }

    @Test
    fun aBrokenModelStillEndsAsAModelFailureWhenNothingWasLetGo() {
        val rec = FakeRecognizer { "x" }.apply { fail = { if (it == 2) ModelLoadException("ONNX: boom") else null } }
        val out = scanner(FakeLibrary(items(4, 3, 2, 1)), rec, pacing = FakePacing(), checkpoint = 4).run()
        assertEquals(TextOutcome.MODEL_FAILED, out)
    }

    @Test
    fun theTimeSpentPausedIsNotCountedAsWork() {
        var t = 0L
        val pacing = object : Pacing {
            var paused = 0L
            override val pausedMs: Long get() = paused
            override fun between(whenPaused: (Reason, Long) -> Unit): Boolean {
                // One photo takes 1 s of work; the pass then waited 9 s.
                t += 1_000_000_000L
                t += 9_000_000_000L
                paused += 9_000
                return true
            }
        }
        val s = TextScanner({ true }, FakeLibrary(items(3, 2, 1)), FakeDecoder(), { FakeRecognizer { "x" } }, store, now = { clock }, nanos = { t }, checkpoint = 3, pacing = pacing)
        val progress = ArrayList<TextProgress>()
        s.run(onProgress = { progress += it })
        // 3 photos in 2 s of work (20 s on the clock, 18 s of it paused): 1.5 photos a second, not 0.15.
        assertEquals(1.5f, progress.first { it.phase == TextPhase.RUNNING && it.done == 3 }.perSecond, 0.01f)
    }

    @Test
    fun everyDecodedPhotoIsGivenBackToTheDecoderWhateverHappenedToIt() {
        val decoder = FakeDecoder()
        val rec = FakeRecognizer { "x" }.apply { fail = { if (it == 1) IllegalStateException("bad photo") else null } }
        scanner(FakeLibrary(items(3, 2, 1)), rec, decoder = decoder).run()
        assertEquals(3, decoder.handedOut.size)
        assertEquals("a read, a failed read and a read", decoder.handedOut, decoder.recycled)
    }
}

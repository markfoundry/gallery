package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.data.TextRecord
import com.markfoundry.gallery.ml.ForgetGuard
import com.markfoundry.gallery.ml.ModelLoadException
import com.markfoundry.gallery.ml.ScanItem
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
    ) = TextScanner(enabled, library, decoder, { recognizer.also { opened += it } }, store, now = { clock }, checkpoint = checkpoint)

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
}

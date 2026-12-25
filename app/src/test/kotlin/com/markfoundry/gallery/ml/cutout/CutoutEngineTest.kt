package com.markfoundry.gallery.ml.cutout

import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The whole pipeline on a fake model: no ONNX, no Android. */
class CutoutEngineTest {
    private class ArraySource(override val width: Int, override val height: Int, val pixels: IntArray) : PixelSource {
        var rowsRead = 0
        override fun readRows(firstRow: Int, rows: Int, into: IntArray) {
            System.arraycopy(pixels, firstRow * width, into, 0, rows * width)
            rowsRead += rows
        }
    }

    private fun ByteArray.u(i: Int) = this[i].toInt() and 0xFF

    /** A model that answers 0.9 inside the middle half of the picture and 0.05 around it, ignoring the pixels. */
    private val boxModel = MatteModel { input ->
        assertEquals(3 * CutoutSizing.MODEL_SIZE * CutoutSizing.MODEL_SIZE, input.size)
        val s = CutoutSizing.MODEL_SIZE
        FloatArray(s * s) { i ->
            val x = i % s
            val y = i / s
            if (x in s / 4 until 3 * s / 4 && y in s / 4 until 3 * s / 4) 0.9f else 0.05f
        }
    }

    private fun photo(w: Int, h: Int) = ArraySource(w, h, IntArray(w * h) { (0xFF shl 24) or ((it * 31) and 0xFFFFFF) })

    @Test
    fun theMatteHasThePhotosSizeAndSitsWhereTheModelSawTheSubject() {
        val source = photo(640, 480)
        val result = CutoutEngine(boxModel).run(source)
        assertEquals(640, result.width)
        assertEquals(480, result.height)
        val alpha = result.alpha()
        assertEquals(640 * 480, alpha.size)
        assertEquals(255, alpha.u(240 * 640 + 320))
        assertEquals(0, alpha.u(5 * 640 + 5))
        assertEquals(0, alpha.u(470 * 640 + 630))
        // The middle half of each side is a quarter of the picture.
        assertEquals(0.25f, result.coverage, 0.02f)
        assertEquals(0.9f, result.peak, 1e-6f)
        assertTrue(result.hasSubject)
    }

    @Test
    fun everyRowOfThePhotoIsReadOnce() {
        val source = photo(333, 777)
        CutoutEngine(boxModel).run(source)
        assertEquals(777, source.rowsRead)
    }

    @Test
    fun aModelThatSeesNothingGivesNoSubject() {
        val result = CutoutEngine { FloatArray(CutoutSizing.MODEL_SIZE * CutoutSizing.MODEL_SIZE) { 0.02f } }.run(photo(64, 64))
        assertFalse(result.hasSubject)
        assertTrue(result.alpha(64, 64).all { it.toInt() == 0 })
    }

    @Test
    fun aFaintBlobBelowThePeakFloorIsNotASubject() {
        val s = CutoutSizing.MODEL_SIZE
        val faint = CutoutEngine { FloatArray(s * s) { i -> if (i % s < s / 2) 0.08f else 0.01f } }.run(photo(64, 64))
        assertFalse(faint.hasSubject)
    }

    @Test
    fun aSpeckBelowTheCoverageFloorIsNotASubject() {
        val s = CutoutSizing.MODEL_SIZE
        val speck = CutoutEngine { FloatArray(s * s).also { it[100 * s + 100] = 1f } }.run(photo(64, 64))
        assertFalse(speck.hasSubject)
    }

    @Test
    fun verdictThresholds() {
        assertTrue(CutoutVerdict.hasSubject(peak = 0.9f, coverage = 0.3f))
        assertFalse(CutoutVerdict.hasSubject(peak = 0.05f, coverage = 0.3f))
        assertFalse(CutoutVerdict.hasSubject(peak = 0.9f, coverage = 0.001f))
        assertTrue(CutoutVerdict.hasSubject(peak = CutoutVerdict.MIN_PEAK, coverage = CutoutVerdict.MIN_COVERAGE))
    }

    @Test
    fun cancellingBeforeTheModelRunsStopsTheWork() {
        var modelRan = false
        val engine = CutoutEngine { modelRan = true; FloatArray(CutoutSizing.MODEL_SIZE * CutoutSizing.MODEL_SIZE) }
        try {
            engine.run(photo(64, 64), cancelled = { true })
            fail("expected a cancellation")
        } catch (_: CancellationException) {
            // expected
        }
        assertFalse(modelRan)
    }

    @Test
    fun cancellingWhileTheModelRunsStopsBeforeTheMatteIsBuilt() {
        var stop = false
        val engine = CutoutEngine { input ->
            stop = true
            boxModel.predict(input)
        }
        try {
            engine.run(photo(64, 64), cancelled = { stop })
            fail("expected a cancellation")
        } catch (_: CancellationException) {
            // expected
        }
    }

    @Test
    fun stagesAreReportedInOrder() {
        val seen = ArrayList<CutoutStage>()
        CutoutEngine(boxModel).run(photo(64, 64), onStage = { seen += it })
        assertEquals(listOf(CutoutStage.PREPARE, CutoutStage.MODEL, CutoutStage.MATTE), seen)
    }

    @Test
    fun aModelAnswerOfTheWrongSizeIsAFailureNotAGuess() {
        try {
            CutoutEngine { FloatArray(10) }.run(photo(64, 64))
            fail("expected an exception")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("320"))
        }
    }

    @Test
    fun aTinyPhotoStillWorks() {
        val result = CutoutEngine(boxModel).run(photo(3, 2))
        assertEquals(6, result.alpha().size)
    }
}

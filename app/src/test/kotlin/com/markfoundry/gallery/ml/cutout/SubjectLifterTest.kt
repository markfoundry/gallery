package com.markfoundry.gallery.ml.cutout

import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SubjectLifterTest {
    private class Preview : PixelSource {
        override val width = 4
        override val height = 4
        override fun readRows(firstRow: Int, rows: Int, into: IntArray) = Unit
    }

    /** A backend that counts what it was asked to do. */
    private class Fake(val label: Int? = 1) : LiftBackend<Preview> {
        var decodes = 0
        var mattes = 0
        var chooses = 0
        var subjects = 0
        val pass1 = CutoutResult(4, 4, FloatArray(CutoutSizing.MODEL_SIZE * CutoutSizing.MODEL_SIZE), 1f, 0.5f)
        val cut = CutoutResult(4, 4, FloatArray(CutoutSizing.MODEL_SIZE * CutoutSizing.MODEL_SIZE), 1f, 0.5f)
        val preview = Preview()
        override fun decode(): Preview = preview.also { decodes++ }
        override fun matte(preview: Preview, cancelled: () -> Boolean): CutoutResult = pass1.also { mattes++ }
        override fun choose(pass1: CutoutResult, press: PressPoint?): Int? = label.also { chooses++ }
        override fun subject(pass1: CutoutResult, label: Int, preview: Preview, cancelled: () -> Boolean): CutoutResult = cut.also { subjects++ }
    }

    private val press = PressPoint(0.5f, 0.5f, 0.03f)

    @Test
    fun aCoveredPageNeverReachesTheDecoderOrTheModel() {
        val b = Fake()
        val out = SubjectLifter(covered = { true }, backend = b).lift(press)
        assertSame(LiftOutcome.Covered, out)
        assertEquals(0, b.decodes + b.mattes + b.chooses + b.subjects)
    }

    @Test
    fun aPageThatBecomesCoveredAfterTheDecodeNeverReachesTheModel() {
        val b = Fake()
        val out = SubjectLifter(covered = { b.decodes > 0 }, backend = b).lift(press)
        assertSame(LiftOutcome.Covered, out)
        assertEquals(1, b.decodes)
        assertEquals(0, b.mattes + b.subjects)
    }

    @Test
    fun aPageThatBecomesCoveredBeforePassTwoNeverRunsPassTwo() {
        val b = Fake()
        val out = SubjectLifter(covered = { b.mattes > 0 }, backend = b).lift(press)
        assertSame(LiftOutcome.Covered, out)
        assertEquals(0, b.subjects)
    }

    @Test
    fun aPageCoveredWhileThePassTwoRunsHandsNothingBack() {
        val b = Fake()
        val out = SubjectLifter(covered = { b.subjects > 0 }, backend = b).lift(press)
        assertSame("the cut-out is not handed over", LiftOutcome.Covered, out)
    }

    @Test
    fun aPressWithNoSubjectNearItEndsWithoutPassTwo() {
        val b = Fake(label = null)
        val out = SubjectLifter(covered = { false }, backend = b).lift(press)
        assertSame(LiftOutcome.NoSubject, out)
        assertEquals(1, b.mattes)
        assertEquals(0, b.subjects)
    }

    @Test
    fun aLiftHandsBackThePartTheCutOutAndThePhotoItWasMadeOn() {
        val b = Fake(label = 3)
        val out = SubjectLifter(covered = { false }, backend = b).lift(press)
        out as LiftOutcome.Lifted<Preview>
        assertEquals(3, out.label)
        assertSame(b.cut, out.result)
        assertSame(b.preview, out.preview)
        assertEquals(listOf(1, 1, 1, 1), listOf(b.decodes, b.mattes, b.chooses, b.subjects))
    }

    @Test
    fun aCancelledLiftDoesNotStart() {
        val b = Fake()
        try {
            SubjectLifter(covered = { false }, backend = b).lift(press, cancelled = { true })
            fail("expected a cancellation")
        } catch (_: CancellationException) {
            assertEquals(0, b.decodes)
        }
    }

    @Test
    fun aLiftCancelledAfterTheModelsFirstAnswerStopsBeforePassTwo() {
        val b = Fake()
        try {
            SubjectLifter(covered = { false }, backend = b).lift(press, cancelled = { b.mattes > 0 })
            fail("expected a cancellation")
        } catch (_: CancellationException) {
            assertEquals(0, b.subjects)
        }
    }

    @Test
    fun warmingDoesPassOneOnlyAndHandsOverThePhoto() {
        val b = Fake()
        var kept: Preview? = null
        assertTrue(SubjectLifter(covered = { false }, backend = b).warm(keep = { kept = it }))
        assertNotNull(kept)
        assertEquals(listOf(1, 1, 0, 0), listOf(b.decodes, b.mattes, b.chooses, b.subjects))
    }

    @Test
    fun warmingACoveredPageDoesNothing() {
        val b = Fake()
        assertFalse(SubjectLifter(covered = { true }, backend = b).warm())
        assertEquals(0, b.decodes + b.mattes)
        val c = Fake()
        assertFalse(SubjectLifter(covered = { c.decodes > 0 }, backend = c).warm())
        assertEquals("the photo was read before the cover came", 0, c.mattes)
    }
}

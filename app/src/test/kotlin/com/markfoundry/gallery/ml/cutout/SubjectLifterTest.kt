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

    /** A backend that counts what it was asked to do (and what it was asked to keep). */
    private class Fake(val label: Int? = 1, var kept: Boolean = false) : LiftBackend<Preview> {
        var decodes = 0
        var mattes = 0
        var chooses = 0
        var subjects = 0
        var keptPass1 = 0
        var keptSubjects = 0
        val pass1 = CutoutResult(4, 4, FloatArray(CutoutSizing.MODEL_SIZE * CutoutSizing.MODEL_SIZE), 1f, 0.5f)
        val cut = CutoutResult(4, 4, FloatArray(CutoutSizing.MODEL_SIZE * CutoutSizing.MODEL_SIZE), 1f, 0.5f)
        val preview = Preview()
        override fun decode(): Preview = preview.also { decodes++ }
        override fun hasPass1(): Boolean = kept
        override fun matte(preview: Preview, cancelled: () -> Boolean): CutoutResult = pass1.also { mattes++ }
        override fun keepPass1(pass1: CutoutResult) {
            keptPass1++
        }
        override fun choose(pass1: CutoutResult, press: PressPoint?): Int? = label.also { chooses++ }
        override fun subject(pass1: CutoutResult, label: Int, preview: Preview, cancelled: () -> Boolean): CutoutResult = cut.also { subjects++ }
        override fun keepSubject(label: Int, cut: CutoutResult) {
            keptSubjects++
        }
        var cachedAnswer: CachedLift? = null
        override fun cached(press: PressPoint?): CachedLift? = cachedAnswer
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

    @Test
    fun aPageCoveredWhilePassOneRunsKeepsNothing() {
        val b = Fake()
        assertSame(LiftOutcome.Covered, SubjectLifter(covered = { b.mattes > 0 }, backend = b).lift(press))
        assertEquals("nothing of pass 1 is kept for a covered page", 0, b.keptPass1)
        assertEquals(0, b.keptSubjects)
    }

    @Test
    fun aPageCoveredWhilePassTwoRunsKeepsNeitherTheSubjectNorMore() {
        val b = Fake()
        assertSame(LiftOutcome.Covered, SubjectLifter(covered = { b.subjects > 0 }, backend = b).lift(press))
        assertEquals(0, b.keptSubjects)
    }

    @Test
    fun aLiftKeepsWhatTheModelAnsweredOnlyOnceTheCoverCheckIsPassed() {
        val b = Fake()
        // The cover is looked at once more after the model's answer: at that moment nothing may be kept yet.
        var keptAtCheck = -1
        val out = SubjectLifter(covered = { if (b.mattes > 0 && b.subjects == 0 && keptAtCheck < 0) keptAtCheck = b.keptPass1; false }, backend = b).lift(press)
        assertTrue(out is LiftOutcome.Lifted<*>)
        assertEquals("pass 1 was not kept before the cover check after it", 0, keptAtCheck)
        assertEquals(1, b.keptPass1)
        assertEquals(1, b.keptSubjects)
    }

    @Test
    fun aWarmUpThatEndsOnACoveredPageKeepsNeitherThePhotoNorTheAnswer() {
        val b = Fake()
        var kept: Preview? = null
        assertFalse(SubjectLifter(covered = { b.mattes > 0 }, backend = b).warm(keep = { kept = it }))
        assertEquals(null, kept)
        assertEquals(0, b.keptPass1)
    }

    @Test
    fun aWarmUpHasNothingToDoWhenPassOneIsAlreadyKept() {
        val b = Fake(kept = true)
        assertFalse(SubjectLifter(covered = { false }, backend = b).warm())
        assertEquals("not even the photo is read", 0, b.decodes + b.mattes)
    }

    @Test
    fun aWarmUpKeepsPassOneAndThePhoto() {
        val b = Fake()
        assertTrue(SubjectLifter(covered = { false }, backend = b).warm(keep = { }))
        assertEquals(1, b.keptPass1)
    }

    @Test
    fun aSubjectKeptBeforeIsHandedBackWithoutReadingOrRunningAnything() {
        val b = Fake()
        val answer = CachedLift(3, b.cut)
        b.cachedAnswer = answer
        assertSame(answer, SubjectLifter(covered = { false }, backend = b).cached(press))
        assertEquals(0, b.decodes + b.mattes + b.subjects)
    }

    @Test
    fun aCoveredPageIsNeverHandedAKeptSubject() {
        val b = Fake()
        b.cachedAnswer = CachedLift(3, b.cut)
        assertEquals(null, SubjectLifter(covered = { true }, backend = b).cached(press))
    }
}

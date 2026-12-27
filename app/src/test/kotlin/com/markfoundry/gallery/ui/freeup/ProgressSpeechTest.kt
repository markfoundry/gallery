package com.markfoundry.gallery.ui.freeup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressSpeechTest {
    private val gap = ProgressSpeech.MIN_GAP_MS

    @Test
    fun theFirstLineIsSaid() {
        assertTrue(ProgressSpeech.shouldSpeak(null, null, 0, 0.01f))
        assertTrue(ProgressSpeech.shouldSpeak(null, null, 0, null))
    }

    @Test
    fun aLineThatChangesAtEveryItemIsNotSaidAtEveryItem() {
        // 1,000 steps a second apart in the same tenth: said once a gap, not once a step.
        var lastAt: Long? = 0
        var lastFraction: Float? = 0.011f
        var said = 0
        for (i in 1..120) {
            val now = i * 100L
            val fraction = 0.011f + i * 0.0005f
            if (ProgressSpeech.shouldSpeak(lastAt, lastFraction, now, fraction)) {
                said++
                lastAt = now
                lastFraction = fraction
            }
        }
        assertTrue("said $said times in 12 s", said in 1..3)
    }

    @Test
    fun everyTenthOfTheWayIsSaidAtOnceAndTheEndToo() {
        assertTrue(ProgressSpeech.shouldSpeak(1_000, 0.19f, 1_100, 0.20f))
        assertFalse(ProgressSpeech.shouldSpeak(1_000, 0.20f, 1_100, 0.24f))
        assertTrue(ProgressSpeech.shouldSpeak(1_000, 0.95f, 1_100, 1.0f))
        assertFalse("the end is said once", ProgressSpeech.shouldSpeak(1_000, 1.0f, 1_100, 1.0f))
    }

    @Test
    fun aLineWithNoKnownEndIsSaidOnlyAfterAGap() {
        assertFalse(ProgressSpeech.shouldSpeak(0, null, gap - 1, null))
        assertTrue(ProgressSpeech.shouldSpeak(0, null, gap, null))
    }

    @Test
    fun aChangeInsideTheGapThatCrossesNothingWaitsForTheGapToEnd() {
        // Said at 1,000; 5 s later it changed a little: not said, so a trailing update is due when the gap is over, not before.
        assertFalse(ProgressSpeech.shouldSpeak(1_000, 0.31f, 1_000 + gap - 1, 0.32f))
        assertTrue(ProgressSpeech.shouldSpeak(1_000, 0.31f, 1_000 + gap, 0.32f))
        assertEquals(1L, ProgressSpeech.untilNextMs(1_000, 1_000 + gap - 1))
        assertEquals(gap, ProgressSpeech.untilNextMs(1_000, 1_000))
    }

    @Test
    fun noTrailingUpdateIsDueForALineNeverSaidOrOneWhoseGapIsOver() {
        assertEquals(null, ProgressSpeech.untilNextMs(null, 5_000))
        assertEquals(null, ProgressSpeech.untilNextMs(1_000, 1_000 + gap))
        assertEquals(null, ProgressSpeech.untilNextMs(1_000, 1_000 + gap + 5_000))
    }
}

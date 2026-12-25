package com.markfoundry.gallery.ui.viewer.cutout

import com.markfoundry.gallery.ml.cutout.CutoutFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CutoutTextTest {
    @Test
    fun everyProblemHasItsOwnTitleAndSentence() {
        val titles = CutoutFailure.entries.map(CutoutText::failureTitle)
        val bodies = CutoutFailure.entries.map(CutoutText::failureBody)
        assertTrue(titles.all { it.isNotBlank() } && bodies.all { it.isNotBlank() })
        assertEquals(titles.size, titles.toSet().size)
        assertEquals(bodies.size, bodies.toSet().size)
    }

    @Test
    fun onlyAProblemThatMayPassOffersAnotherTry() {
        assertTrue(CutoutText.canRetry(CutoutFailure.UNREADABLE))
        assertTrue(CutoutText.canRetry(CutoutFailure.MEMORY))
        assertFalse(CutoutText.canRetry(CutoutFailure.MODEL))
        assertFalse(CutoutText.canRetry(CutoutFailure.ANIMATED))
    }

    @Test
    fun theSoftEdgeIsShownAsAPercentage() {
        assertEquals("0%", CutoutText.softness(0f))
        assertEquals("50%", CutoutText.softness(0.5f))
        assertEquals("100%", CutoutText.softness(1f))
        assertEquals("0%", CutoutText.softness(-3f))
        assertEquals("100%", CutoutText.softness(7f))
    }

    @Test
    fun theLineUnderTheBackgroundChoicesSaysTheyOnlyChangeThePreview() {
        val note = CutoutText.BACKGROUND_NOTE
        assertTrue(note, note.contains("preview") && note.contains("see-through"))
        assertTrue("one short line, not a paragraph: ${note.length} characters", note.length <= 70)
    }

    @Test
    fun theBackgroundChoicesAreTheFourTheBriefNamesWithDistinctLabels() {
        assertEquals(4, CutoutBackground.entries.size)
        assertEquals(CutoutBackground.entries.size, CutoutBackground.entries.map { it.label }.toSet().size)
        assertEquals(CutoutBackground.TRANSPARENT, CutoutBackground.entries.first())
    }
}

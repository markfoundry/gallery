package com.markfoundry.gallery.ui.onboarding

import com.markfoundry.gallery.ui.theme.MotionTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StaggerTest {
    @Test
    fun itemsStartOneStepApart() {
        assertEquals(listOf(0L, 40L, 80L, 120L), (0..3).map { Stagger.delayMs(it, baseMs = 0, stepMs = 40) })
        assertEquals(listOf(150L, 170L, 190L), (0..2).map { Stagger.delayMs(it, baseMs = 150, stepMs = 20) })
    }

    @Test
    fun anEntranceEndsWhenItsLastItemDoes() {
        assertEquals(0L, Stagger.endMs(0, baseMs = 150, stepMs = 20, itemMs = 150))
        assertEquals(300L, Stagger.endMs(1, baseMs = 150, stepMs = 20, itemMs = 150))
        assertEquals(380L, Stagger.endMs(5, baseMs = 150, stepMs = 20, itemMs = 150))
    }

    @Test
    fun theWelcomeAndSheetEntrancesStayUnder400Ms() {
        // Design 7: no animation is longer than 400 ms, the staggered whole included.
        val item = MotionTokens.EFFECTS_MS.toLong()
        assertTrue(Stagger.endMs(WelcomeMotion.TEXT_ITEMS, WelcomeMotion.TEXT_BASE_MS, WelcomeMotion.TEXT_STEP_MS, item) <= 400L)
        assertTrue(Stagger.endMs(SheetMotion.ITEMS, SheetMotion.BASE_MS, SheetMotion.STEP_MS, item) <= 400L)
    }
}

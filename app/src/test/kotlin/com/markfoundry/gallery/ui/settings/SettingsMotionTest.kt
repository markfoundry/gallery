package com.markfoundry.gallery.ui.settings

import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.HeaderStyle
import com.markfoundry.gallery.ui.theme.WidthClass
import com.markfoundry.gallery.ui.theme.toLookTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsMotionTest {
    @Test
    fun numbersRollTheWayTheyChangeAndWordsOnlyFade() {
        assertEquals(1, rollDirection("4", "5"))
        assertEquals(-1, rollDirection("250%", "200%"))
        assertEquals(1, rollDirection("2 results", "12 results"))
        assertEquals(-1, rollDirection("1 result", "0"))
        assertEquals(0, rollDirection("4 columns", "4 columns"))
        assertEquals(0, rollDirection("Classic", "Compact"))
        assertEquals(0, rollDirection("...", "1.2 MB"))
        assertEquals(0, rollDirection("No results", "1 result"))
    }

    @Test
    fun thePreviewCrossFadesOnlyForChangesTheThemeCannotTween() {
        val base = AppSettings().toLookTokens(landscape = false, width = WidthClass.COMPACT)
        // Gap, corners and edge tween in the theme: same structure, no cross-fade.
        val tweened = base.copy(gap = base.gap + base.gap, tileCorner = base.tileCorner + base.gap, gridEdge = base.gridEdge + base.gap)
        assertEquals(base.structure(), tweened.structure())
        // Columns, headers and tile shape cannot tween: a new structure, so the preview cross-fades.
        assertNotEquals(base.structure(), base.copy(columns = base.columns + 1).structure())
        assertNotEquals(base.structure(), base.copy(headerStyle = HeaderStyle.OVERLINE.takeIf { base.headerStyle != it } ?: HeaderStyle.LARGE).structure())
        assertNotEquals(base.structure(), base.copy(tileAspect = 0.75f.takeIf { base.tileAspect != it } ?: 1f).structure())
    }

    @Test
    fun onlyWritingAndReadingBlockTheFileButtons() {
        assertTrue(FileWork.SAVING.busy)
        assertTrue(FileWork.READING.busy)
        assertFalse(FileWork.SAVED.busy)
        assertFalse(FileWork.RESTORED.busy)
    }
}

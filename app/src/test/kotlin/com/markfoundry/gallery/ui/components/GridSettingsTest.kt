package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.domain.ZoomLadder
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.theme.WidthClass
import com.markfoundry.gallery.ui.theme.toLookTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GridSettingsTest {
    private val s = AppSettings(columnsPortrait = 3, columnsLandscape = 7)

    @Test
    fun onlyAnUprightPhoneUsesThePortraitCountAndLadder() {
        assertTrue(usesPortraitColumns(landscape = false, WidthClass.COMPACT))
        assertFalse(usesPortraitColumns(landscape = true, WidthClass.COMPACT))
        assertFalse(usesPortraitColumns(landscape = false, WidthClass.MEDIUM))
        assertEquals(ZoomLadder.PORTRAIT, pinchLadder(false, WidthClass.COMPACT))
        assertEquals(ZoomLadder.LANDSCAPE, pinchLadder(true, WidthClass.COMPACT))
        assertEquals(ZoomLadder.LANDSCAPE, pinchLadder(false, WidthClass.EXPANDED))
    }

    @Test
    fun aPinchedCountIsSavedToTheFieldTheWindowShows() {
        assertEquals(5, s.withShownColumns(false, WidthClass.COMPACT, 5).columnsPortrait)
        assertEquals(7, s.withShownColumns(false, WidthClass.COMPACT, 5).columnsLandscape)
        // Design 4.5: landscape goes up to 12 now (it was capped at 8).
        assertEquals(12, s.withShownColumns(true, WidthClass.COMPACT, 12).columnsLandscape)
        assertEquals(AppSettings.MAX_COLUMNS_LANDSCAPE, s.withShownColumns(true, WidthClass.COMPACT, 40).columnsLandscape)
        assertEquals(AppSettings.MAX_COLUMNS, s.withShownColumns(false, WidthClass.COMPACT, 40).columnsPortrait)
        assertEquals(AppSettings.MIN_COLUMNS, s.withShownColumns(false, WidthClass.COMPACT, 0).columnsPortrait)
    }

    @Test
    fun savingWhatIsShownRoundTripsThroughTheLookTokens() {
        for (width in WidthClass.entries) for (landscape in listOf(false, true)) {
            for (shown in pinchLadder(landscape, width)) {
                val saved = s.withShownColumns(landscape, width, shown)
                assertEquals("$width landscape=$landscape", shown, saved.toLookTokens(landscape, width).columns)
            }
        }
    }
}

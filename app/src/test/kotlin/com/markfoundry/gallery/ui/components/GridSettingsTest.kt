package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class GridSettingsTest {
    @Test
    fun columnsArePerOrientationAndClamped() {
        val s = AppSettings(columnsPortrait = 3, columnsLandscape = 7)
        assertEquals(3, s.columns(landscape = false))
        assertEquals(7, s.columns(landscape = true))
        assertEquals(5, s.withColumns(false, 5).columnsPortrait)
        assertEquals(7, s.withColumns(false, 5).columnsLandscape)
        assertEquals(AppSettings.MAX_COLUMNS, s.withColumns(true, 40).columnsLandscape)
        assertEquals(AppSettings.MIN_COLUMNS, s.withColumns(false, 0).columnsPortrait)
        assertEquals(AppSettings.MAX_COLUMNS, AppSettings(columnsPortrait = 99).columns(false))
    }
}

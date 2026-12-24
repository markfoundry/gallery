package com.markfoundry.gallery.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class AppSettingsTest {
    @Test
    fun roundTrip() {
        val s = AppSettings(
            themeMode = ThemeMode.DARK, amoled = true, dynamicColor = false, accent = 3,
            columnsPortrait = 5, columnsLandscape = 8, spacingDp = 0, grouping = Granularity.DAY,
            manageMediaPrompted = true,
        )
        assertEquals(s, AppSettings.fromJson(s.toJson()))
    }

    @Test
    fun missingOrCorruptFilesGiveDefaults() {
        assertEquals(AppSettings(), AppSettings.fromJson(null))
        assertEquals(AppSettings(), AppSettings.fromJson(""))
        assertEquals(AppSettings(), AppSettings.fromJson("not json {"))
        assertEquals(AppSettings(), AppSettings.fromJson("{}"))
    }

    @Test
    fun unknownValuesAndOldFilesKeepWhatTheyCan() {
        // A file from a future version with an unknown enum and an extra key still loads.
        val s = AppSettings.fromJson("""{"schemaVersion":9,"themeMode":"SEPIA","amoled":true,"newThing":1}""")
        assertEquals(ThemeMode.SYSTEM, s.themeMode)
        assertEquals(true, s.amoled)
    }

    @Test
    fun outOfRangeValuesAreClamped() {
        val s = AppSettings.fromJson("""{"columnsPortrait":99,"columnsLandscape":0,"spacingDp":-4,"accent":-2}""")
        assertEquals(AppSettings.MAX_COLUMNS, s.columnsPortrait)
        assertEquals(AppSettings.MIN_COLUMNS, s.columnsLandscape)
        assertEquals(0, s.spacingDp)
        assertEquals(0, s.accent)
    }
}

package com.markfoundry.gallery.settings

import java.io.ByteArrayInputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsBackupTest {
    private val defaults = AppSettings()

    private fun ok(r: SettingsBackup.Result): SettingsBackup.Result.Ok {
        assertTrue("expected Ok, got $r", r is SettingsBackup.Result.Ok)
        return r as SettingsBackup.Result.Ok
    }

    private fun error(r: SettingsBackup.Result): String {
        assertTrue("expected Error, got $r", r is SettingsBackup.Result.Error)
        return (r as SettingsBackup.Result.Error).message
    }

    @Test
    fun exportThenImportGivesTheSameSettings() {
        val mine = LookPresets.apply(defaults, Look.MAGAZINE).copy(themeMode = ThemeMode.DARK, accent = 6, videoLoop = true, trashRetentionDays = 14)
        val r = ok(SettingsBackup.parse(SettingsBackup.export(mine), defaults))
        assertEquals(mine, r.settings)
        assertTrue(r.notes.isEmpty())
        assertEquals(SettingsRegistry.settings.count { it.get(mine) != it.get(defaults) }, r.changed)
    }

    @Test
    fun exportIsTaggedAndLeavesOutBookkeeping() {
        val o = JSONObject(SettingsBackup.export(defaults.copy(manageMediaPrompted = true)))
        assertEquals(SettingsBackup.FORMAT, o.getString("format"))
        val settings = o.getJSONObject("settings")
        assertTrue(!settings.has("manageMediaPrompted"))
        assertEquals(AppSettings.SCHEMA_VERSION, settings.getInt("schemaVersion"))
        assertEquals(SettingsRegistry.settings.size + 1, settings.length())
    }

    @Test
    fun importKeepsThisPhonesBookkeeping() {
        val text = """{"settings":{"amoled":true,"manageMediaPrompted":false}}"""
        val r = ok(SettingsBackup.parse(text, defaults.copy(manageMediaPrompted = true)))
        assertEquals(true, r.settings.manageMediaPrompted)
        assertEquals(true, r.settings.amoled)
    }

    @Test
    fun garbageIsRefusedWithAPlainReason() {
        assertTrue(error(SettingsBackup.parse("", defaults)).contains("empty"))
        assertTrue(error(SettingsBackup.parse("   \n", defaults)).contains("empty"))
        assertTrue(error(SettingsBackup.parse("\u0089PNG\r\n binary", defaults)).contains("not a settings backup"))
        assertTrue(error(SettingsBackup.parse("[1,2,3]", defaults)).contains("not a settings backup"))
        assertTrue(error(SettingsBackup.parse("""{"name":"holiday","items":[1]}""", defaults)).contains("No Photos settings"))
        assertTrue(error(SettingsBackup.parse("""{"format":"other-app","settings":{"amoled":true}}""", defaults)).contains("another app"))
        assertTrue(error(SettingsBackup.parse(null, defaults)).contains("too large"))
        assertTrue(error(SettingsBackup.parse("{" + " ".repeat(SettingsBackup.MAX_BYTES) + "}", defaults)).contains("too large"))
    }

    @Test
    fun aBareSettingsFileIsAccepted() {
        val r = ok(SettingsBackup.parse(defaults.copy(videoMute = true).toJson(), defaults))
        assertEquals(true, r.settings.videoMute)
        assertEquals(1, r.changed)
    }

    @Test
    fun aFutureVersionImportsWhatItUnderstands() {
        val text = """{"format":"photos-settings","formatVersion":4,"settings":{"schemaVersion":9,"amoled":true,"aiMagic":true,"cloudSync":"on"}}"""
        val r = ok(SettingsBackup.parse(text, defaults))
        assertEquals(true, r.settings.amoled)
        assertTrue(r.notes.any { it.contains("newer version") })
        assertTrue(r.notes.any { it.contains("aiMagic") && it.contains("cloudSync") && it.contains("2 settings") })
    }

    @Test
    fun outOfRangeValuesAreClampedAndSaidSo() {
        val text = """{"settings":{"columnsPortrait":99,"spacingDp":-4,"textScalePercent":400,"accent":42,"trashRetentionDays":0}}"""
        val r = ok(SettingsBackup.parse(text, defaults))
        assertEquals(AppSettings.MAX_COLUMNS, r.settings.columnsPortrait)
        assertEquals(0, r.settings.spacingDp)
        assertEquals(AppSettings.MAX_TEXT_SCALE, r.settings.textScalePercent)
        assertEquals(AppSettings.ACCENT_COUNT - 1, r.settings.accent)
        assertEquals(1, r.settings.trashRetentionDays)
        assertEquals(5, r.notes.size)
        assertTrue(r.notes.any { it == "Columns: 99 is out of range, used 8 columns." })
        // Clamped columns no longer match Classic.
        assertEquals(Look.CUSTOM, r.settings.look)
    }

    @Test
    fun wrongTypesAndUnknownChoicesKeepWhatThePhoneHas() {
        val current = defaults.copy(themeMode = ThemeMode.DARK, amoled = true)
        val text = """{"settings":{"themeMode":"SEPIA","amoled":"yes","columnsPortrait":"lots","videoLoop":true}}"""
        val r = ok(SettingsBackup.parse(text, current))
        assertEquals(ThemeMode.DARK, r.settings.themeMode)
        assertEquals(true, r.settings.amoled)
        assertEquals(current.columnsPortrait, r.settings.columnsPortrait)
        assertEquals(true, r.settings.videoLoop)
        assertEquals(3, r.notes.size)
        assertTrue(r.notes.any { it.startsWith("Theme: \"SEPIA\"") && it.endsWith("kept Dark.") })
        assertEquals(1, r.changed)
    }

    @Test
    fun missingKeysKeepThePhonesValues() {
        val current = defaults.copy(videoMute = true, grouping = Granularity.YEAR)
        val r = ok(SettingsBackup.parse("""{"settings":{"amoled":true}}""", current))
        assertEquals(true, r.settings.videoMute)
        assertEquals(Granularity.YEAR, r.settings.grouping)
        assertEquals(true, r.settings.amoled)
    }

    @Test
    fun aLookTheValuesDoNotMatchBecomesCustom() {
        val r = ok(SettingsBackup.parse("""{"settings":{"look":"COMPACT","columnsPortrait":3}}""", defaults))
        assertEquals(Look.CUSTOM, r.settings.look)
    }

    @Test
    fun aPreSchema3BackupOnANamedLookGetsAllOfThatLook() {
        val text = """{"format":"photos-settings","formatVersion":1,"settings":{"schemaVersion":2,"look":"MAGAZINE",
            "columnsPortrait":2,"columnsLandscape":4,"spacingDp":8,"tileCornerDp":20,"tileShape":"ORIGINAL","grouping":"DAY",
            "showVideoBadge":true,"showFavoriteBadge":true,"amoled":true}}"""
        val r = ok(SettingsBackup.parse(text, defaults))
        assertEquals(LookPresets.apply(defaults, Look.MAGAZINE).copy(amoled = true), r.settings)
    }

    /** What a v2 export of an untouched install held. */
    private val v2Export = """{"format":"photos-settings","formatVersion":1,"app":"Photos","settings":{"schemaVersion":2,
        "look":"CLASSIC","themeMode":"SYSTEM","amoled":false,"dynamicColor":true,"accent":0,"textScalePercent":100,"haptics":true,
        "columnsPortrait":4,"columnsLandscape":6,"spacingDp":2,"tileCornerDp":6,"tileShape":"SQUARE","grouping":"MONTH",
        "sortKey":"TAKEN","sortDescending":true,"pinchToZoomColumns":true,"showVideoBadge":true,"showFavoriteBadge":true,
        "startTab":"PHOTOS","viewerBackground":"BLACK","tapToHideUi":true,"swipeDownToClose":true,"keepScreenOnInViewer":false,
        "doubleTapZoomPercent":250,"videoAutoplay":true,"videoLoop":false,"videoMute":false,"trashRetentionDays":30,
        "confirmPermanentDelete":true,"stripLocationOnShare":true,"hideScreenshots":false}}"""

    @Test
    fun anUntouchedV2ExportImportsAsTheNewClassicWithoutNotes() {
        val r = ok(SettingsBackup.parse(v2Export, LookPresets.apply(defaults, Look.COMPACT)))
        assertEquals(defaults, r.settings)
        assertTrue(r.notes.toString(), r.notes.isEmpty())
    }

    @Test
    fun aV2AccentBeyondTheNewListIsMovedNotReportedAsOutOfRange() {
        val text = v2Export.replace("\"dynamicColor\":true,\"accent\":0", "\"dynamicColor\":false,\"accent\":7")
        val r = ok(SettingsBackup.parse(text, defaults))
        assertEquals(6, r.settings.accent)
        assertTrue(r.notes.toString(), r.notes.isEmpty())
    }

    @Test
    fun aPartialV2FileLeavesTheLookAlone() {
        val compact = LookPresets.apply(defaults, Look.COMPACT)
        val r = ok(SettingsBackup.parse("""{"settings":{"schemaVersion":2,"amoled":true}}""", compact))
        assertEquals(compact.copy(amoled = true), r.settings)
    }

    @Test
    fun readLimitedStopsAtTheCapAndStripsTheByteOrderMark() {
        assertNull(SettingsBackup.readLimited(ByteArrayInputStream(ByteArray(SettingsBackup.MAX_BYTES + 10) { 'a'.code.toByte() })))
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "{\"amoled\":true}".toByteArray()
        assertEquals("{\"amoled\":true}", SettingsBackup.readLimited(ByteArrayInputStream(bom)))
    }

    @Test
    fun fileNameCarriesTheDate() {
        assertEquals("photos-settings-2026-12-24.json", SettingsBackup.fileName("2026-12-24"))
    }
}

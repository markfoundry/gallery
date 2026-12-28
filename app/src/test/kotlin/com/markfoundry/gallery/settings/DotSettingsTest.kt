package com.markfoundry.gallery.settings

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Schema 4 and the Dot look (DESIGN-DOT 2): the tests its section 2.2 asks for, and the availability rule of 2.3. */
class DotSettingsTest {
    private val defaults = AppSettings()
    private val phone = Env(sdk = 35, systemDark = true, canOpenRoutes = true)
    private val r = SettingsRegistry

    /** A file the previous version wrote on [look]: schema 3, no uiStyle key. */
    private fun v3File(look: Look): String =
        JSONObject(LookPresets.apply(defaults, look).toJson()).apply {
            remove("uiStyle")
            put("schemaVersion", 3)
        }.toString()

    @Test
    fun aV3FileForEachOldLookReadsTheSameLookInTheStandardStyle() {
        for (look in listOf(Look.CLASSIC, Look.COMPACT, Look.MAGAZINE, Look.MINIMAL)) {
            val read = AppSettings.fromJson(v3File(look))
            assertEquals(look.name, look, read.look)
            assertEquals(look.name, UiStyle.STANDARD, read.uiStyle)
            assertEquals(look.name, look, LookPresets.normalize(read).look)
        }
        assertEquals(5, AppSettings.SCHEMA_VERSION)
        assertEquals(5, JSONObject(defaults.toJson()).getInt("schemaVersion"))
    }

    @Test
    fun theDotLookWritesItsRowAndClassicTakesTheStyleBackWithoutTouchingColours() {
        val mine = defaults.copy(accent = 2, dynamicColor = true, amoled = true, neutralSurfaces = false, themeMode = ThemeMode.DARK)
        val dot = LookPresets.apply(mine, Look.DOT)
        assertEquals(Look.DOT, dot.look)
        assertEquals(UiStyle.DOT, dot.uiStyle)
        assertEquals(HeaderStyle.DOT, dot.headerStyle)
        assertEquals(listOf(4, 7, 2, 0, 0), listOf(dot.columnsPortrait, dot.columnsLandscape, dot.spacingDp, dot.tileCornerDp, dot.gridEdgeDp))
        assertFalse(dot.showMemoriesStrip)
        // Dot ignores the colour choices; it never writes them.
        assertEquals(listOf(2, true, true, false), listOf(dot.accent, dot.dynamicColor, dot.amoled, dot.neutralSurfaces))
        assertEquals(ThemeMode.DARK, dot.themeMode)
        val back = LookPresets.apply(dot, Look.CLASSIC)
        assertEquals(UiStyle.STANDARD, back.uiStyle)
        assertEquals(listOf(2, true, true, false), listOf(back.accent, back.dynamicColor, back.amoled, back.neutralSurfaces))
        assertEquals(mine.copy(look = Look.CLASSIC, lookBase = Look.CLASSIC), back)
    }

    @Test
    fun aV4FileRoundTripsTheDotValues() {
        val s = LookPresets.apply(defaults, Look.DOT)
        val read = AppSettings.fromJson(s.toJson())
        assertEquals(s, read)
        assertEquals(listOf(UiStyle.DOT, Look.DOT, HeaderStyle.DOT, Look.DOT), listOf(read.uiStyle, read.look, read.headerStyle, read.lookBase))
    }

    @Test
    fun namesFromANewerAppFallBackAndImportSkipsThem() {
        val s = AppSettings.fromJson("""{"schemaVersion":9,"uiStyle":"NEON","look":"BRUTAL","headerStyle":"GLOW"}""")
        assertEquals(UiStyle.STANDARD, s.uiStyle)
        assertEquals(Look.CLASSIC, s.look)
        assertEquals(HeaderStyle.STANDARD, s.headerStyle)
        assertFalse(r.uiStyle.accepts("NEON"))
        assertTrue(r.uiStyle.accepts("DOT"))
        assertTrue(r.look.accepts("DOT"))
        val result = SettingsBackup.parse("""{"settings":{"schemaVersion":${AppSettings.SCHEMA_VERSION + 1},"uiStyle":"NEON","amoled":true}}""", defaults)
        val ok = result as SettingsBackup.Result.Ok
        assertEquals(UiStyle.STANDARD, ok.settings.uiStyle)
        assertTrue(ok.settings.amoled)
        assertTrue(ok.notes.joinToString(), ok.notes.any { "Style" in it })
    }

    @Test
    fun aV3BackupImportsUnchangedAndADotBackupBringsTheDotLook() {
        val compact = SettingsBackup.parse("""{"settings":${v3File(Look.COMPACT)}}""", defaults) as SettingsBackup.Result.Ok
        assertEquals(Look.COMPACT, compact.settings.look)
        assertEquals(UiStyle.STANDARD, compact.settings.uiStyle)
        assertTrue(compact.notes.joinToString(), compact.notes.isEmpty())
        val dot = SettingsBackup.parse(SettingsBackup.export(LookPresets.apply(defaults, Look.DOT)), defaults) as SettingsBackup.Result.Ok
        assertEquals(Look.DOT, dot.settings.look)
        assertEquals(UiStyle.DOT, dot.settings.uiStyle)
    }

    @Test
    fun aV3BackupRestoredWhileDotIsOnGivesTheBackupsLookNotCustom() {
        // Review 1225b, P2 10: a v3 file has no uiStyle, so the phone's DOT used to stay and the look read Custom.
        val onDot = LookPresets.apply(defaults, Look.DOT)
        val restored = SettingsBackup.parse("""{"settings":${v3File(Look.COMPACT)}}""", onDot) as SettingsBackup.Result.Ok
        assertEquals(Look.COMPACT, restored.settings.look)
        assertEquals(UiStyle.STANDARD, restored.settings.uiStyle)
        assertTrue(restored.notes.joinToString(), restored.notes.isEmpty())
        assertEquals("Look", SettingsBackup.changes(onDot, restored.settings).first { it.key == "look" }.title)
        assertEquals("Compact", SettingsBackup.changes(onDot, restored.settings).first { it.key == "look" }.to)
        // A v4 file that leaves uiStyle out on purpose keeps what the phone has.
        val v4 = """{"settings":{"schemaVersion":4,"amoled":true}}"""
        assertEquals(UiStyle.DOT, (SettingsBackup.parse(v4, onDot) as SettingsBackup.Result.Ok).settings.uiStyle)
    }

    @Test
    fun theStyleIsAPinnedSettingSoEditingItByHandMakesTheLookCustom() {
        assertTrue("uiStyle" in SettingsIndex.lookKeys)
        val dotStyle = SettingsIndex.change(r.uiStyle, UiStyle.DOT)(defaults)
        assertEquals(Look.CUSTOM, LookPresets.normalize(dotStyle).look)
        assertEquals(Look.CLASSIC, LookPresets.normalize(dotStyle).lookBase)
        // Back to Standard: the values are Classic's again.
        assertEquals(Look.CLASSIC, LookPresets.normalize(SettingsIndex.change(r.uiStyle, UiStyle.STANDARD)(LookPresets.normalize(dotStyle))).look)
        assertEquals("Dot", LookPresets.of(Look.DOT)!!.title)
        assertEquals("Dot", r.look.label(LookPresets.apply(defaults, Look.DOT)))
        assertEquals("Dot", r.headerStyle.label(defaults.copy(headerStyle = HeaderStyle.DOT)))
    }

    @Test
    fun colourSettingsAreKeptButDisabledUnderDotAndHiddenStaysHidden() {
        val dot = LookPresets.apply(defaults.copy(dynamicColor = false), Look.DOT)
        for (s in listOf(r.accent, r.dynamicColor, r.amoled, r.neutralSurfaces)) {
            assertEquals(s.key, Availability.Disabled(SettingsRegistry.NOT_USED_BY_DOT), s.availability(dot, phone))
        }
        // Without wallpaper colours (Android 11) those rows stay hidden, not disabled.
        assertEquals(Availability.Hidden, r.dynamicColor.availability(dot, Env(30)))
        assertEquals(Availability.Hidden, r.neutralSurfaces.availability(dot, Env(30)))
        // Standard keeps the old rules.
        assertEquals(Availability.Enabled, r.accent.availability(defaults, phone))
        assertTrue((r.accent.availability(defaults.copy(dynamicColor = true), phone) as Availability.Disabled).reason.startsWith("Turn off wallpaper"))
        // Theme mode and dot headers in Material colours stay available.
        assertEquals(Availability.Enabled, r.themeMode.availability(dot, phone))
        assertEquals(Availability.Enabled, r.headerStyle.availability(defaults, phone))
        assertEquals("Dark, Dot style", SettingsIndex.summary(Page.THEME, dot.copy(themeMode = ThemeMode.DARK), phone))
    }

    @Test
    fun theStyleSitsRightAfterTheLookAndSearchFindsIt() {
        val keys = r.settings.map { it.key }
        assertEquals(keys.indexOf("look") + 1, keys.indexOf("uiStyle"))
        assertEquals(Page.LOOK, SettingsIndex.pageOf("uiStyle"))
        for (q in listOf("dot", "matrix", "monochrome", "black and white")) assertTrue(q, "uiStyle" in r.search(q, defaults, phone).map { it.key })
    }
}

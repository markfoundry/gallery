package com.markfoundry.gallery.settings

import com.markfoundry.gallery.AppInfo
import java.io.ByteArrayInputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val mine = LookPresets.apply(defaults, Look.COMPACT).copy(themeMode = ThemeMode.DARK, accent = 6, videoLoop = true)
        val r = ok(SettingsBackup.parse(SettingsBackup.export(mine), defaults))
        assertEquals(mine, r.settings)
        assertTrue(r.notes.isEmpty())
        assertEquals(SettingsRegistry.settings.count { it.get(mine) != it.get(defaults) }, r.changed)
    }

    @Test
    fun theAppIconIsBackedUpAndRestoredAsWords() {
        val mine = defaults.copy(appIcon = AppIconChoice.SYSTEM)
        assertEquals("SYSTEM", JSONObject(SettingsBackup.export(mine)).getJSONObject("settings").getString("appIcon"))
        val r = ok(SettingsBackup.parse(SettingsBackup.export(mine), defaults))
        assertEquals(AppIconChoice.SYSTEM, r.settings.appIcon)
        assertEquals(1, r.changed)
        assertEquals(listOf(SettingsBackup.Change("appIcon", "App icon", "Dark", "Match phone theme")), SettingsBackup.changes(defaults, mine))
        // A backup from before the setting, or with a value this version does not know, leaves the phone's choice alone.
        val light = defaults.copy(appIcon = AppIconChoice.LIGHT)
        assertEquals(AppIconChoice.LIGHT, ok(SettingsBackup.parse("""{"settings":{"amoled":true}}""", light)).settings.appIcon)
        val odd = ok(SettingsBackup.parse("""{"settings":{"appIcon":"PURPLE"}}""", light))
        assertEquals(AppIconChoice.LIGHT, odd.settings.appIcon)
        assertTrue(odd.notes.toString(), odd.notes.single().startsWith("App icon:"))
    }

    @Test
    fun settingsNothingReadsAreLeftOutOfTheExport() {
        val mine = defaults.copy(peopleEnabled = true, vaultLockAfterSec = 60, vaultBiometric = true, trashRetentionDays = 14)
        val settings = JSONObject(SettingsBackup.export(mine)).getJSONObject("settings")
        for (key in SettingsBackup.NOT_BACKED_UP) assertFalse(key, settings.has(key))
        // Restoring that export onto a phone with other values changes nothing and lists nothing.
        val r = ok(SettingsBackup.parse(SettingsBackup.export(mine), defaults))
        assertEquals(defaults, r.settings)
        assertEquals(0, r.changed)
        assertTrue(SettingsBackup.changes(defaults, mine).isEmpty())
    }

    @Test
    fun anOldBackupWithThoseSettingsStillReadsWithoutNotesAndDoesNotApplyThem() {
        val text = """{"settings":{"amoled":true,"peopleEnabled":true,"vaultLockAfterSec":300,"vaultBiometric":true,"trashRetentionDays":7}}"""
        val r = ok(SettingsBackup.parse(text, defaults))
        assertEquals(defaults.copy(amoled = true), r.settings)
        assertTrue(r.notes.toString(), r.notes.isEmpty())
        assertEquals(1, r.changed)
    }

    @Test
    fun exportIsTaggedAndLeavesOutBookkeeping() {
        val o = JSONObject(SettingsBackup.export(defaults.copy(manageMediaPrompted = true)))
        assertEquals(SettingsBackup.FORMAT, o.getString("format"))
        val settings = o.getJSONObject("settings")
        assertTrue(!settings.has("manageMediaPrompted"))
        assertEquals(AppSettings.SCHEMA_VERSION, settings.getInt("schemaVersion"))
        assertEquals(SettingsRegistry.settings.size - SettingsBackup.NOT_BACKED_UP.size + 1, settings.length())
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
        // Design 5.45: every refusal starts "This is not a Photos settings file." and adds the reason.
        fun refused(text: String?, reason: String) {
            val m = error(SettingsBackup.parse(text, defaults))
            assertTrue(m, m.startsWith(SettingsBackup.NOT_A_FILE))
            assertTrue(m, m.contains(reason))
        }
        refused("", "empty")
        refused("   \n", "empty")
        refused("\u0089PNG\r\n binary", "could not be read")
        refused("[1,2,3]", "could not be read")
        refused("""{"name":"holiday","items":[1]}""", "no ${AppInfo.NAME} settings")
        refused("""{"format":"other-app","settings":{"amoled":true}}""", "another app")
        refused(null, "too large")
        refused("{" + " ".repeat(SettingsBackup.MAX_BYTES) + "}", "too large")
    }

    @Test
    fun aBareSettingsFileIsAccepted() {
        val r = ok(SettingsBackup.parse(defaults.copy(videoAutoplayMode = VideoAutoplay.OFF).toJson(), defaults))
        assertEquals(VideoAutoplay.OFF, r.settings.videoAutoplayMode)
        assertEquals(1, r.changed)
    }

    @Test
    fun anOldBackupsAutoplaySwitchSetsTheAutoplayChoice() {
        val off = ok(SettingsBackup.parse("""{"settings":{"videoAutoplay":false,"videoMute":false}}""", defaults))
        assertEquals(VideoAutoplay.OFF, off.settings.videoAutoplayMode)
        assertTrue(off.notes.toString(), off.notes.isEmpty())
        // The preview lists the choice once, not the legacy switches nothing reads.
        assertEquals(1, off.changed)
        assertEquals(listOf("videoAutoplayMode"), SettingsBackup.changes(defaults, off.settings).map { it.key })
        // The old default (autoplay on, sound on) reads Muted, as on the phone, even onto a phone set to With sound.
        val sound = defaults.copy(videoAutoplayMode = VideoAutoplay.WITH_SOUND)
        val old = ok(SettingsBackup.parse("""{"settings":{"videoAutoplay":true,"videoMute":false}}""", sound))
        assertEquals(VideoAutoplay.MUTED, old.settings.videoAutoplayMode)
        // A new backup carries the choice itself, and still holds the old keys for older versions.
        val export = SettingsBackup.export(sound.copy(videoAutoplay = false))
        assertTrue(JSONObject(export).getJSONObject("settings").has("videoAutoplay"))
        assertEquals(VideoAutoplay.WITH_SOUND, ok(SettingsBackup.parse(export, defaults)).settings.videoAutoplayMode)
        // A file without either key leaves the phone's choice alone.
        assertEquals(VideoAutoplay.WITH_SOUND, ok(SettingsBackup.parse("""{"settings":{"amoled":true}}""", sound)).settings.videoAutoplayMode)
    }

    @Test
    fun aFutureVersionImportsWhatItUnderstands() {
        val text = """{"format":"photos-settings","formatVersion":4,"settings":{"schemaVersion":9,"amoled":true,"aiMagic":true,"cloudSync":"on"}}"""
        val r = ok(SettingsBackup.parse(text, defaults))
        assertEquals(true, r.settings.amoled)
        assertTrue(r.newer)
        assertFalse(ok(SettingsBackup.parse(SettingsBackup.export(defaults), defaults)).newer)
        assertTrue(r.notes.any { it.contains("aiMagic") && it.contains("cloudSync") && it.contains("2 settings") })
    }

    @Test
    fun outOfRangeValuesAreClampedAndSaidSo() {
        val text = """{"settings":{"columnsPortrait":99,"spacingDp":-4,"textScalePercent":400,"accent":42,"doubleTapZoomPercent":9000}}"""
        val r = ok(SettingsBackup.parse(text, defaults))
        assertEquals(AppSettings.MAX_COLUMNS, r.settings.columnsPortrait)
        assertEquals(0, r.settings.spacingDp)
        assertEquals(AppSettings.MAX_TEXT_SCALE, r.settings.textScalePercent)
        assertEquals(AppSettings.ACCENT_COUNT - 1, r.settings.accent)
        assertEquals(500, r.settings.doubleTapZoomPercent)
        assertEquals(5, r.notes.size)
        assertTrue(r.notes.toString(), r.notes.any { it == "Columns: 99 is out of range, used 8 columns." })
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
        val text = """{"format":"photos-settings","formatVersion":1,"settings":{"schemaVersion":2,"look":"MINIMAL",
            "columnsPortrait":3,"columnsLandscape":5,"spacingDp":6,"tileCornerDp":16,"tileShape":"SQUARE","grouping":"YEAR",
            "showVideoBadge":false,"showFavoriteBadge":false,"amoled":true}}"""
        val r = ok(SettingsBackup.parse(text, defaults))
        assertEquals(LookPresets.apply(defaults, Look.MINIMAL).copy(amoled = true), r.settings)
    }

    /** A Magazine backup as schema 5 wrote it: every key of a phone on Magazine that also chose dark and accent 3. */
    private fun magazineBackup(version: Int): String {
        val o = JSONObject(defaults.copy(themeMode = ThemeMode.DARK, accent = 3).toJson()).put("schemaVersion", version)
        o.put("look", "MAGAZINE").put("lookBase", "MAGAZINE")
        o.put("columnsPortrait", 3).put("columnsLandscape", 5).put("spacingDp", 6).put("tileCornerDp", 20).put("gridEdgeDp", 12)
        o.put("tileShape", "TALL").put("grouping", "MONTH").put("headerStyle", "LARGE").put("headerSerif", true).put("stickyHeaders", false)
        o.put("sectionLead", true)
        return JSONObject().put("format", "photos-settings").put("formatVersion", 1).put("settings", o).toString()
    }

    @Test
    fun aMagazineBackupRestoresAsClassicAndSaysSoWhateverLookThePhoneIsOn() {
        val onCompact = LookPresets.apply(defaults, Look.COMPACT)
        val r = ok(SettingsBackup.parse(magazineBackup(5), onCompact))
        assertEquals(defaults.copy(themeMode = ThemeMode.DARK, accent = 3), r.settings)
        assertEquals(Look.CLASSIC, r.settings.look)
        assertEquals(listOf("Look: Magazine is no longer one of the looks, used Classic."), r.notes.filter { "Magazine" in it })
        // Nothing says the value was unknown or kept, and the Lead photo key every old backup holds is not reported as skipped.
        assertTrue(r.notes.none { "not a value" in it })
        assertTrue(r.notes.none { "Skipped" in it || "sectionLead" in it })
    }

    @Test
    fun aRetiredKeyIsSilentButAnUnknownOneIsStillReportedAsSkipped() {
        val r = ok(SettingsBackup.parse("""{"settings":{"amoled":true,"sectionLead":true,"futureThing":1}}""", defaults))
        assertEquals(listOf("Skipped 1 setting this version does not have: futureThing."), r.notes)
        assertTrue(r.settings.amoled)
    }

    @Test
    fun aMagazineNameInAFileAtTheCurrentSchemaIsRefusedLikeAnyUnknownValue() {
        val onCompact = LookPresets.apply(defaults, Look.COMPACT)
        val r = ok(SettingsBackup.parse(magazineBackup(AppSettings.SCHEMA_VERSION), onCompact))
        assertTrue(r.notes.any { it.startsWith("Look: \"MAGAZINE\" is not a value") && it.endsWith("kept Compact.") })
        assertTrue(r.notes.none { "no longer one of the looks" in it })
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

    /** An export as the previous version (schema 4) wrote it: [wallpaper] is what the phone had. */
    private fun v4Export(wallpaper: Boolean): String {
        val root = JSONObject(SettingsBackup.export(defaults.copy(dynamicColor = wallpaper)))
        root.getJSONObject("settings").put("schemaVersion", 4)
        return root.toString()
    }

    @Test
    fun anOldExportWithWallpaperColoursOnImportsAsOff() {
        val onNow = defaults.copy(dynamicColor = true)
        for ((name, text) in listOf("v4" to v4Export(true), "v2" to v2Export)) {
            val r = ok(SettingsBackup.parse(text, onNow))
            assertEquals(name, false, r.settings.dynamicColor)
            assertEquals(name, defaults, r.settings)
            assertEquals(name, listOf("dynamicColor"), SettingsBackup.changes(onNow, r.settings).map { it.key })
            assertTrue(name + r.notes.toString(), r.notes.isEmpty())
        }
        // Off in the file stays off; the phone's own choice is not what the file says.
        assertEquals(false, ok(SettingsBackup.parse(v4Export(false), onNow)).settings.dynamicColor)
    }

    @Test
    fun anOldFileThatLeavesWallpaperColoursOutKeepsThePhonesChoice() {
        val onNow = defaults.copy(dynamicColor = true)
        val r = ok(SettingsBackup.parse("""{"settings":{"schemaVersion":4,"amoled":true}}""", onNow))
        assertEquals(onNow.copy(amoled = true), r.settings)
    }

    @Test
    fun aCurrentExportCarriesWallpaperColoursAndRestoresThemEitherWay() {
        for (wallpaper in listOf(true, false)) {
            val export = SettingsBackup.export(defaults.copy(dynamicColor = wallpaper))
            val settings = JSONObject(export).getJSONObject("settings")
            assertEquals(6, settings.getInt("schemaVersion"))
            assertEquals(wallpaper, settings.getBoolean("dynamicColor"))
            // Onto a phone that has the other choice, and onto one that has the same.
            assertEquals(wallpaper, ok(SettingsBackup.parse(export, defaults.copy(dynamicColor = !wallpaper))).settings.dynamicColor)
            assertEquals(wallpaper, ok(SettingsBackup.parse(export, defaults.copy(dynamicColor = wallpaper))).settings.dynamicColor)
        }
        val on = ok(SettingsBackup.parse(SettingsBackup.export(defaults.copy(dynamicColor = true)), defaults))
        assertEquals(listOf("dynamicColor"), SettingsBackup.changes(defaults, on.settings).map { it.key })
        assertEquals(1, on.changed)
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
    fun theRestorePreviewListsEachChangeAsWords() {
        val incoming = LookPresets.apply(defaults, Look.COMPACT).copy(themeMode = ThemeMode.DARK)
        val changes = SettingsBackup.changes(defaults, incoming)
        val byKey = changes.associateBy { it.key }
        assertEquals(SettingsBackup.Change("look", "Look", "Classic", "Compact"), byKey["look"])
        assertEquals(SettingsBackup.Change("columnsPortrait", "Columns", "4 columns", "5 columns"), byKey["columnsPortrait"])
        assertEquals(SettingsBackup.Change("themeMode", "Theme", "System", "Dark"), byKey["themeMode"])
        assertEquals("1 dp", byKey.getValue("spacingDp").to)
        // In screen order, one line per changed setting, nothing for unchanged ones.
        assertEquals(SettingsRegistry.settings.count { it.get(defaults) != it.get(incoming) }, changes.size)
        assertEquals(changes.map { it.key }, SettingsRegistry.settings.map { it.key }.filter { it in byKey })
        assertTrue(SettingsBackup.changes(defaults, defaults).isEmpty())
        val order = SettingsBackup.changes(defaults, defaults.copy(sortDescending = false)).single()
        assertEquals(SettingsBackup.Change("sortDescending", "Order", "Newest first", "Oldest first"), order)
    }

    @Test
    fun resetAndUndoKeepThisPhonesBookkeeping() {
        val now = defaults.copy(onboardingDone = true, manageMediaPrompted = true, amoled = true)
        val reset = SettingsBackup.keepBookkeeping(AppSettings(), now)
        assertEquals(AppSettings().copy(onboardingDone = true, manageMediaPrompted = true), reset)
    }

    @Test
    fun resetAndUndoNeverAskAboutTheSmartFeaturesOrOfferTheTourAgain() {
        // 26 Dec: the setup step, the tour card and the tour are bookkeeping of this phone like the welcome.
        val now = defaults.copy(smartFeaturesAsked = true, tourOfferDismissed = true, tourSeen = true, amoled = true)
        assertEquals(
            AppSettings().copy(smartFeaturesAsked = true, tourOfferDismissed = true, tourSeen = true),
            SettingsBackup.keepBookkeeping(AppSettings(), now),
        )
        // Each flag on its own is carried over, so no one of the three is forgotten.
        assertEquals(true, SettingsBackup.keepBookkeeping(AppSettings(), defaults.copy(smartFeaturesAsked = true)).smartFeaturesAsked)
        assertEquals(true, SettingsBackup.keepBookkeeping(AppSettings(), defaults.copy(tourOfferDismissed = true)).tourOfferDismissed)
        assertEquals(true, SettingsBackup.keepBookkeeping(AppSettings(), defaults.copy(tourSeen = true)).tourSeen)
    }

    @Test
    fun theSetupFlagsAreNeitherExportedNorRestored() {
        val flagged = defaults.copy(smartFeaturesAsked = true, tourOfferDismissed = true, tourSeen = true)
        val settings = JSONObject(SettingsBackup.export(flagged)).getJSONObject("settings")
        for (key in listOf("smartFeaturesAsked", "tourOfferDismissed", "tourSeen")) assertTrue(key, !settings.has(key))
        // A file that carries them (hand edited) does not turn them on for this phone, and does not turn them off either.
        val text = """{"settings":{"amoled":true,"smartFeaturesAsked":false,"tourSeen":false}}"""
        val r = ok(SettingsBackup.parse(text, flagged))
        assertEquals(true, r.settings.smartFeaturesAsked)
        assertEquals(true, r.settings.tourSeen)
    }

    @Test
    fun theFileHoldsSettingsOnly() {
        // Design 5.45: no PIN, recovery code, face data, search history or file paths; only registry keys.
        val keys = JSONObject(SettingsBackup.export(defaults.copy(onboardingDone = true))).getJSONObject("settings").keys().asSequence().toSet()
        assertEquals(SettingsBackup.backedUp.map { it.key }.toSet() + "schemaVersion", keys)
        assertTrue((keys intersect SettingsRegistry.internalKeys) == setOf("schemaVersion"))
    }

    @Test
    fun fileNameCarriesTheDate() {
        assertEquals("photos-settings-2026-12-24.json", SettingsBackup.fileName("2026-12-24"))
    }
}

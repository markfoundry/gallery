package com.markfoundry.gallery.settings

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AppSettingsTest {
    @Test
    fun roundTrip() {
        val s = AppSettings(
            themeMode = ThemeMode.DARK, amoled = true, dynamicColor = true, accent = 3,
            columnsPortrait = 5, columnsLandscape = 11, spacingDp = 0, grouping = Granularity.DAY,
            manageMediaPrompted = true, gridEdgeDp = 12, headerStyle = HeaderStyle.OVERLINE, badgeStyle = BadgeStyle.PLAIN,
            density = UiDensity.COMPACT, navBarStyle = NavBarStyle.DOCKED, navLabels = NavLabels.NEVER, motion = MotionPref.REDUCED,
            tileShape = TileShape.TALL, lookBase = Look.MINIMAL, vaultLockAfterSec = 60, onboardingDone = true, peopleEnabled = true,
            gridDirection = GridDirection.BOTTOM_UP, uiStyle = UiStyle.DOT, saveEditMode = SaveEditMode.REPLACE,
            smartSearchEnabled = true, smartSearchCharging = false, smartSearchAuto = false,
            videoAutoplayMode = VideoAutoplay.WITH_SOUND, previewStrip = false, appIcon = AppIconChoice.SYSTEM,
            smartFeaturesAsked = true, tourOfferDismissed = true, tourSeen = true,
        )
        assertEquals(s, AppSettings.fromJson(s.toJson()))
    }

    @Test
    fun theSetupFlagsAreAdditiveAndDefaultToNotYetDone() {
        // 26 Dec (setupdl): a file from before the keys reads "not asked, not offered, not seen", without a schema bump.
        assertEquals(6, AppSettings.SCHEMA_VERSION)
        val d = AppSettings()
        assertEquals(false, d.smartFeaturesAsked)
        assertEquals(false, d.tourOfferDismissed)
        assertEquals(false, d.tourSeen)
        val before = JSONObject(AppSettings(themeMode = ThemeMode.DARK).toJson()).apply {
            remove("smartFeaturesAsked")
            remove("tourOfferDismissed")
            remove("tourSeen")
        }.toString()
        assertEquals(AppSettings(themeMode = ThemeMode.DARK), AppSettings.fromJson(before))
        // Each flag is its own key.
        assertEquals(AppSettings(smartFeaturesAsked = true), AppSettings.fromJson("""{"smartFeaturesAsked":true}"""))
        assertEquals(AppSettings(tourOfferDismissed = true), AppSettings.fromJson("""{"tourOfferDismissed":true}"""))
        assertEquals(AppSettings(tourSeen = true), AppSettings.fromJson("""{"tourSeen":true}"""))
        // Anything that is not a boolean reads "not yet".
        assertEquals(AppSettings(), AppSettings.fromJson("""{"smartFeaturesAsked":"yes","tourSeen":1}"""))
    }

    @Test
    fun theAppIconIsAdditiveAndDefaultsToTheDarkIconThatShips() {
        // 26 Dec: a file from before the key reads Dark (nothing is ever switched for it); an unknown value reads Dark too.
        assertEquals(6, AppSettings.SCHEMA_VERSION)
        assertEquals(AppIconChoice.DARK, AppSettings().appIcon)
        val before = JSONObject(AppSettings(themeMode = ThemeMode.DARK).toJson()).apply { remove("appIcon") }.toString()
        assertEquals(AppSettings(themeMode = ThemeMode.DARK), AppSettings.fromJson(before))
        assertEquals(AppIconChoice.DARK, AppSettings.fromJson("""{"appIcon":"PURPLE"}""").appIcon)
        assertEquals(AppIconChoice.DARK, AppSettings.fromJson("""{"appIcon":3}""").appIcon)
        for (choice in AppIconChoice.entries) assertEquals(choice, AppSettings.fromJson("""{"schemaVersion":4,"appIcon":"${choice.name}"}""").appIcon)
        assertEquals(AppIconChoice.DARK, load(v2Defaults).appIcon)
    }

    @Test
    fun smartSearchKeysAreAdditiveWithoutASchemaBump() {
        // Owner request 12-25: off by default, waits for the charger, keeps up once on. A file from before reads those.
        assertEquals(6, AppSettings.SCHEMA_VERSION)
        val d = AppSettings()
        assertEquals(false, d.smartSearchEnabled)
        assertEquals(true, d.smartSearchCharging)
        assertEquals(true, d.smartSearchAuto)
        val before = JSONObject(AppSettings(themeMode = ThemeMode.DARK).toJson()).apply {
            remove("smartSearchEnabled"); remove("smartSearchCharging"); remove("smartSearchAuto")
        }.toString()
        assertEquals(AppSettings(themeMode = ThemeMode.DARK), AppSettings.fromJson(before))
        assertEquals(true, AppSettings.fromJson("""{"schemaVersion":3,"smartSearchEnabled":true}""").smartSearchEnabled)
        assertEquals(true, AppSettings.fromJson("""{"smartSearchCharging":"yes"}""").smartSearchCharging)
    }

    @Test
    fun theSaveChoiceIsAdditiveWithoutASchemaBump() {
        // Owner request 12-25: a schema-4 file from before the key reads "Ask every time"; nothing else moves.
        assertEquals(6, AppSettings.SCHEMA_VERSION)
        val before = JSONObject(AppSettings(themeMode = ThemeMode.DARK).toJson()).apply { remove("saveEditMode") }.toString()
        assertEquals(AppSettings(themeMode = ThemeMode.DARK), AppSettings.fromJson(before))
        assertEquals(SaveEditMode.ASK, AppSettings().saveEditMode)
        assertEquals(SaveEditMode.ASK, AppSettings.fromJson("""{"saveEditMode":"SOMETIMES"}""").saveEditMode)
        assertEquals(SaveEditMode.COPY, AppSettings.fromJson("""{"schemaVersion":3,"saveEditMode":"COPY"}""").saveEditMode)
        assertEquals(SaveEditMode.ASK, load(v2Defaults).saveEditMode)
    }

    @Test
    fun theScrollDirectionIsAdditiveWithoutASchemaBump() {
        // A schema-3 file from before the field reads the default; nothing else moves. (Schema 4 is the Dot style's
        // uiStyle, DotSettingsTest; the direction itself never needed a bump.)
        assertEquals(6, AppSettings.SCHEMA_VERSION)
        val before = JSONObject(AppSettings(themeMode = ThemeMode.DARK).toJson()).apply { remove("gridDirection") }.toString()
        assertEquals(AppSettings(themeMode = ThemeMode.DARK), AppSettings.fromJson(before))
        assertEquals(GridDirection.TOP_DOWN, AppSettings.fromJson("""{"gridDirection":"SIDEWAYS"}""").gridDirection)
        assertEquals(GridDirection.BOTTOM_UP, AppSettings.fromJson("""{"schemaVersion":3,"gridDirection":"BOTTOM_UP"}""").gridDirection)
        // An old v2 file migrates with the default direction.
        assertEquals(GridDirection.TOP_DOWN, load(v2Defaults).gridDirection)
    }

    @Test
    fun theAutoplayChoiceIsReadFromTheOldSwitchesWhenTheFileHasNone() {
        fun mode(o: JSONObject) = AppSettings.fromJson(o.toString()).videoAutoplayMode
        // Every file from before the choice holds both old switches at their old defaults (autoplay on, sound on):
        // that cannot be told from a choice of sound, so it reads Muted (the owner, 12-25).
        val before = JSONObject(AppSettings().toJson()).apply { remove("videoAutoplayMode") }
        assertEquals(true, before.getBoolean("videoAutoplay"))
        assertEquals(false, before.getBoolean("videoMute"))
        assertEquals(VideoAutoplay.MUTED, mode(before))
        assertEquals(VideoAutoplay.MUTED, mode(JSONObject(before.toString()).put("videoMute", true)))
        // Autoplay turned off stays off, whatever the mute switch said.
        assertEquals(VideoAutoplay.OFF, mode(JSONObject(before.toString()).put("videoAutoplay", false)))
        assertEquals(VideoAutoplay.OFF, mode(JSONObject(before.toString()).put("videoAutoplay", false).put("videoMute", true)))
        // Once written, the choice wins over the old switches; an unknown value falls back the same way.
        assertEquals(VideoAutoplay.WITH_SOUND, AppSettings.fromJson("""{"videoAutoplayMode":"WITH_SOUND","videoAutoplay":false}""").videoAutoplayMode)
        assertEquals(VideoAutoplay.OFF, AppSettings.fromJson("""{"videoAutoplayMode":"LOUD","videoAutoplay":false}""").videoAutoplayMode)
        assertEquals(VideoAutoplay.MUTED, AppSettings.fromJson("{}").videoAutoplayMode)
        // The old switches are still written and read back unchanged (older versions and backups use them).
        val s = AppSettings(videoAutoplay = false, videoMute = true, videoAutoplayMode = VideoAutoplay.WITH_SOUND)
        assertEquals(s, AppSettings.fromJson(s.toJson()))
        // Old schema files migrate the same way.
        assertEquals(VideoAutoplay.OFF, load(v2("videoAutoplay" to false)).videoAutoplayMode)
        assertEquals(VideoAutoplay.MUTED, load(v2("videoMute" to false)).videoAutoplayMode)
        // No schema bump, like gridDirection: a file without the strip key reads it on.
        assertEquals(6, AppSettings.SCHEMA_VERSION)
        assertEquals(true, AppSettings.fromJson(JSONObject(AppSettings(previewStrip = false).toJson()).apply { remove("previewStrip") }.toString()).previewStrip)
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
        val s = AppSettings.fromJson("""{"columnsPortrait":99,"columnsLandscape":0,"spacingDp":-4,"accent":-2,"vaultLockAfterSec":45,"lookBase":"CUSTOM"}""")
        assertEquals(AppSettings.MAX_COLUMNS, s.columnsPortrait)
        assertEquals(AppSettings.MIN_COLUMNS, s.columnsLandscape)
        assertEquals(0, s.spacingDp)
        assertEquals(0, s.accent)
        assertEquals(0, s.vaultLockAfterSec)
        assertEquals(Look.CLASSIC, s.lookBase)
        // Landscape goes further than portrait.
        assertEquals(AppSettings.MAX_COLUMNS_LANDSCAPE, AppSettings.fromJson("""{"columnsLandscape":99}""").columnsLandscape)
    }

    // Migration from schema 1 and 2 (SettingsMigration). Files are read the way the store reads them: then normalized.

    private fun load(json: String) = LookPresets.normalize(AppSettings.fromJson(json))

    /** What v2 wrote for an untouched install, key for key. */
    private val v2Defaults = """{"schemaVersion":2,"themeMode":"SYSTEM","amoled":false,"dynamicColor":true,"accent":0,
        "look":"CLASSIC","textScalePercent":100,"columnsPortrait":4,"columnsLandscape":6,"spacingDp":2,"tileCornerDp":6,
        "tileShape":"SQUARE","grouping":"MONTH","pinchToZoomColumns":true,"showVideoBadge":true,"showFavoriteBadge":true,
        "hideScreenshots":false,"sortKey":"TAKEN","sortDescending":true,"startTab":"PHOTOS","viewerBackground":"BLACK",
        "tapToHideUi":true,"swipeDownToClose":true,"keepScreenOnInViewer":false,"doubleTapZoomPercent":250,
        "videoAutoplay":true,"videoLoop":false,"videoMute":false,"trashRetentionDays":30,"confirmPermanentDelete":true,
        "stripLocationOnShare":true,"haptics":true,"manageMediaPrompted":false}"""

    private fun v2(vararg changes: Pair<String, Any>): String {
        val o = JSONObject(v2Defaults)
        for ((k, v) in changes) o.put(k, v)
        return o.toString()
    }

    @Test
    fun anUntouchedV2InstallMovesToTheNewClassic() {
        assertEquals(AppSettings(), load(v2Defaults))
    }

    @Test
    fun v2ChoicesOutsideTheLookSurviveTheMove() {
        val s = load(v2("themeMode" to "DARK", "videoMute" to true, "manageMediaPrompted" to true, "trashRetentionDays" to 14))
        assertEquals(AppSettings(themeMode = ThemeMode.DARK, videoMute = true, manageMediaPrompted = true, trashRetentionDays = 14), s)
    }

    @Test
    fun aCustomisedV2GridKeepsEveryValueAndReadsCustom() {
        val s = load(v2("columnsPortrait" to 5, "look" to "CUSTOM"))
        assertEquals(listOf(5, 6, 2, 6), listOf(s.columnsPortrait, s.columnsLandscape, s.spacingDp, s.tileCornerDp))
        assertEquals(Granularity.MONTH, s.grouping)
        assertEquals(Look.CUSTOM, s.look)
        // Fields new in schema 3 start at their defaults.
        assertEquals(4, s.gridEdgeDp)
        assertEquals(HeaderStyle.STANDARD, s.headerStyle)
        assertEquals(NavBarStyle.FLOATING, s.navBarStyle)
    }

    @Test
    fun aV2NamedLookGetsTheNewVersionOfThatLook() {
        val oldMagazine = v2(
            "look" to "MAGAZINE", "columnsPortrait" to 2, "columnsLandscape" to 4, "spacingDp" to 8, "tileCornerDp" to 20,
            "tileShape" to "ORIGINAL", "grouping" to "DAY",
        )
        // Magazine is gone (schema 6): its v2 layout reads as the default look.
        assertEquals(AppSettings(), load(oldMagazine))
        assertEquals(Look.CLASSIC, load(oldMagazine).look)
        val oldMinimal = v2(
            "look" to "MINIMAL", "columnsPortrait" to 3, "columnsLandscape" to 5, "spacingDp" to 6, "tileCornerDp" to 16,
            "grouping" to "YEAR", "showVideoBadge" to false, "showFavoriteBadge" to false,
        )
        assertEquals(Look.MINIMAL, load(oldMinimal).look)
        assertEquals(2, load(oldMinimal).tileCornerDp)
    }

    @Test
    fun aV1FileMigratesToo() {
        val untouched = """{"schemaVersion":1,"themeMode":"DARK","amoled":false,"dynamicColor":true,"accent":0,
            "columnsPortrait":4,"columnsLandscape":6,"spacingDp":2,"grouping":"MONTH","manageMediaPrompted":true}"""
        assertEquals(AppSettings(themeMode = ThemeMode.DARK, manageMediaPrompted = true), load(untouched))
        // v1 had no corner key: a customised v1 grid keeps the corner v2 showed it (6).
        val custom = load(untouched.replace("\"columnsPortrait\":4", "\"columnsPortrait\":3"))
        assertEquals(listOf(3, 6, 2, 6), listOf(custom.columnsPortrait, custom.columnsLandscape, custom.spacingDp, custom.tileCornerDp))
        assertEquals(Look.CUSTOM, custom.look)
    }

    @Test
    fun accentsMoveOnlyWhenNeverPickedAndKeepTheirFamily() {
        fun accent(vararg c: Pair<String, Any>) = AppSettings.fromJson(v2(*c)).accent
        // Blue with wallpaper colours on was never picked (picking turns them off): the new default.
        assertEquals(AppSettings.DEFAULT_ACCENT, accent())
        // Blue picked on purpose stays Blue.
        assertEquals(0, accent("dynamicColor" to false))
        // The first five keep their index.
        assertEquals(3, accent("accent" to 3, "dynamicColor" to false))
        assertEquals(4, accent("accent" to 4))
        // Forest -> Verdigris, Coral -> Persimmon, Graphite -> its new index.
        assertEquals(1, accent("accent" to 5, "dynamicColor" to false))
        assertEquals(5, accent("accent" to 6, "dynamicColor" to false))
        assertEquals(6, accent("accent" to 7, "dynamicColor" to false))
        assertEquals(AppSettings.ACCENT_COUNT - 1, accent("accent" to 42))
    }

    // Schema 5 (owner decision 12-28, later #1607): wallpaper colours are off by default, so the app opens in Persimmon.

    /** A file as the previous version (schema 4) wrote it: every key, `dynamicColor` as given. */
    private fun v4(wallpaper: Boolean, vararg changes: Pair<String, Any>): String {
        val o = JSONObject(AppSettings(dynamicColor = wallpaper).toJson()).put("schemaVersion", 4)
        for ((k, v) in changes) o.put(k, v)
        return o.toString()
    }

    @Test
    fun wallpaperColoursAreOffByDefaultAndAMissingKeyReadsOff() {
        assertEquals(6, AppSettings.SCHEMA_VERSION)
        assertEquals(false, AppSettings().dynamicColor)
        assertEquals(AppSettings.DEFAULT_ACCENT, AppSettings().accent)
        assertEquals(false, JSONObject(AppSettings().toJson()).getBoolean("dynamicColor"))
        for (text in listOf("{}", """{"schemaVersion":5}""", """{"schemaVersion":4}""", """{"schemaVersion":4,"amoled":true}""", """{"amoled":true}""")) {
            assertEquals(text, false, AppSettings.fromJson(text).dynamicColor)
        }
        assertEquals(false, AppSettings.fromJson(null).dynamicColor)
        assertEquals(false, AppSettings.fromJson("not json").dynamicColor)
        // A key that is not a boolean reads the default too.
        assertEquals(false, AppSettings.fromJson("""{"schemaVersion":5,"dynamicColor":"yes"}""").dynamicColor)
    }

    @Test
    fun aV4FileWithWallpaperColoursOnMovesToOffAndNothingElseMoves() {
        val mine = AppSettings(themeMode = ThemeMode.DARK, amoled = true, columnsPortrait = 5)
        for (version in 3..4) {
            val file = JSONObject(mine.copy(dynamicColor = true).toJson()).put("schemaVersion", version).toString()
            assertEquals("v$version", LookPresets.normalize(mine), LookPresets.normalize(AppSettings.fromJson(file)))
        }
        // A picked accent is kept; the switch is the only thing that moves.
        val picked = AppSettings.fromJson(v4(true, "accent" to 3))
        assertEquals(listOf(false, 3), listOf(picked.dynamicColor, picked.accent))
        assertEquals(AppSettings(accent = 3), picked)
        // Off stays off, with any accent.
        assertEquals(AppSettings(accent = 0), AppSettings.fromJson(v4(false, "accent" to 0)))
        // An untouched v4 file with it on reads as the new default, whole.
        assertEquals(AppSettings(), AppSettings.fromJson(v4(true)))
    }

    @Test
    fun aV1OrV2FileWithWallpaperColoursOnReadsOffToo() {
        assertEquals(false, load(v2Defaults).dynamicColor)
        assertEquals(false, load(v2("accent" to 4)).dynamicColor)
        // A v2 file without the key still counts as "on" for the accent step (Blue was never picked), so it ends on Persimmon, wallpaper off.
        val without = JSONObject(v2Defaults).apply { remove("dynamicColor") }.toString()
        assertEquals(AppSettings(), load(without))
        assertEquals(AppSettings(accent = 0), load(v2("dynamicColor" to false)))
    }

    @Test
    fun aV5FileKeepsAWallpaperColoursChoiceAndANewerFileIsNotTouched() {
        val on = AppSettings(dynamicColor = true)
        assertEquals(6, JSONObject(on.toJson()).getInt("schemaVersion"))
        assertEquals(on, AppSettings.fromJson(on.toJson()))
        assertEquals(true, AppSettings.fromJson("""{"schemaVersion":5,"dynamicColor":true}""").dynamicColor)
        assertEquals(true, AppSettings.fromJson("""{"schemaVersion":9,"dynamicColor":true}""").dynamicColor)
        // A file with no version is read as the current one: nothing moves.
        assertEquals(true, AppSettings.fromJson("""{"dynamicColor":true}""").dynamicColor)
    }

    @Test
    fun aDeliberateOnAfterTheMoveSticksAcrossRestarts() {
        val moved = AppSettings.fromJson(v4(true))
        val turnedOn = moved.copy(dynamicColor = true)
        val reloaded = AppSettings.fromJson(turnedOn.toJson())
        assertEquals(true, reloaded.dynamicColor)
        assertEquals(reloaded, AppSettings.fromJson(reloaded.toJson()))
    }

    @Test
    fun aV3FileWithTheOldNumbersIsNotMigrated() {
        val s = AppSettings(columnsLandscape = 6, spacingDp = 2, tileCornerDp = 6, grouping = Granularity.MONTH, accent = 0, look = Look.CUSTOM)
        assertEquals(s, AppSettings.fromJson(s.toJson()))
        // Nor is a file from a newer version.
        val future = JSONObject(v2Defaults).put("schemaVersion", 9).toString()
        assertEquals(6, AppSettings.fromJson(future).tileCornerDp)
        assertEquals(0, AppSettings.fromJson(future).accent)
    }

    // Schema 6 (owner request 12-29): the Magazine look is gone. Anyone who had it gets Classic, nothing else moves.

    /** The Magazine row exactly as schema 5 wrote it (a frozen copy: the look no longer exists). */
    private val magazineRow = mapOf(
        "columnsPortrait" to 3, "columnsLandscape" to 5, "spacingDp" to 6, "tileCornerDp" to 20, "gridEdgeDp" to 12,
        "tileShape" to "TALL", "grouping" to "MONTH", "headerStyle" to "LARGE", "headerSerif" to true, "stickyHeaders" to false,
        "sectionLead" to true, "showVideoBadge" to true, "showFavoriteBadge" to true, "badgeStyle" to "PILL",
        "density" to "COMFORTABLE", "navBarStyle" to "FLOATING", "navLabels" to "SELECTED", "hideBarsOnScroll" to false,
        "showMemoriesStrip" to true, "uiStyle" to "STANDARD",
    )

    /** The choices of someone who picked Magazine, outside the look. */
    private val mineOutsideTheLook = AppSettings(themeMode = ThemeMode.DARK, amoled = true, accent = 3, videoLoop = true, trashRetentionDays = 14, hideScreenshots = true)

    /** What that person had saved: schema 5 unless [changes] say otherwise. */
    private fun v5Magazine(vararg changes: Pair<String, Any>): String {
        val o = JSONObject(mineOutsideTheLook.toJson()).put("schemaVersion", 5).put("look", "MAGAZINE").put("lookBase", "MAGAZINE")
        for ((k, v) in magazineRow) o.put(k, v)
        for ((k, v) in changes) o.put(k, v)
        return o.toString()
    }

    @Test
    fun aV5MagazineFileGetsClassicAndKeepsEveryChoiceOutsideTheLook() {
        val s = load(v5Magazine())
        assertEquals(Look.CLASSIC, s.look)
        assertEquals(Look.CLASSIC, s.lookBase)
        // Classic's whole layout, none of Magazine's, and the rest as it was saved.
        assertEquals(mineOutsideTheLook, s)
        assertEquals(listOf(4, 7, 3, 12, 4, TileShape.SQUARE, Granularity.DAY), listOf(s.columnsPortrait, s.columnsLandscape, s.spacingDp, s.tileCornerDp, s.gridEdgeDp, s.tileShape, s.grouping))
        assertEquals(listOf(HeaderStyle.STANDARD, false, true), listOf(s.headerStyle, s.headerSerif, s.stickyHeaders))
    }

    @Test
    fun aV4OrV3MagazineFileGetsClassicToo() {
        // v4 with wallpaper colours on: both steps run, so it is also moved to wallpaper colours off.
        assertEquals(mineOutsideTheLook, load(v5Magazine("schemaVersion" to 4, "dynamicColor" to true)))
        assertEquals(mineOutsideTheLook, load(JSONObject(v5Magazine("schemaVersion" to 3)).apply { remove("uiStyle") }.toString()))
    }

    @Test
    fun aMagazineFileThatHadBecomeCustomKeepsItsOwnValuesAndReadsBasedOnClassic() {
        val s = load(v5Magazine("look" to "CUSTOM", "columnsPortrait" to 5, "tileCornerDp" to 8))
        assertEquals(Look.CUSTOM, s.look)
        assertEquals(Look.CLASSIC, s.lookBase)
        assertEquals(listOf(5, 8, TileShape.TALL, HeaderStyle.LARGE, true), listOf(s.columnsPortrait, s.tileCornerDp, s.tileShape, s.headerStyle, s.headerSerif))
        assertEquals(mineOutsideTheLook.themeMode, s.themeMode)
    }

    @Test
    fun aLookNameThatDoesNotExistReadsAsClassicAndNeverThrows() {
        for (name in listOf("MAGAZINE", "HOLOGRAM", "", "magazine", "classic")) {
            for (version in listOf(6, 7)) {
                val text = JSONObject(AppSettings().toJson()).put("schemaVersion", version).put("look", name).put("lookBase", name).toString()
                val s = AppSettings.fromJson(text)
                assertEquals("$name v$version", listOf(Look.CLASSIC, Look.CLASSIC), listOf(s.look, s.lookBase))
            }
        }
        // A file with no version is the current one: the name is unknown there, the values are what it stores, and the look is named for them.
        val unversioned = JSONObject(v5Magazine()).apply { remove("schemaVersion") }.toString()
        val s = AppSettings.fromJson(unversioned)
        assertEquals(listOf(Look.CLASSIC, 3, TileShape.TALL), listOf(s.look, s.columnsPortrait, s.tileShape))
        assertEquals(Look.CUSTOM, LookPresets.normalize(s).look)
        assertEquals(Look.CLASSIC, LookPresets.normalize(s).lookBase)
        // A look that is not even text.
        assertEquals(Look.CLASSIC, AppSettings.fromJson("""{"schemaVersion":6,"look":7,"lookBase":null}""").look)
    }

    @Test
    fun theLeadPhotoSwitchOfAnOlderFileIsReadPastAndNeverWrittenAgain() {
        for (version in listOf(5, 6)) {
            val file = JSONObject(AppSettings(accent = 3).toJson()).put("schemaVersion", version).put("sectionLead", true).toString()
            assertEquals("v$version", AppSettings(accent = 3), AppSettings.fromJson(file))
        }
        assertFalse(JSONObject(AppSettings().toJson()).has("sectionLead"))
        assertFalse(JSONObject(AppSettings.fromJson(v5Magazine()).toJson()).has("sectionLead"))
    }

    @Test
    fun migrationIsStableOnceSaved() {
        for (file in listOf(v2Defaults, v2("columnsPortrait" to 5, "look" to "CUSTOM"), v2("accent" to 7, "dynamicColor" to false), v5Magazine())) {
            val once = load(file)
            assertEquals(once, load(once.toJson()))
        }
    }
}

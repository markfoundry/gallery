package com.markfoundry.gallery.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsIndexTest {
    private val defaults = AppSettings()
    private val phone = Env(sdk = 36, systemDark = true, canOpenRoutes = true)

    /** The store runs normalize after every change; the tests do the same. */
    private fun apply(s: AppSettings, change: (AppSettings) -> AppSettings) = LookPresets.normalize(change(s))

    @Test
    fun everyEntryWithARowSitsOnExactlyOnePageItsOwn() {
        val placed = SettingsIndex.layout.flatMap { (page, groups) -> groups.flatMap { g -> g.keys.map { it to page } } }
        assertEquals("an entry is on two pages or twice on one", placed.size, placed.map { it.first }.toSet().size)
        for ((key, page) in placed) assertEquals(key, SettingsRegistry.entry(key)!!.page, page)
        // Everything that can be shown has a place; only the home control and the People and Vault copies do not.
        val unplaced = SettingsRegistry.entries.map { it.key }.toSet() - placed.map { it.first }.toSet()
        // Nor do the two video switches "Autoplay videos" replaced (12-25).
        assertEquals(setOf("settingsAdvanced", "peopleEnabled", "vaultLockAfterSec", "vaultBiometric", "videoAutoplay", "videoMute"), unplaced)
    }

    @Test
    fun advancedReachesEverySettingThatHasARowAndSimpleSixteen() {
        fun shownSettings(advanced: Boolean) = Page.entries
            .flatMap { SettingsIndex.shown(it, defaults, phone, advanced) }
            .flatMap { it.entries }
            .filterIsInstance<Setting<*>>()
        val all = shownSettings(advanced = true).map { it.key }.toSet()
        val visible = SettingsRegistry.settings.filter { SettingsRegistry.visible(it, defaults, phone) }.map { it.key }.toSet()
        assertEquals(visible, all)
        // 16 in design 5.38, plus the owner's scroll direction (12-24), the Dot style (DESIGN-DOT 2.3), the save
        // choice (12-25), Smart search's three switches (12-25), the recents-preview switch and Live Text's three (12-25),
        // and the App icon choice (26 Dec).
        assertEquals(27, shownSettings(advanced = false).size)
    }

    @Test
    fun aGroupHasAnIconWellOnEveryRowOrOnNone() {
        for ((page, groups) in SettingsIndex.layout) {
            for (group in groups) {
                val wells = group.keys.map { it in SettingsIndex.iconWellCards }
                assertTrue("${page.key}: ${group.keys} mixes rows with and without an icon well", wells.all { it } || wells.none { it })
            }
        }
    }

    @Test
    fun aFeatureThatIsOnSaysWhereItsModelFilesStandInsteadOfOn() {
        val on = defaults.copy(smartSearchEnabled = true, liveTextEnabled = true)
        // The five states, for each of the two rows.
        val smartLine = mapOf(
            ModelHome.UNKNOWN to "On, finds photos by what is in them",
            ModelHome.READY to "On, finds photos by what is in them",
            ModelHome.MISSING to "Needs a download",
            ModelHome.DOWNLOADING to "Downloading model files",
            ModelHome.COPYING to "Copying model files",
        )
        val liveLine = mapOf(
            ModelHome.UNKNOWN to "On, copy text and search it",
            ModelHome.READY to "On, copy text and search it",
            ModelHome.MISSING to "Needs a download",
            ModelHome.DOWNLOADING to "Downloading model files",
            ModelHome.COPYING to "Copying model files",
        )
        assertEquals(ModelHome.entries.toSet(), smartLine.keys)
        for ((state, line) in smartLine) assertEquals("smart $state", line, SettingsIndex.summary(Page.SMART_SEARCH, on, phone, smart = state))
        for ((state, line) in liveLine) assertEquals("live text $state", line, SettingsIndex.summary(Page.LIVE_TEXT, on, phone, liveText = state))
        // Without the text index the ready line says so; the default is "files in place".
        assertEquals("On, copy text from a photo", SettingsIndex.summary(Page.LIVE_TEXT, on.copy(liveTextIndex = false), phone))
        // Each feature reads only its own files, and off is off whatever the files are.
        assertEquals("On, copy text and search it", SettingsIndex.summary(Page.LIVE_TEXT, on, phone, smart = ModelHome.MISSING))
        for (state in ModelHome.entries) {
            assertEquals("Off", SettingsIndex.summary(Page.LIVE_TEXT, on.copy(liveTextEnabled = false), phone, liveText = state))
            assertEquals("Off", SettingsIndex.summary(Page.SMART_SEARCH, on.copy(smartSearchEnabled = false), phone, smart = state))
        }
    }

    @Test
    fun switchingToSimpleHidesRowsButKeepsTheirValues() {
        val s = defaults.copy(videoLoop = true)
        val simple = SettingsIndex.shown(Page.VIEWER, s, phone, advanced = false).flatMap { it.entries }.map { it.key }
        assertFalse("videoLoop" in simple)
        assertEquals(listOf("viewerBackground", "swipeDownToClose", "previewStrip", "videoAutoplayMode", "saveEditMode"), simple)
        assertTrue(s.videoLoop)
    }

    @Test
    fun aSearchResultShowsItsRowEvenInSimpleMode() {
        val shown = SettingsIndex.shown(Page.VIEWER, defaults, phone, advanced = false, reveal = "videoLoop").flatMap { it.entries }.map { it.key }
        assertTrue("videoLoop" in shown)
        assertFalse("videoLoop" in SettingsIndex.shown(Page.VIEWER, defaults, phone, advanced = false).flatMap { it.entries }.map { it.key })
    }

    @Test
    fun searchingCornerFindsTileCornersOnAppLook() {
        val hit = SettingsRegistry.search("corner", defaults, phone).first()
        assertEquals("tileCornerDp", hit.key)
        assertEquals("Tile corners", hit.title)
        assertEquals(Page.LOOK, SettingsIndex.pageOf(hit.key))
        assertEquals("App look > Tiles", SettingsIndex.breadcrumb(hit.key))
    }

    @Test
    fun breadcrumbsNameThePageAndTheGroup() {
        assertEquals("Viewer > Video", SettingsIndex.breadcrumb("videoLoop"))
        assertEquals("Viewer > Video", SettingsIndex.breadcrumb("videoAutoplayMode"))
        assertEquals("Viewer", SettingsIndex.breadcrumb("previewStrip"))
        assertEquals("Viewer", SettingsIndex.breadcrumb("swipeDownToClose"))
        assertEquals("Grid", SettingsIndex.breadcrumb("grouping"))
        assertEquals("Privacy > On this phone only", SettingsIndex.breadcrumb("onDevice"))
        assertEquals("Theme and colour > Colour", SettingsIndex.breadcrumb("accent"))
    }

    @Test
    fun aFineTuneEditMakesTheLookCustomAndRemembersTheBase() {
        val r = SettingsRegistry
        // Columns count as a zoom level for a pinch, but a Settings control is a deliberate edit.
        val columns = apply(defaults, SettingsIndex.change(r.columnsPortrait, 5))
        assertEquals(Look.CUSTOM, columns.look)
        assertEquals(Look.CLASSIC, columns.lookBase)
        assertEquals("Custom (based on Classic)", SettingsIndex.lookName(columns))
        val gap = apply(LookPresets.apply(defaults, Look.MAGAZINE), SettingsIndex.change(r.spacing, 0))
        assertEquals(Look.CUSTOM, gap.look)
        assertEquals(Look.MAGAZINE, gap.lookBase)
        // Back to the preset's value: the look is named again.
        assertEquals(Look.CLASSIC, apply(columns, SettingsIndex.change(r.columnsPortrait, 4)).look)
        // Settings outside the look never touch it.
        assertEquals(Look.CLASSIC, apply(defaults, SettingsIndex.change(r.themeMode, ThemeMode.DARK)).look)
        assertEquals(Look.CLASSIC, apply(defaults, SettingsIndex.change(r.amoled, true)).look)
        // A pinch (no Settings control) keeps the look.
        assertEquals(Look.CLASSIC, LookPresets.normalize(defaults.copy(columnsPortrait = 6)).look)
    }

    @Test
    fun resetToDefaultFollowsTheSameRule() {
        val r = SettingsRegistry
        val magazine = LookPresets.apply(defaults, Look.MAGAZINE)
        val reset = apply(magazine, SettingsIndex.resetChange(r.tileCorner))
        assertEquals(12, reset.tileCornerDp)
        assertEquals(Look.CUSTOM, reset.look)
        val look = apply(magazine, SettingsIndex.resetChange(r.look))
        assertEquals(Look.CLASSIC, look.look)
        assertEquals(defaults.columnsPortrait, look.columnsPortrait)
    }

    @Test
    fun summariesAreBuiltFromValues() {
        val noWallpaper = defaults.copy(dynamicColor = false)
        assertEquals("System, Persimmon", SettingsIndex.summary(Page.THEME, noWallpaper, phone))
        assertEquals("System, Wallpaper colours", SettingsIndex.summary(Page.THEME, defaults, phone))
        assertEquals("Dark, Blue, pure black", SettingsIndex.summary(Page.THEME, noWallpaper.copy(themeMode = ThemeMode.DARK, accent = 0, amoled = true), phone))
        // Pure black does nothing in the light theme, so the summary does not claim it.
        assertEquals("Light, Persimmon", SettingsIndex.summary(Page.THEME, noWallpaper.copy(themeMode = ThemeMode.LIGHT, amoled = true), phone))
        assertEquals("4 columns, by day", SettingsIndex.summary(Page.GRID, defaults, phone))
        assertEquals("3 columns, sorted by name, no screenshots", SettingsIndex.summary(Page.GRID, defaults.copy(columnsPortrait = 3, sortKey = SortKey.NAME, hideScreenshots = true), phone))
        assertEquals("Black background, videos play muted", SettingsIndex.summary(Page.VIEWER, defaults, phone))
        assertEquals("Black background, videos play with sound", SettingsIndex.summary(Page.VIEWER, defaults.copy(videoAutoplayMode = VideoAutoplay.WITH_SOUND), phone))
        assertEquals("Theme background", SettingsIndex.summary(Page.VIEWER, defaults.copy(viewerBackground = ViewerBackground.THEME, videoAutoplayMode = VideoAutoplay.OFF), phone))
        // The legacy switch says nothing any more.
        assertEquals("Black background, videos play muted", SettingsIndex.summary(Page.VIEWER, defaults.copy(videoAutoplay = false), phone))
        assertEquals("Trash first, location removed when sharing", SettingsIndex.summary(Page.DELETE_SHARE, defaults, phone))
        assertEquals("Model downloads off", SettingsIndex.summary(Page.PRIVACY, defaults, phone, privacy = "Model downloads off"))
        assertEquals("No internet permission", SettingsIndex.summary(Page.PRIVACY, defaults, phone, privacy = "No internet permission"))
        // Without anything to say, the page shows the safe default.
        assertEquals("Model downloads off", SettingsIndex.summary(Page.PRIVACY, defaults, phone))
        assertEquals("Classic", SettingsIndex.summary(Page.LOOK, defaults, phone))
        assertEquals("4 columns, by day, bottom to top", SettingsIndex.summary(Page.GRID, defaults.copy(gridDirection = GridDirection.BOTTOM_UP), phone))
    }

    @Test
    fun theScrollDirectionSitsWithTheOrderAndSaysWhatItDoes() {
        val grid = SettingsIndex.shown(Page.GRID, defaults, phone, advanced = false).flatMap { it.entries }.map { it.key }
        assertEquals(listOf("grouping", "sortKey", "sortDescending", "gridDirection", "hideScreenshots"), grid.take(5))
        assertEquals("Grid", SettingsIndex.breadcrumb("gridDirection"))
        fun line(d: GridDirection, key: SortKey = SortKey.TAKEN, descending: Boolean = true) = SettingsIndex.directionLine(d, key, descending)
        assertEquals("Newest at the top. Scroll down to go back in time.", line(GridDirection.TOP_DOWN))
        assertEquals("Newest at the bottom. Scroll up to go back in time.", line(GridDirection.BOTTOM_UP))
        // With "Newest first" off the list starts with the oldest, at whichever edge the grid starts from.
        assertEquals("Oldest at the bottom. Scroll up for newer photos.", line(GridDirection.BOTTOM_UP, descending = false))
        assertEquals("Oldest at the top. Scroll down for newer photos.", line(GridDirection.TOP_DOWN, SortKey.ADDED, descending = false))
        assertEquals("A at the bottom. Scroll up for the rest.", line(GridDirection.BOTTOM_UP, SortKey.NAME, descending = false))
        assertEquals("Largest at the top. Scroll down for the rest.", line(GridDirection.TOP_DOWN, SortKey.SIZE))
        // Not a look key: changing it never makes the look Custom.
        assertEquals(Look.CLASSIC, apply(defaults, SettingsIndex.change(SettingsRegistry.gridDirection, GridDirection.BOTTOM_UP)).look)
    }

    @Test
    fun theDescendingSwitchNamesWhatItDoes() {
        assertEquals("Newest first", SettingsIndex.descendingTitle(SortKey.TAKEN))
        assertEquals("Newest first", SettingsIndex.descendingTitle(SortKey.ADDED))
        assertEquals("Z to A", SettingsIndex.descendingTitle(SortKey.NAME))
        assertEquals("Largest first", SettingsIndex.descendingTitle(SortKey.SIZE))
    }

    @Test
    fun pageKeysRoundTripForTheSettingsPageRoute() {
        for (p in Page.entries) assertEquals(p, Page.of(p.key))
        assertEquals(null, Page.of("nope"))
        assertEquals(Page.entries.size, Page.entries.map { it.key }.toSet().size)
    }
}

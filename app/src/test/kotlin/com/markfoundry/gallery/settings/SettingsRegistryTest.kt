package com.markfoundry.gallery.settings

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsRegistryTest {
    private val defaults = AppSettings()
    private val phone = Env(sdk = 36)

    private fun json(s: AppSettings): JSONObject = JSONObject(s.toJson())

    @Test
    fun everyJsonKeyHasExactlyOneRegistryEntry() {
        val registryKeys = SettingsRegistry.settings.map { it.key }
        assertEquals("duplicate keys", registryKeys.size, registryKeys.toSet().size)
        // A new AppSettings field without an entry fails here; so does an entry whose field was removed.
        assertEquals(SettingsRegistry.jsonSettingKeys(), registryKeys.toSet())
        assertEquals(setOf("schemaVersion", "manageMediaPrompted", "onboardingDone", "lookBase"), SettingsRegistry.internalKeys)
    }

    @Test
    fun eachEntryWritesItsOwnKeyAndNothingElse() {
        val base = json(defaults)
        for (s in SettingsRegistry.settings) {
            val changed = json(s.other(defaults))
            val diff = base.keys().asSequence().filter { base.get(it) != changed.get(it) }.toList()
            assertEquals("entry ${s.key} changed $diff", listOf(s.key), diff)
            assertTrue(s.key, s.isChanged(s.other(defaults)))
            assertFalse(s.key, s.isChanged(defaults))
        }
    }

    @Test
    fun resetPutsBackTheDefaultOnly() {
        val everything = SettingsRegistry.settings.fold(defaults) { acc, s -> s.other(acc) }
        for (s in SettingsRegistry.settings) {
            val reset = s.reset(everything)
            assertFalse(s.key, s.isChanged(reset))
            // Other settings are untouched (the look reset re-applies Classic's layout keys, which is its job).
            val untouched = SettingsRegistry.settings.filter { it !== s && (s !== SettingsRegistry.look || it.key !in LookPresets.of(Look.CLASSIC)!!.keys) }
            for (o in untouched) assertEquals("${s.key} reset moved ${o.key}", o.get(everything), o.get(reset))
        }
    }

    @Test
    fun sliderRangesMatchWhatFilesAreClampedTo() {
        for (s in SettingsRegistry.settings.filterIsInstance<IntSetting>()) {
            val high = AppSettings.fromJson("""{"${s.key}":100000}""")
            val low = AppSettings.fromJson("""{"${s.key}":-100000}""")
            assertEquals("${s.key} max", s.max, s.get(high))
            assertEquals("${s.key} min", s.min, s.get(low))
            assertTrue("${s.key} default ${s.get(defaults)} not on a step", (s.get(defaults) - s.min) % s.step == 0)
            assertTrue("${s.key} max not on a step", (s.max - s.min) % s.step == 0)
        }
    }

    @Test
    fun choiceEntriesListEveryEnumValue() {
        assertEquals(ThemeMode.entries.size, SettingsRegistry.themeMode.options.size)
        assertEquals(SortKey.entries.size, SettingsRegistry.sortKey.options.size)
        assertEquals(StartTab.entries.size, SettingsRegistry.startTab.options.size)
        assertEquals(Granularity.entries.size, SettingsRegistry.grouping.options.size)
        assertEquals(TileShape.entries.size, SettingsRegistry.tileShape.options.size)
        assertEquals(ViewerBackground.entries.size, SettingsRegistry.viewerBackground.options.size)
        assertEquals(HeaderStyle.entries.size, SettingsRegistry.headerStyle.options.size)
        assertEquals(BadgeStyle.entries.size, SettingsRegistry.badgeStyle.options.size)
        assertEquals(UiDensity.entries.size, SettingsRegistry.density.options.size)
        assertEquals(NavBarStyle.entries.size, SettingsRegistry.navBarStyle.options.size)
        assertEquals(NavLabels.entries.size, SettingsRegistry.navLabels.options.size)
        assertEquals(MotionPref.entries.size, SettingsRegistry.motion.options.size)
        assertEquals(AppSettings.VAULT_LOCK_CHOICES, SettingsRegistry.vaultLockAfter.options.map { it.value })
        assertEquals("Library", SettingsRegistry.startTab.label(defaults.copy(startTab = StartTab.ALBUMS)))
        for (c in SettingsRegistry.settings.filterIsInstance<ChoiceSetting<*>>()) assertTrue(c.key, c.selectedIndex(defaults) >= 0)
    }

    @Test
    fun simpleModeShowsAboutTwelveEverydaySettings() {
        val simple = SettingsRegistry.settings.filter { it.simple && SettingsRegistry.visible(it, defaults, phone) }
        assertEquals(12, simple.size)
        // Android 11 has no wallpaper colours: that one is hidden, not broken.
        assertFalse(SettingsRegistry.visible(SettingsRegistry.dynamicColor, defaults, Env(30)))
        assertTrue(Section.entries.all { s -> SettingsRegistry.sectionEntries(s, defaults, phone, advanced = true).isNotEmpty() })
    }

    @Test
    fun fieldsWhoseScreensDoNotExistYetHaveNoRow() {
        val hidden = SettingsRegistry.settings.filter { SettingsRegistry.visible(it, defaults, phone).not() }.map { it.key }.toSet()
        // Each owning area removes its key from here when it wires the field (design 10.3).
        assertEquals(
            setOf(
                "settingsAdvanced", "gridEdgeDp", "headerStyle", "headerSerif", "stickyHeaders", "sectionLead", "badgeStyle",
                "showMemoriesStrip", "fastScroller", "dragSelect", "autoGroupingOnZoom", "viewerInfoOnSwipeUp",
                "motionPhotoAutoplay", "saveRecentSearches", "peopleEnabled", "vaultLockAfterSec", "vaultBiometric",
            ),
            hidden,
        )
        assertTrue(SettingsRegistry.search("fast scroller", defaults, phone).isEmpty())
    }

    @Test
    fun neutralBackgroundsOnlyMatterWithWallpaperColours() {
        assertEquals(Availability.Enabled, SettingsRegistry.neutralSurfaces.availability(defaults, phone))
        assertTrue(SettingsRegistry.neutralSurfaces.availability(defaults.copy(dynamicColor = false), phone) is Availability.Disabled)
        assertEquals(Availability.Hidden, SettingsRegistry.neutralSurfaces.availability(defaults, Env(30)))
    }

    @Test
    fun pureBlackIsDisabledWhenTheThemeIsLight() {
        val light = defaults.copy(themeMode = ThemeMode.LIGHT)
        assertTrue(SettingsRegistry.amoled.availability(light, phone) is Availability.Disabled)
        assertEquals(Availability.Enabled, SettingsRegistry.amoled.availability(defaults, phone))
    }

    @Test
    fun searchFindsByTitleKeywordAndOptionAndIgnoresSimpleMode() {
        fun keys(q: String) = SettingsRegistry.search(q, defaults, phone).map { it.key }
        assertEquals("themeMode", keys("theme").first())
        assertTrue("amoled" in keys("OLED"))
        assertTrue("stripLocationOnShare" in keys("gps"))
        // Advanced settings are found while the screen is in Simple mode.
        assertTrue("videoMute" in keys("mute"))
        // Option names count: "magazine" finds the look picker.
        assertTrue("look" in keys("magazine"))
        // Cards are searchable too.
        assertTrue("privacy" in keys("internet"))
        assertTrue("backup" in keys("export"))
        // Every word must match; order and case do not matter.
        assertEquals(keys("columns landscape").first(), "columnsLandscape")
        assertTrue(keys("zzzz").isEmpty())
        // Word starts only: "reset" is not found inside "preset".
        assertEquals(listOf("resetAll"), keys("reset"))
        assertTrue(keys("   ").isEmpty())
        assertFalse("dynamicColor" in SettingsRegistry.search("wallpaper", defaults, Env(30)).map { it.key })
    }

    @Test
    fun changedCountsPerSection() {
        val s = defaults.copy(themeMode = ThemeMode.DARK, amoled = true, videoMute = true)
        assertEquals(2, SettingsRegistry.changedCount(Section.APPEARANCE, s))
        assertEquals(1, SettingsRegistry.changedCount(Section.VIEWER, s))
        assertEquals(0, SettingsRegistry.changedCount(Section.GRID, s))
    }

    @Test
    fun labelsReadAsWords() {
        assertEquals("4 columns", SettingsRegistry.columnsPortrait.label(defaults))
        assertEquals("2.5x", SettingsRegistry.doubleTapZoom.label(defaults))
        assertEquals("System", SettingsRegistry.themeMode.label(defaults))
        assertEquals("30 days", SettingsRegistry.trashRetention.label(defaults))
        assertEquals("None", SettingsRegistry.spacing.format(0))
        assertEquals(6, SettingsRegistry.textScale.steps)
    }
}

package com.markfoundry.gallery.settings

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsRegistryTest {
    private val defaults = AppSettings()
    private val phone = Env(sdk = 36, systemDark = true)

    private fun json(s: AppSettings): JSONObject = JSONObject(s.toJson())

    @Test
    fun everyJsonKeyHasExactlyOneRegistryEntry() {
        val registryKeys = SettingsRegistry.settings.map { it.key }
        assertEquals("duplicate keys", registryKeys.size, registryKeys.toSet().size)
        // A new AppSettings field without an entry fails here; so does an entry whose field was removed.
        assertEquals(SettingsRegistry.jsonSettingKeys(), registryKeys.toSet())
        assertEquals(
            setOf("schemaVersion", "manageMediaPrompted", "onboardingDone", "lookBase", "smartFeaturesAsked", "tourOfferDismissed", "tourSeen"),
            SettingsRegistry.internalKeys,
        )
    }

    @Test
    fun aRetiredKeyIsNeitherASettingNorWritten() {
        assertEquals(setOf("sectionLead"), SettingsRegistry.retiredKeys)
        assertTrue(SettingsRegistry.retiredKeys.none { it in SettingsRegistry.jsonSettingKeys() || it in SettingsRegistry.settings.map { s -> s.key } })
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
        assertEquals(UiStyle.entries.toList(), SettingsRegistry.uiStyle.options.map { it.value })
        assertEquals(GridDirection.entries.toList(), SettingsRegistry.gridDirection.options.map { it.value })
        assertEquals(SaveEditMode.entries.toList(), SettingsRegistry.saveEditMode.options.map { it.value })
        assertEquals("Ask every time", SettingsRegistry.saveEditMode.label(defaults))
        assertEquals("Always replace the original", SettingsRegistry.saveEditMode.label(defaults.copy(saveEditMode = SaveEditMode.REPLACE)))
        assertEquals(AppIconChoice.entries.toList(), SettingsRegistry.appIcon.options.map { it.value })
        assertEquals(listOf("Dark", "Light", "Match phone theme"), SettingsRegistry.appIcon.options.map { it.label })
        assertEquals("Dark", SettingsRegistry.appIcon.label(defaults))
        assertEquals(VideoAutoplay.entries.toList(), SettingsRegistry.videoAutoplayMode.options.map { it.value })
        assertEquals(listOf("Off", "Muted", "With sound"), SettingsRegistry.videoAutoplayMode.options.map { it.label })
        assertEquals("Muted", SettingsRegistry.videoAutoplayMode.label(defaults))
        assertEquals("Bottom to top", SettingsRegistry.gridDirection.label(defaults.copy(gridDirection = GridDirection.BOTTOM_UP)))
        assertEquals(AppSettings.VAULT_LOCK_CHOICES, SettingsRegistry.vaultLockAfter.options.map { it.value })
        assertEquals("Utilities", SettingsRegistry.startTab.label(defaults.copy(startTab = StartTab.ALBUMS)))
        for (c in SettingsRegistry.settings.filterIsInstance<ChoiceSetting<*>>()) assertTrue(c.key, c.selectedIndex(defaults) >= 0)
    }

    @Test
    fun simpleModeShowsSeventeenEverydaySettings() {
        val simple = SettingsRegistry.settings.filter { it.simple && SettingsRegistry.visible(it, defaults, phone) }
        // Design 5.38: "Simple shows about 16 settings in total across pages". The owner's scroll direction (12-24)
        // made it 17: an iPhone switcher looks for it first. The Dot style (DESIGN-DOT 2.3) made it 18, and the owner's
        // save choice (12-25, copy or replace) 19. Smart search (12-25) adds its switch and its two indexing switches,
        // all on a page of their own: 22. "Autoplay videos" replaced "Play automatically" and "Start muted" and the
        // preview strip came in: still 22. "Hide app preview in recent apps" (Privacy) makes 23. Live Text (12-25) adds its three switches: 26.
        // "App icon" (Theme and colour, 26 Dec) is the 27th, "Show backup marks" (Grid, 31 Dec, asked for by the owner) the 28th.
        assertEquals(28, simple.size)
        assertTrue(SettingsRegistry.backupMarks in simple)
        assertTrue(SettingsRegistry.videoAutoplayMode in simple)
        assertTrue(SettingsRegistry.previewStrip in simple)
        assertTrue(SettingsRegistry.gridDirection in simple)
        assertTrue(SettingsRegistry.saveEditMode in simple)
        assertTrue(SettingsRegistry.smartSearchEnabled in simple)
        // Android 11 has no wallpaper colours: that one is hidden, not broken.
        assertFalse(SettingsRegistry.visible(SettingsRegistry.dynamicColor, defaults, Env(30)))
    }

    @Test
    fun smartSearchIsFoundAndItsIndexingSwitchesWaitForIt() {
        fun keys(q: String) = SettingsRegistry.search(q, defaults, phone).map { it.key }
        assertEquals("smartSearchEnabled", keys("smart search").first())
        assertTrue("smartSearchEnabled" in keys("clip"))
        assertTrue("smartModels" in keys("model files"))
        assertTrue("smartIndex" in keys("scan now"))
        assertTrue("smartSearchCharging" in keys("charging"))
        // Off: the two indexing switches say why they are greyed out; on: usable.
        assertEquals(Availability.Disabled(SettingsRegistry.SMART_OFF), SettingsRegistry.smartSearchCharging.availability(defaults, phone))
        assertEquals(Availability.Disabled(SettingsRegistry.SMART_OFF), SettingsRegistry.smartSearchAuto.availability(defaults, phone))
        val on = defaults.copy(smartSearchEnabled = true)
        assertEquals(Availability.Enabled, SettingsRegistry.smartSearchCharging.availability(on, phone))
        assertEquals("Off", SettingsIndex.summary(Page.SMART_SEARCH, defaults, phone))
        assertEquals("On, finds photos by what is in them", SettingsIndex.summary(Page.SMART_SEARCH, on, phone))
        assertEquals(Page.SMART_SEARCH, Page.of("smartsearch"))
        assertTrue(Page.SMART_SEARCH in SettingsIndex.layout)
    }

    @Test
    fun onlyFieldsWhoseRealStateLivesElsewhereHaveNoRow() {
        val hidden = SettingsRegistry.settings.filter { SettingsRegistry.visible(it, defaults, phone).not() }.map { it.key }.toSet()
        // settingsAdvanced is the home screen's Simple / Advanced control, not a row. Trash retention has no effect
        // (Android sets it). People and the Vault keep their own state and screens for these.
        // The two switches the autoplay choice replaced stay in the file for older versions, without a row (12-25).
        assertEquals(
            setOf("settingsAdvanced", "trashRetentionDays", "peopleEnabled", "vaultLockAfterSec", "vaultBiometric", "videoAutoplay", "videoMute"),
            hidden,
        )
        assertEquals("fastScroller", SettingsRegistry.search("fast scroller", defaults, phone).first().key)
        assertTrue(SettingsRegistry.search("retention", defaults, phone).none { it.key == "trashRetentionDays" })
    }

    @Test
    fun accentNamesMatchTheThemeAndPersimmonComesFirst() {
        assertEquals(com.markfoundry.gallery.ui.theme.AccentSeeds.map { it.name }, SettingsRegistry.accentNames)
        assertEquals(AppSettings.ACCENT_COUNT, SettingsRegistry.accentNames.size)
        assertEquals((0 until AppSettings.ACCENT_COUNT).toSet(), SettingsRegistry.accentOrder.toSet())
        assertEquals(AppSettings.DEFAULT_ACCENT, SettingsRegistry.accentOrder.first())
        assertEquals("Persimmon", SettingsRegistry.accent.label(defaults))
        assertEquals(
            listOf("Persimmon", "Blue", "Verdigris", "Amber", "Rose", "Violet", "Graphite"),
            SettingsRegistry.accentOrder.map { SettingsRegistry.accentNames[it] },
        )
    }

    @Test
    fun accentsWaitWhileWallpaperColoursAreOn() {
        // Off by default: the accents are open, and turning wallpaper colours on greys them.
        assertEquals(Availability.Enabled, SettingsRegistry.accent.availability(defaults, phone))
        assertTrue(SettingsRegistry.accent.availability(defaults.copy(dynamicColor = true), phone) is Availability.Disabled)
        // Android 11 has only accents.
        assertEquals(Availability.Enabled, SettingsRegistry.accent.availability(defaults.copy(dynamicColor = true), Env(30)))
    }

    @Test
    fun groupingNeedsSortingByDateTaken() {
        assertEquals(Availability.Enabled, SettingsRegistry.grouping.availability(defaults, phone))
        val byName = SettingsRegistry.grouping.availability(defaults.copy(sortKey = SortKey.NAME), phone)
        assertEquals(Availability.Disabled("Grouping needs sorting by date taken"), byName)
    }

    @Test
    fun linkRowsShowOnlyWhenTheScreenCanOpenThem() {
        val trash = SettingsRegistry.Cards.openTrash
        assertFalse(SettingsRegistry.visible(trash, defaults, phone))
        assertTrue(SettingsRegistry.visible(trash, defaults, phone.copy(canOpenRoutes = true)))
        assertTrue(SettingsRegistry.visible(SettingsRegistry.Cards.trashFirst, defaults, phone))
    }

    @Test
    fun neutralBackgroundsOnlyMatterWithWallpaperColours() {
        assertEquals(Availability.Enabled, SettingsRegistry.neutralSurfaces.availability(defaults.copy(dynamicColor = true), phone))
        assertTrue(SettingsRegistry.neutralSurfaces.availability(defaults, phone) is Availability.Disabled)
        assertEquals(Availability.Hidden, SettingsRegistry.neutralSurfaces.availability(defaults, Env(30)))
    }

    @Test
    fun pureBlackIsDisabledWhenTheEffectiveThemeIsLight() {
        val light = defaults.copy(themeMode = ThemeMode.LIGHT)
        assertTrue(SettingsRegistry.amoled.availability(light, phone) is Availability.Disabled)
        assertEquals(Availability.Enabled, SettingsRegistry.amoled.availability(defaults, phone))
        // System theme on a phone in light mode is light too.
        assertTrue(SettingsRegistry.amoled.availability(defaults, phone.copy(systemDark = false)) is Availability.Disabled)
        assertEquals(Availability.Enabled, SettingsRegistry.amoled.availability(defaults.copy(themeMode = ThemeMode.DARK), phone.copy(systemDark = false)))
    }

    @Test
    fun searchFindsByTitleKeywordAndOptionAndIgnoresSimpleMode() {
        fun keys(q: String) = SettingsRegistry.search(q, defaults, phone).map { it.key }
        assertEquals("themeMode", keys("theme").first())
        assertTrue("amoled" in keys("OLED"))
        assertTrue("stripLocationOnShare" in keys("gps"))
        // Advanced settings are found while the screen is in Simple mode.
        assertTrue("videoAutoplayMode" in keys("mute"))
        assertTrue("videoAutoplayMode" in keys("silent"))
        assertEquals("previewStrip", keys("filmstrip").first())
        // The legacy switches are never found.
        assertTrue(keys("autoplay").none { it in SettingsRegistry.legacyKeys })
        // Option names count: "minimal" finds the look picker, and "magazine" (removed) does not.
        assertTrue("look" in keys("minimal"))
        assertTrue(keys("magazine").isEmpty())
        assertTrue(keys("lead photo").isEmpty())
        // Cards are searchable too.
        assertTrue("internetUse" in keys("internet"))
        assertTrue("internetUse" in keys("offline"))
        // Owner decision 12-25: model downloads (consent, mobile data, what is downloaded) are on the Privacy page.
        assertEquals("allowDownloads", keys("allow model downloads").first())
        assertTrue("allowDownloads" in keys("consent"))
        assertEquals("downloadOnMobile", keys("mobile data").first())
        assertTrue("downloadOnMobile" in keys("cellular"))
        assertTrue("downloadedModels" in keys("delete models"))
        assertTrue("backup" in keys("export"))
        // Owner request 12-25: the save choice is found by what people call it.
        assertEquals("saveEditMode", keys("replace original").first())
        assertTrue("saveEditMode" in keys("overwrite"))
        assertTrue("saveEditMode" in keys("exif"))
        // Someone coming from an iPhone finds the scroll direction.
        assertEquals("gridDirection", keys("scroll direction").first())
        assertTrue("gridDirection" in keys("iphone"))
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
        val s = defaults.copy(themeMode = ThemeMode.DARK, amoled = true, videoAutoplayMode = VideoAutoplay.OFF)
        assertEquals(2, SettingsRegistry.changedCount(Page.THEME, s))
        assertEquals(1, SettingsRegistry.changedCount(Page.VIEWER, s))
        assertEquals(0, SettingsRegistry.changedCount(Page.GRID, s))
    }

    @Test
    fun wallpaperColoursAreOneTapAwayAndCountAsAChangeOnlyWhileOn() {
        assertEquals(Availability.Enabled, SettingsRegistry.dynamicColor.availability(defaults, phone))
        assertEquals(0, SettingsRegistry.changedCount(Page.THEME, defaults))
        val on = SettingsIndex.change(SettingsRegistry.dynamicColor, true)(defaults)
        assertEquals(true, on.dynamicColor)
        assertEquals(1, SettingsRegistry.changedCount(Page.THEME, on))
        // "Reset to default" puts the app's own accent back.
        assertEquals(defaults, SettingsIndex.resetChange(SettingsRegistry.dynamicColor)(on))
    }

    @Test
    fun labelsReadAsWords() {
        assertEquals("4", SettingsRegistry.columnsPortrait.label(defaults))
        assertEquals("250%", SettingsRegistry.doubleTapZoom.label(defaults))
        assertEquals("System", SettingsRegistry.themeMode.label(defaults))
        assertEquals("30 days", SettingsRegistry.trashRetention.label(defaults))
        assertEquals("0", SettingsRegistry.spacing.format(0))
        assertEquals("Classic", SettingsRegistry.look.label(defaults))
        // Text size moves in steps of 5 (design 5.40): 80, 85 ... 150.
        assertEquals(13, SettingsRegistry.textScale.steps)
        assertEquals(105, SettingsRegistry.textScale.snap(103.2f))
        assertEquals(150, SettingsRegistry.textScale.snap(999f))
    }
}

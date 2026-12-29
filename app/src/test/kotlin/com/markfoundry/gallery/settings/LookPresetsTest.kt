package com.markfoundry.gallery.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LookPresetsTest {
    private val defaults = AppSettings()

    @Test
    fun aFreshInstallIsClassic() {
        assertEquals(Look.CLASSIC, LookPresets.detect(defaults))
        assertEquals(defaults, LookPresets.normalize(defaults))
        assertEquals(defaults, LookPresets.apply(defaults, Look.CLASSIC))
        assertEquals(defaults, LookPresets.patch(Look.CLASSIC)(defaults))
    }

    @Test
    fun theLooksAreClassicCompactMinimalAndDotInThatOrder() {
        assertEquals(listOf(Look.CLASSIC, Look.COMPACT, Look.MINIMAL, Look.DOT), LookPresets.all.map { it.look })
        assertEquals(listOf("Classic", "Compact", "Minimal", "Dot"), LookPresets.all.map { it.title })
        // Magazine is gone for good: no look, no preset, and the picker's search text does not name it.
        assertEquals(listOf("CLASSIC", "COMPACT", "MINIMAL", "DOT", "CUSTOM"), Look.entries.map { it.name })
        assertFalse(SettingsRegistry.look.extraSearchText.any { it.equals("Magazine", ignoreCase = true) })
    }

    @Test
    fun everyLookHasAPresetAndTheyPinTheSameKeys() {
        assertEquals(Look.entries.toSet() - Look.CUSTOM, LookPresets.all.map { it.look }.toSet())
        val keys = LookPresets.all.first().keys
        for (p in LookPresets.all) assertEquals(p.title, keys, p.keys)
        // Exactly the fields of the design's Look table (section 3), plus the style every look pins (DESIGN-DOT 1).
        assertEquals(
            setOf(
                "columnsPortrait", "columnsLandscape", "spacingDp", "tileCornerDp", "gridEdgeDp", "tileShape", "grouping",
                "headerStyle", "headerSerif", "stickyHeaders", "sectionLead", "showVideoBadge", "showFavoriteBadge",
                "badgeStyle", "density", "navBarStyle", "navLabels", "hideBarsOnScroll", "showMemoriesStrip", "uiStyle",
            ),
            keys,
        )
        // Never theme, viewer or privacy choices.
        for (k in listOf("themeMode", "amoled", "accent", "dynamicColor", "stripLocationOnShare", "haptics", "look")) assertFalse(k, k in keys)
    }

    /** The design table, column by column, read back through the patches. */
    @Test
    fun eachPresetWritesExactlyTheDesignTable() {
        fun row(look: Look) = LookPresets.patch(look)(defaults.copy(look = Look.CUSTOM)).let {
            listOf(
                it.columnsPortrait, it.columnsLandscape, it.spacingDp, it.tileCornerDp, it.gridEdgeDp, it.tileShape, it.grouping,
                it.headerStyle, it.headerSerif, it.stickyHeaders, it.sectionLead, it.showVideoBadge, it.showFavoriteBadge,
                it.badgeStyle, it.density, it.navBarStyle, it.navLabels, it.hideBarsOnScroll, it.showMemoriesStrip, it.uiStyle,
            )
        }
        assertEquals(
            listOf(4, 7, 3, 12, 4, TileShape.SQUARE, Granularity.DAY, HeaderStyle.STANDARD, false, true, false, true, true,
                BadgeStyle.PILL, UiDensity.COMFORTABLE, NavBarStyle.FLOATING, NavLabels.SELECTED, false, true, UiStyle.STANDARD),
            row(Look.CLASSIC),
        )
        assertEquals(
            listOf(5, 8, 1, 0, 0, TileShape.SQUARE, Granularity.DAY, HeaderStyle.COMPACT, false, true, false, true, true,
                BadgeStyle.PLAIN, UiDensity.COMPACT, NavBarStyle.DOCKED, NavLabels.ALWAYS, false, false, UiStyle.STANDARD),
            row(Look.COMPACT),
        )
        assertEquals(
            listOf(4, 7, 2, 2, 0, TileShape.SQUARE, Granularity.DAY, HeaderStyle.OVERLINE, false, false, false, false, false,
                BadgeStyle.PILL, UiDensity.COMFORTABLE, NavBarStyle.FLOATING, NavLabels.NEVER, true, false, UiStyle.STANDARD),
            row(Look.MINIMAL),
        )
        // DESIGN-DOT 2.4.
        assertEquals(
            listOf(4, 7, 2, 0, 0, TileShape.SQUARE, Granularity.DAY, HeaderStyle.DOT, false, true, false, true, true,
                BadgeStyle.PILL, UiDensity.COMFORTABLE, NavBarStyle.FLOATING, NavLabels.SELECTED, false, false, UiStyle.DOT),
            row(Look.DOT),
        )
    }

    @Test
    fun applySetsThePinnedValuesAndKeepsTheRest() {
        val mine = defaults.copy(themeMode = ThemeMode.DARK, amoled = true, videoMute = true)
        val compact = LookPresets.apply(mine, Look.COMPACT)
        assertEquals(Look.COMPACT, compact.look)
        assertEquals(Look.COMPACT, compact.lookBase)
        assertEquals(5, compact.columnsPortrait)
        assertEquals(0, compact.tileCornerDp)
        assertEquals(ThemeMode.DARK, compact.themeMode)
        assertEquals(true, compact.amoled)
        assertEquals(true, compact.videoMute)
        assertTrue(LookPresets.matches(compact, Look.COMPACT))
        assertFalse(LookPresets.matches(compact, Look.CLASSIC))
    }

    @Test
    fun presetValuesAreInsideEverySettingsRange() {
        for (p in LookPresets.all) {
            val applied = LookPresets.apply(defaults, p.look)
            assertEquals(p.title, applied, AppSettings.fromJson(applied.toJson()))
        }
    }

    @Test
    fun editingAPinnedValueAfterwardsReadsCustom() {
        val compact = LookPresets.apply(defaults, Look.COMPACT)
        val edited = LookPresets.normalize(compact.copy(spacingDp = 4))
        assertEquals(Look.CUSTOM, edited.look)
        assertEquals(Look.COMPACT, edited.lookBase)
        // Putting it back finds the look again.
        assertEquals(Look.COMPACT, LookPresets.normalize(edited.copy(spacingDp = 1)).look)
    }

    @Test
    fun pinchingColumnsKeepsTheLook() {
        val compact = LookPresets.apply(defaults, Look.COMPACT)
        assertEquals(Look.COMPACT, LookPresets.normalize(compact.copy(columnsPortrait = 6, columnsLandscape = 9)).look)
        assertEquals(Look.CLASSIC, LookPresets.normalize(defaults.copy(columnsPortrait = 2)).look)
    }

    @Test
    fun customizedStaysCustomEvenForAColumnChangeAndRemembersTheBase() {
        val minimal = LookPresets.apply(defaults, Look.MINIMAL)
        val custom = LookPresets.normalize(LookPresets.customized(minimal.copy(columnsPortrait = 6)))
        assertEquals(Look.CUSTOM, custom.look)
        assertEquals(Look.MINIMAL, custom.lookBase)
        // Still Custom (and still based on Minimal) after further edits.
        val more = LookPresets.normalize(custom.copy(tileCornerDp = 8))
        assertEquals(Look.CUSTOM, more.look)
        assertEquals(Look.MINIMAL, more.lookBase)
        // Custom values that equal a look exactly are that look.
        assertEquals(Look.MINIMAL, LookPresets.normalize(LookPresets.customized(minimal)).look)
        assertEquals(LookPresets.customized(defaults), LookPresets.apply(defaults, Look.CUSTOM))
    }

    @Test
    fun editingSomethingTheLookDoesNotPinKeepsTheLook() {
        val minimal = LookPresets.apply(defaults, Look.MINIMAL)
        assertEquals(Look.MINIMAL, LookPresets.normalize(minimal.copy(haptics = false, themeMode = ThemeMode.DARK)).look)
    }

    @Test
    fun customValuesThatHappenToMatchALookAreThatLook() {
        val s = defaults.copy(look = Look.CUSTOM)
        assertEquals(Look.CLASSIC, LookPresets.normalize(s).look)
    }

    @Test
    fun undoPutsBackOnlyWhatTheLookChanged() {
        val before = defaults.copy(columnsPortrait = 6, spacingDp = 5, look = Look.CUSTOM)
        val applied = LookPresets.apply(before, Look.COMPACT)
        // While the Undo is showing the user also turns on dark mode: that survives the undo.
        val meanwhile = applied.copy(themeMode = ThemeMode.DARK)
        val undone = LookPresets.undo(meanwhile, before, Look.COMPACT)
        assertEquals(6, undone.columnsPortrait)
        assertEquals(5, undone.spacingDp)
        assertEquals(before.tileCornerDp, undone.tileCornerDp)
        assertEquals(before.navBarStyle, undone.navBarStyle)
        assertEquals(ThemeMode.DARK, undone.themeMode)
        assertEquals(Look.CUSTOM, undone.look)
    }

    @Test
    fun undoToALookRestoresThatLook() {
        val classic = defaults
        val undone = LookPresets.undo(LookPresets.apply(classic, Look.COMPACT), classic, Look.COMPACT)
        assertEquals(classic, undone)
    }

    @Test
    fun resettingTheLookSettingAppliesClassic() {
        val compact = LookPresets.apply(defaults, Look.COMPACT)
        assertEquals(defaults, SettingsRegistry.look.reset(compact))
    }

    @Test
    fun valueOfReadsThePinOrFallsBack() {
        val compact = LookPresets.of(Look.COMPACT)!!
        assertEquals(5, compact.valueOf(SettingsRegistry.columnsPortrait, defaults))
        assertEquals(ThemeMode.DARK, compact.valueOf(SettingsRegistry.themeMode, defaults.copy(themeMode = ThemeMode.DARK)))
    }
}

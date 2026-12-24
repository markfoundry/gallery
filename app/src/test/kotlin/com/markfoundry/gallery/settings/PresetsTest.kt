package com.markfoundry.gallery.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PresetsTest {
    private val defaults = AppSettings()

    @Test
    fun aFreshInstallIsClassic() {
        assertEquals(Look.CLASSIC, Presets.detect(defaults))
        assertEquals(defaults, Presets.normalize(defaults))
        assertEquals(defaults, Presets.apply(defaults, Look.CLASSIC))
    }

    @Test
    fun everyLookHasAPresetAndTheyPinTheSameFewKeys() {
        assertEquals(Look.entries.toSet() - Look.CUSTOM, Presets.all.map { it.look }.toSet())
        val keys = Presets.all.first().keys
        for (p in Presets.all) assertEquals(p.title, keys, p.keys)
        // Sparse: layout only, never theme or privacy choices.
        assertTrue(keys.size <= 10)
        for (k in listOf("themeMode", "amoled", "accent", "dynamicColor", "stripLocationOnShare", "haptics", "look")) assertFalse(k, k in keys)
    }

    @Test
    fun applySetsThePinnedValuesAndKeepsTheRest() {
        val mine = defaults.copy(themeMode = ThemeMode.DARK, amoled = true, videoMute = true)
        val compact = Presets.apply(mine, Look.COMPACT)
        assertEquals(Look.COMPACT, compact.look)
        assertEquals(6, compact.columnsPortrait)
        assertEquals(0, compact.tileCornerDp)
        assertEquals(ThemeMode.DARK, compact.themeMode)
        assertEquals(true, compact.amoled)
        assertEquals(true, compact.videoMute)
        assertTrue(Presets.matches(compact, Look.COMPACT))
        assertFalse(Presets.matches(compact, Look.CLASSIC))
    }

    @Test
    fun presetValuesAreInsideEverySettingsRange() {
        for (p in Presets.all) {
            val applied = Presets.apply(defaults, p.look)
            assertEquals(p.title, applied, AppSettings.fromJson(applied.toJson()))
        }
    }

    @Test
    fun editingAPinnedValueAfterwardsReadsCustom() {
        val magazine = Presets.apply(defaults, Look.MAGAZINE)
        val edited = Presets.normalize(magazine.copy(columnsPortrait = 3))
        assertEquals(Look.CUSTOM, edited.look)
        // Putting it back finds the look again.
        assertEquals(Look.MAGAZINE, Presets.normalize(edited.copy(columnsPortrait = 2)).look)
    }

    @Test
    fun editingSomethingTheLookDoesNotPinKeepsTheLook() {
        val minimal = Presets.apply(defaults, Look.MINIMAL)
        assertEquals(Look.MINIMAL, Presets.normalize(minimal.copy(haptics = false, themeMode = ThemeMode.DARK)).look)
    }

    @Test
    fun customValuesThatHappenToMatchALookAreThatLook() {
        val s = defaults.copy(look = Look.CUSTOM)
        assertEquals(Look.CLASSIC, Presets.normalize(s).look)
    }

    @Test
    fun undoPutsBackOnlyWhatTheLookChanged() {
        val before = defaults.copy(columnsPortrait = 5, spacingDp = 3, look = Look.CUSTOM)
        val applied = Presets.apply(before, Look.COMPACT)
        // While the Undo is showing the user also turns on dark mode: that survives the undo.
        val meanwhile = applied.copy(themeMode = ThemeMode.DARK)
        val undone = Presets.undo(meanwhile, before, Look.COMPACT)
        assertEquals(5, undone.columnsPortrait)
        assertEquals(3, undone.spacingDp)
        assertEquals(before.tileCornerDp, undone.tileCornerDp)
        assertEquals(ThemeMode.DARK, undone.themeMode)
        assertEquals(Look.CUSTOM, undone.look)
    }

    @Test
    fun undoToALookRestoresThatLook() {
        val classic = defaults
        val undone = Presets.undo(Presets.apply(classic, Look.MAGAZINE), classic, Look.MAGAZINE)
        assertEquals(classic, undone)
    }

    @Test
    fun resettingTheLookSettingAppliesClassic() {
        val compact = Presets.apply(defaults, Look.COMPACT)
        assertEquals(defaults, SettingsRegistry.look.reset(compact))
    }

    @Test
    fun valueOfReadsThePinOrFallsBack() {
        val magazine = Presets.of(Look.MAGAZINE)!!
        assertEquals(TileShape.ORIGINAL, magazine.valueOf(SettingsRegistry.tileShape, defaults))
        assertEquals(ThemeMode.DARK, magazine.valueOf(SettingsRegistry.themeMode, defaults.copy(themeMode = ThemeMode.DARK)))
    }
}

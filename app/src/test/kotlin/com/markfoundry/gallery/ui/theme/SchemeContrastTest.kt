package com.markfoundry.gallery.ui.theme

import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Design section 8: every on/container pair of every accent, in light, dark and pure black, meets WCAG contrast. */
class SchemeContrastTest {
    private val modes = mapOf("light" to (false to false), "dark" to (true to false), "amoled" to (true to true))

    private fun schemes() = AccentSeeds.indices.flatMap { i ->
        modes.map { (mode, flags) -> "${AccentSeeds[i].name} $mode" to accentScheme(i, flags.first, flags.second) }
    }

    /** Text and icons that carry meaning: 4.5:1. */
    private fun textPairs(s: SchemeArgb): Map<String, Pair<Int, Int>> = buildMap {
        put("onPrimary", s.primary to s.onPrimary)
        put("onPrimaryContainer", s.primaryContainer to s.onPrimaryContainer)
        put("onSecondary", s.secondary to s.onSecondary)
        put("onSecondaryContainer", s.secondaryContainer to s.onSecondaryContainer)
        put("onTertiary", s.tertiary to s.onTertiary)
        put("onTertiaryContainer", s.tertiaryContainer to s.onTertiaryContainer)
        put("onError", s.error to s.onError)
        put("onErrorContainer", s.errorContainer to s.onErrorContainer)
        put("onBackground", s.background to s.onBackground)
        put("inverseOnSurface", s.inverseSurface to s.inverseOnSurface)
        put("inversePrimary (snackbar action)", s.inverseSurface to s.inversePrimary)
        val surfaces = mapOf(
            "surface" to s.surface, "lowest" to s.surfaceContainerLowest, "low" to s.surfaceContainerLow,
            "container" to s.surfaceContainer, "high" to s.surfaceContainerHigh, "highest" to s.surfaceContainerHighest,
        )
        for ((name, bg) in surfaces) {
            put("onSurface on $name", bg to s.onSurface)
            put("onSurfaceVariant on $name", bg to s.onSurfaceVariant)
        }
        // Text buttons and links: on screens, cards, sheets and dialogs (dialogs sit on surfaceContainerHigh).
        for (name in listOf("surface", "low", "container", "high")) {
            put("primary text on $name", surfaces.getValue(name) to s.primary)
            put("error text on $name", surfaces.getValue(name) to s.error)
        }
    }

    /** Non-text parts that must be seen (rings, field borders, the scroller thumb): 3:1. */
    private fun partPairs(s: SchemeArgb): Map<String, Pair<Int, Int>> = mapOf(
        "outline on surface" to (s.surface to s.outline),
        "outline on container" to (s.surfaceContainer to s.outline),
        "outline on low" to (s.surfaceContainerLow to s.outline),
        "primary ring on surface" to (s.surface to s.primary),
        "primary on floating bar" to (s.surfaceContainerHigh to s.primary),
    )

    @Test
    fun everyTextPairPasses() {
        val failures = schemes().flatMap { (name, s) ->
            textPairs(s).mapNotNull { (role, p) -> ColorMath.contrast(p.first, p.second).takeIf { it < 4.5 }?.let { "$name $role: %.2f".format(it) } }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun everyNonTextPartPasses() {
        val failures = schemes().flatMap { (name, s) ->
            partPairs(s).mapNotNull { (role, p) -> ColorMath.contrast(p.first, p.second).takeIf { it < 3.0 }?.let { "$name $role: %.2f".format(it) } }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun persimmonIsTheDesignsDefaultSchemeRoleForRole() {
        val light = accentScheme(5, dark = false)
        assertEquals("Persimmon", AccentSeeds[5].name)
        assertEquals(
            listOf(0xFFA83E12, 0xFFFFFFFF, 0xFFFFDBCE, 0xFF380D00, 0xFFF6DED5, 0xFF2C160D, 0xFF77574B, 0xFF1F6A63, 0xFFBCEBE4, 0xFFB3193A, 0xFFFFD9DC),
            listOf(
                light.primary, light.onPrimary, light.primaryContainer, light.onPrimaryContainer, light.secondaryContainer,
                light.onSecondaryContainer, light.secondary, light.tertiary, light.tertiaryContainer, light.error, light.errorContainer,
            ).map { it.toLong() and 0xFFFFFFFFL },
        )
        val dark = accentScheme(5, dark = true)
        assertEquals(
            listOf(0xFFFFB599, 0xFF5B1B00, 0xFF7F2B06, 0xFFFFDBCE, 0xFF5D4035, 0xFFE7BDAE, 0xFFA0CFC8, 0xFF1F4E49, 0xFFFFB0C4, 0xFF8F0A2D),
            listOf(
                dark.primary, dark.onPrimary, dark.primaryContainer, dark.onPrimaryContainer, dark.secondaryContainer,
                dark.secondary, dark.tertiary, dark.tertiaryContainer, dark.error, dark.errorContainer,
            ).map { it.toLong() and 0xFFFFFFFFL },
        )
        assertEquals(Neutrals.Light.surface, light.surface)
        assertEquals(0xFFFCFAF8.toInt(), light.surface)
        assertEquals(0xFF141312.toInt(), dark.surface)
    }

    @Test
    fun everyAccentUsesTheDesignPrimaryAndTheSharedNeutrals() {
        for ((i, seed) in AccentSeeds.withIndex()) {
            assertEquals(seed.name, seed.lightPrimary, accentScheme(i, dark = false).primary)
            assertEquals(seed.name, seed.darkPrimary, accentScheme(i, dark = true).primary)
            assertEquals(seed.name, Neutrals.Light.surfaceContainer, accentScheme(i, dark = false).surfaceContainer)
            assertEquals(seed.name, Neutrals.Amoled.surfaceContainerHigh, accentScheme(i, dark = true, amoled = true).surfaceContainerHigh)
        }
        assertEquals(listOf("Blue", "Verdigris", "Amber", "Rose", "Violet", "Persimmon", "Graphite"), AccentSeeds.map { it.name })
    }

    @Test
    fun tertiaryIsVerdigrisExceptForTheVerdigrisAccent() {
        val verdigris = accentScheme(0, dark = false).tertiary
        for (i in AccentSeeds.indices) {
            val t = accentScheme(i, dark = false).tertiary
            if (AccentSeeds[i].name == "Verdigris") assertEquals(accentScheme(5, dark = false).primary, t) else assertEquals(verdigris, t)
        }
    }

    @Test
    fun amoledIsTheDesignRamp() {
        val n = Neutrals.Amoled
        val black = 0xFF000000.toInt()
        assertEquals(listOf(black, black, black, black), listOf(n.background, n.surface, n.surfaceDim, n.surfaceContainerLowest))
        val ramp = listOf(n.surfaceContainerLow, n.surfaceContainer, n.surfaceContainerHigh, n.surfaceContainerHighest)
        assertEquals(listOf(0xFF0E0E0D, 0xFF141312, 0xFF1C1B1A, 0xFF262524).map { it.toInt() }, ramp)
        assertTrue(ramp.zipWithNext().all { (a, b) -> ColorMath.luminance(b) > ColorMath.luminance(a) })
        assertEquals(0xFF3A3836.toInt(), n.outlineVariant)
    }

    @Test
    fun neutralSurfacesReplaceOnlySurfaceRolesOfAWallpaperScheme() {
        val tinted = lightColorScheme(primary = Color(0xFF6750A4), surface = Color(0xFFFEF7FF), surfaceContainer = Color(0xFFF3EDF7))
        val neutral = tinted.withNeutrals(Neutrals.Light)
        assertEquals(tinted.primary, neutral.primary)
        assertEquals(tinted.secondaryContainer, neutral.secondaryContainer)
        assertEquals(Neutrals.Light.surface, neutral.surface.toArgb())
        assertEquals(Neutrals.Light.surfaceContainer, neutral.surfaceContainer.toArgb())
        assertEquals(Neutrals.Light.onSurfaceVariant, neutral.onSurfaceVariant.toArgb())
        assertEquals(Neutrals.Light.inverseSurface, neutral.inverseSurface.toArgb())
    }

    @Test
    fun theThemePicksItsSource() {
        val wallpaper = lightColorScheme(primary = Color(0xFF6750A4), surface = Color(0xFFFEF7FF))
        // No wallpaper: the accent's static scheme.
        assertEquals(Color(accentScheme(2, dark = false).primary), galleryColorScheme(2, false, false, null, true).primary)
        // Wallpaper with neutral surfaces: wallpaper accent, neutral background.
        val neutral = galleryColorScheme(2, false, false, wallpaper, neutralSurfaces = true)
        assertEquals(wallpaper.primary, neutral.primary)
        assertEquals(Neutrals.Light.surface, neutral.surface.toArgb())
        // Wallpaper without them: the wallpaper as it is, or blackened for AMOLED.
        assertEquals(wallpaper.surface, galleryColorScheme(2, false, false, wallpaper, neutralSurfaces = false).surface)
        val black = galleryColorScheme(2, true, true, wallpaper, neutralSurfaces = false)
        assertEquals(Color.Black, black.background)
        assertNotEquals(Color.Black, black.surfaceContainer)
        // AMOLED with neutral surfaces uses the design ramp.
        assertEquals(Neutrals.Amoled.surfaceContainer, galleryColorScheme(2, true, true, wallpaper, true).surfaceContainer.toArgb())
    }

    @Test
    fun deletePermanentlyIsReadableOnTheViewersCharcoalPill() {
        // core-7: the pill is white 14% over black (0x242424) in every theme; the light scheme's error is dim on it.
        val pill = 0xFF242424.toInt()
        assertTrue(ColorMath.contrast(pill, ErrorOnBlack) >= 4.5)
        assertTrue(ColorMath.contrast(pill, accentScheme(5, dark = false).error) < 3.0)
        assertEquals(accentScheme(5, dark = true).error, ErrorOnBlack)
    }
}

package com.markfoundry.gallery.ui.theme

import com.markfoundry.gallery.settings.AppSettings
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletteTest {
    private val black = 0xFF000000.toInt()
    private val white = 0xFFFFFFFF.toInt()

    @Test
    fun contrastMatchesWcagReferencePoints() {
        assertEquals(21.0, ColorMath.contrast(black, white), 0.01)
        assertEquals(1.0, ColorMath.contrast(white, white), 0.0001)
        // #777777 on white is the classic 4.48:1 just-fails example.
        assertEquals(4.48, ColorMath.contrast(0xFF777777.toInt(), white), 0.01)
    }

    @Test
    fun toneIsLightnessWhateverTheHue() {
        for (hue in listOf(0.0, 90.0, 180.0, 270.0)) {
            for (t in listOf(10, 40, 80, 95)) {
                val l = ColorMath.toLch(ColorMath.tone(hue, 60.0, t.toDouble())).l
                assertTrue("hue $hue tone $t gave $l", abs(l - t) < 1.0)
            }
        }
    }

    @Test
    fun outOfGamutColoursLoseChromaNotLightness() {
        // Chroma 150 cannot exist in sRGB; the result keeps the tone and is a valid opaque colour.
        val c = ColorMath.tone(250.0, 150.0, 50.0)
        assertEquals(0xFF, c ushr 24)
        assertEquals(50.0, ColorMath.toLch(c).l, 1.0)
        assertEquals(0.0, ColorMath.toLch(ColorMath.tone(0.0, 0.0, 0.0)).l, 0.5)
        assertEquals(100.0, ColorMath.toLch(ColorMath.tone(0.0, 0.0, 100.0)).l, 0.5)
    }

    @Test
    fun everyAccentGivesReadableSchemesInLightDarkAndAmoled() {
        for ((i, seed) in AccentSeeds.withIndex()) {
            for ((dark, amoled) in listOf(false to false, true to false, true to true)) {
                val s = accentScheme(i, dark, amoled)
                val pairs = mapOf(
                    "primary" to (s.primary to s.onPrimary),
                    "primaryContainer" to (s.primaryContainer to s.onPrimaryContainer),
                    "secondary" to (s.secondary to s.onSecondary),
                    "secondaryContainer" to (s.secondaryContainer to s.onSecondaryContainer),
                    "tertiary" to (s.tertiary to s.onTertiary),
                    "tertiaryContainer" to (s.tertiaryContainer to s.onTertiaryContainer),
                    "surface" to (s.surface to s.onSurface),
                    "background" to (s.background to s.onBackground),
                    "surfaceContainerHighest/variant text" to (s.surfaceContainerHighest to s.onSurfaceVariant),
                    "inverse" to (s.inverseSurface to s.inverseOnSurface),
                    "primary on surface" to (s.surface to s.primary),
                )
                for ((role, pair) in pairs) {
                    val ratio = ColorMath.contrast(pair.first, pair.second)
                    assertTrue("${seed.name} dark=$dark amoled=$amoled $role: $ratio", ratio >= 4.5)
                }
            }
        }
    }

    @Test
    fun schemeKeepsTheAccentHueAndTurnsTertiary() {
        val index = AccentSeeds.indexOfFirst { it.name == "Verdigris" }
        val hue = ColorMath.toLch(AccentSeeds[index].argb).h
        val s = accentScheme(index, dark = false)
        assertTrue(hueDistance(ColorMath.toLch(s.primary).h, hue) < 8)
        assertTrue(hueDistance(ColorMath.toLch(s.tertiary).h, hue) > 40)
        // Secondary is the same family but calmer than primary.
        assertTrue(ColorMath.toLch(s.secondary).c < ColorMath.toLch(s.primary).c)
    }

    @Test
    fun amoledIsPureBlackWithContainersStillVisible() {
        val s = accentScheme(0, dark = true, amoled = true)
        assertEquals(black, s.background)
        assertEquals(black, s.surface)
        assertEquals(black, s.surfaceContainerLowest)
        assertTrue(ColorMath.luminance(s.surfaceContainer) > ColorMath.luminance(black))
        assertTrue(ColorMath.luminance(s.surfaceContainerHigh) > ColorMath.luminance(s.surfaceContainer))
    }

    @Test
    fun accentListMatchesWhatSettingsAccept() {
        assertEquals(AppSettings.ACCENT_COUNT, AccentSeeds.size)
        // The first five keep their old meaning: saved settings store the index.
        assertEquals(listOf("Blue", "Verdigris", "Amber", "Rose", "Violet"), AccentSeeds.take(5).map { it.name })
        assertEquals(AccentSeeds.size, AccentSeeds.map { it.argb }.toSet().size)
    }

    private fun hueDistance(a: Double, b: Double): Double {
        val d = abs(a - b) % 360
        return if (d > 180) 360 - d else d
    }
}

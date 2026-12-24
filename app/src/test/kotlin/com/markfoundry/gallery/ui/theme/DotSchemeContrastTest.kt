package com.markfoundry.gallery.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** DESIGN-DOT 3.1: every pair of the Dot scheme, dark and light, meets WCAG contrast (4.5:1 text, 3:1 parts). */
class DotSchemeContrastTest {
    private val schemes = mapOf("dark" to DotPalette.Dark, "light" to DotPalette.Light)

    private fun c(a: Int, b: Int) = ColorMath.contrast(a, b)

    private fun surfaces(s: SchemeArgb) = mapOf(
        "surface" to s.surface, "lowest" to s.surfaceContainerLowest, "low" to s.surfaceContainerLow,
        "container" to s.surfaceContainer, "high" to s.surfaceContainerHigh, "highest" to s.surfaceContainerHighest,
    )

    /** The same text pairs the accent schemes must pass (SchemeContrastTest), applied to Dot. */
    private fun textPairs(s: SchemeArgb): Map<String, Pair<Int, Int>> = buildMap {
        put("onPrimary", s.primary to s.onPrimary)
        put("onPrimaryContainer (selection toolbar)", s.primaryContainer to s.onPrimaryContainer)
        put("onSecondary", s.secondary to s.onSecondary)
        put("onSecondaryContainer (selected tab, chip)", s.secondaryContainer to s.onSecondaryContainer)
        put("onTertiary", s.tertiary to s.onTertiary)
        put("onTertiaryContainer", s.tertiaryContainer to s.onTertiaryContainer)
        put("onError (signal)", s.error to s.onError)
        put("onErrorContainer (days left, uninstall)", s.errorContainer to s.onErrorContainer)
        put("onBackground", s.background to s.onBackground)
        put("inverseOnSurface (snackbar)", s.inverseSurface to s.inverseOnSurface)
        put("inversePrimary (snackbar action)", s.inverseSurface to s.inversePrimary)
        for ((name, bg) in surfaces(s)) {
            put("onSurface on $name", bg to s.onSurface)
            put("onSurfaceVariant on $name", bg to s.onSurfaceVariant)
        }
        for (name in listOf("surface", "low", "container", "high")) {
            put("primary text on $name", surfaces(s).getValue(name) to s.primary)
            put("signal text on $name", surfaces(s).getValue(name) to s.error)
        }
    }

    /** Dotted dividers, dotted rings, input borders and the scroller thumb must be seen. outlineVariant is decoration. */
    private fun partPairs(s: SchemeArgb): Map<String, Pair<Int, Int>> = buildMap {
        for ((name, bg) in surfaces(s)) if (name != "highest") put("outline on $name", bg to s.outline)
        put("primary ring on surface", s.surface to s.primary)
        put("thumb on surface", s.surface to s.primary)
        put("signal dot on surface", s.surface to s.error)
    }

    @Test
    fun everyTextPairPasses() {
        val failures = schemes.flatMap { (mode, s) ->
            textPairs(s).mapNotNull { (role, p) -> c(p.first, p.second).takeIf { it < 4.5 }?.let { "$mode $role: %.2f".format(it) } }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun everyNonTextPartPasses() {
        val failures = schemes.flatMap { (mode, s) ->
            partPairs(s).mapNotNull { (role, p) -> c(p.first, p.second).takeIf { it < 3.0 }?.let { "$mode $role: %.2f".format(it) } }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** The numbers in DESIGN-DOT 3.1's table, to one decimal. */
    @Test
    fun theSignalRedAndTheGreysHaveTheDesignsContrast() {
        fun r(v: Double) = Math.round(v * 10) / 10.0
        val d = DotPalette.Dark
        val l = DotPalette.Light
        assertEquals(6.1, r(c(0xFF000000.toInt(), DotPalette.SIGNAL_DARK)), 0.0)
        assertEquals(5.8, r(c(0xFFFFFFFF.toInt(), DotPalette.SIGNAL_LIGHT)), 0.05)
        assertEquals(6.1, r(c(d.error, d.onError)), 0.0)
        assertEquals(5.8, r(c(l.error, l.onError)), 0.05)
        assertEquals(21.0, r(c(d.surface, d.onSurface)), 0.0)
        assertEquals(21.0, r(c(l.surface, l.onSurface)), 0.0)
        assertEquals(8.3, r(c(d.surface, d.onSurfaceVariant)), 0.05)
        assertEquals(6.9, r(c(d.surfaceContainerHigh, d.onSurfaceVariant)), 0.05)
        assertEquals(6.7, r(c(l.surface, l.onSurfaceVariant)), 0.05)
        assertEquals(5.5, r(c(l.surfaceContainerHigh, l.onSurfaceVariant)), 0.05)
        assertEquals(4.1, r(c(d.surface, d.outline)), 0.05)
        assertEquals(4.5, r(c(l.surface, l.outline)), 0.05)
        assertEquals(1.9, r(c(d.surface, d.outlineVariant)), 0.05)
    }

    @Test
    fun darkIsPureBlackSelectionIsInversionAndTheRedIsOurOwn() {
        val d = DotPalette.Dark
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        assertEquals(listOf(black, black, black, black), listOf(d.background, d.surface, d.surfaceDim, d.surfaceContainerLowest))
        assertEquals(listOf(white, white, white), listOf(d.primaryContainer, d.secondaryContainer, d.inverseSurface))
        val l = DotPalette.Light
        assertEquals(listOf(black, black, black), listOf(l.primaryContainer, l.secondaryContainer, l.inverseSurface))
        // Containers stay visible on the ramp.
        val ramp = listOf(d.surfaceContainerLow, d.surfaceContainer, d.surfaceContainerHigh, d.surfaceContainerHighest)
        assertTrue(ramp.zipWithNext().all { (a, b) -> ColorMath.luminance(b) > ColorMath.luminance(a) })
        // Not the phone maker's red.
        val theirs = 0xFFD71921.toInt()
        for (s in schemes.values) for (v in listOf(s.error, s.errorContainer, s.primary, s.tertiary)) assertFalse(v == theirs)
        assertEquals(DotPalette.Dark, dotScheme(dark = true))
        assertEquals(DotPalette.Light, dotScheme(dark = false))
    }
}

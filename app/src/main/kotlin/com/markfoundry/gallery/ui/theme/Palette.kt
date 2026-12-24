package com.markfoundry.gallery.ui.theme

import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** An accent the user can pick when wallpaper colours are off. The index in [AccentSeeds] is what settings store. */
data class AccentSeed(val name: String, val argb: Int)

/**
 * Order matters: settings store the index (design 2.2). Only append. Schema 3 replaced the v2 list's last three
 * (Forest, Coral, Graphite); [com.markfoundry.gallery.settings.SettingsMigration] moves old indices.
 */
val AccentSeeds = listOf(
    AccentSeed("Blue", 0xFF5B8DEF.toInt()),
    AccentSeed("Verdigris", 0xFF177C74.toInt()),
    AccentSeed("Amber", 0xFFD9822B.toInt()),
    AccentSeed("Rose", 0xFFC2456B.toInt()),
    AccentSeed("Violet", 0xFF7A5BD6.toInt()),
    AccentSeed("Persimmon", 0xFFCC4A1E.toInt()),
    AccentSeed("Graphite", 0xFF5F5B58.toInt()),
)

/**
 * Colour maths on ARGB ints (no Android classes, so it runs in JVM tests). A "tone" is CIELAB lightness L*
 * (0 black, 100 white), the same measure Material uses, so a pair of tones gives a known contrast whatever the hue.
 */
object ColorMath {
    private const val XN = 95.047
    private const val YN = 100.0
    private const val ZN = 108.883
    private const val E = 216.0 / 24389.0
    private const val K = 24389.0 / 27.0

    data class Lch(val l: Double, val c: Double, val h: Double)

    private fun channel(argb: Int, shift: Int) = (argb shr shift) and 0xFF

    private fun linear(c: Int): Double {
        val v = c / 255.0
        return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun gamma(v: Double): Int {
        val c = if (v <= 0.0031308) v * 12.92 else 1.055 * v.pow(1 / 2.4) - 0.055
        return (c * 255).roundToInt().coerceIn(0, 255)
    }

    /** WCAG relative luminance, 0 to 1. */
    fun luminance(argb: Int): Double =
        0.2126 * linear(channel(argb, 16)) + 0.7152 * linear(channel(argb, 8)) + 0.0722 * linear(channel(argb, 0))

    /** WCAG contrast ratio, 1 to 21. */
    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    fun toLch(argb: Int): Lch {
        val r = linear(channel(argb, 16))
        val g = linear(channel(argb, 8))
        val b = linear(channel(argb, 0))
        val x = (0.4124564 * r + 0.3575761 * g + 0.1804375 * b) * 100
        val y = (0.2126729 * r + 0.7151522 * g + 0.0721750 * b) * 100
        val z = (0.0193339 * r + 0.1191920 * g + 0.9503041 * b) * 100
        fun f(t: Double) = if (t > E) cbrt(t) else (K * t + 16) / 116
        val fx = f(x / XN)
        val fy = f(y / YN)
        val fz = f(z / ZN)
        val l = 116 * fy - 16
        val a = 500 * (fx - fy)
        val bb = 200 * (fy - fz)
        val h = (Math.toDegrees(atan2(bb, a)) + 360) % 360
        return Lch(l, hypot(a, bb), h)
    }

    /** The colour at this lightness, hue and chroma, or null when sRGB cannot show it. */
    private fun fromLch(l: Double, c: Double, h: Double): Int? {
        val rad = Math.toRadians(h)
        val a = c * cos(rad)
        val b = c * sin(rad)
        val fy = (l + 16) / 116
        val fx = fy + a / 500
        val fz = fy - b / 200
        fun inv(t: Double): Double {
            val t3 = t * t * t
            return if (t3 > E) t3 else (116 * t - 16) / K
        }
        val x = inv(fx) * XN / 100
        val y = (if (l > K * E) fy * fy * fy else l / K) * YN / 100
        val z = inv(fz) * ZN / 100
        val r = 3.2404542 * x - 1.5371385 * y - 0.4985314 * z
        val g = -0.9692660 * x + 1.8760108 * y + 0.0415560 * z
        val bl = 0.0556434 * x - 0.2040259 * y + 1.0572252 * z
        val eps = 1e-4
        if (r < -eps || r > 1 + eps || g < -eps || g > 1 + eps || bl < -eps || bl > 1 + eps) return null
        return (0xFF shl 24) or (gamma(r.coerceIn(0.0, 1.0)) shl 16) or (gamma(g.coerceIn(0.0, 1.0)) shl 8) or gamma(bl.coerceIn(0.0, 1.0))
    }

    /** The most colourful sRGB colour at exactly this tone and hue, using at most [chroma]. */
    fun tone(hue: Double, chroma: Double, tone: Double): Int {
        val l = tone.coerceIn(0.0, 100.0)
        fromLch(l, chroma, hue)?.let { return it }
        var lo = 0.0
        var hi = chroma
        repeat(24) {
            val mid = (lo + hi) / 2
            if (fromLch(l, mid, hue) != null) lo = mid else hi = mid
        }
        return fromLch(l, lo, hue) ?: fromLch(l, 0.0, hue)!!
    }
}

/** One hue at every tone. */
class TonalPalette(private val hue: Double, private val chroma: Double) {
    private val cache = HashMap<Int, Int>()
    fun tone(t: Int): Int = cache.getOrPut(t) { ColorMath.tone(hue, chroma, t.toDouble()) }
}

/** Every role of a Material colour scheme as ARGB, derived from one accent. */
data class SchemeArgb(
    val primary: Int, val onPrimary: Int, val primaryContainer: Int, val onPrimaryContainer: Int, val inversePrimary: Int,
    val secondary: Int, val onSecondary: Int, val secondaryContainer: Int, val onSecondaryContainer: Int,
    val tertiary: Int, val onTertiary: Int, val tertiaryContainer: Int, val onTertiaryContainer: Int,
    val background: Int, val onBackground: Int, val surface: Int, val onSurface: Int,
    val surfaceVariant: Int, val onSurfaceVariant: Int, val inverseSurface: Int, val inverseOnSurface: Int,
    val outline: Int, val outlineVariant: Int,
    val surfaceDim: Int, val surfaceBright: Int,
    val surfaceContainerLowest: Int, val surfaceContainerLow: Int, val surfaceContainer: Int,
    val surfaceContainerHigh: Int, val surfaceContainerHighest: Int,
)

/**
 * Material's "tonal spot" recipe on CIELAB: primary keeps the accent's hue and most of its colour, secondary is the
 * same hue muted, tertiary is turned 60 degrees for contrast, and the neutrals carry a hint of the hue so greys
 * feel related. [amoled] makes the dark background pure black and keeps containers just above it.
 */
fun schemeFromAccent(seed: Int, dark: Boolean, amoled: Boolean = false): SchemeArgb {
    val lch = ColorMath.toLch(seed)
    val c = lch.c.coerceAtMost(90.0)
    val p = TonalPalette(lch.h, c)
    val s = TonalPalette(lch.h, (c * 0.35).coerceIn(4.0, 22.0))
    val t = TonalPalette((lch.h + 60) % 360, (c * 0.6).coerceIn(10.0, 40.0))
    val n = TonalPalette(lch.h, (c * 0.08).coerceAtMost(5.0))
    val nv = TonalPalette(lch.h, (c * 0.14).coerceAtMost(9.0))
    return if (!dark) {
        SchemeArgb(
            primary = p.tone(40), onPrimary = p.tone(100), primaryContainer = p.tone(90), onPrimaryContainer = p.tone(10),
            inversePrimary = p.tone(80),
            secondary = s.tone(40), onSecondary = s.tone(100), secondaryContainer = s.tone(90), onSecondaryContainer = s.tone(10),
            tertiary = t.tone(40), onTertiary = t.tone(100), tertiaryContainer = t.tone(90), onTertiaryContainer = t.tone(10),
            background = n.tone(98), onBackground = n.tone(10), surface = n.tone(98), onSurface = n.tone(10),
            surfaceVariant = nv.tone(90), onSurfaceVariant = nv.tone(30), inverseSurface = n.tone(20), inverseOnSurface = n.tone(95),
            outline = nv.tone(50), outlineVariant = nv.tone(80),
            surfaceDim = n.tone(87), surfaceBright = n.tone(98),
            surfaceContainerLowest = n.tone(100), surfaceContainerLow = n.tone(96), surfaceContainer = n.tone(94),
            surfaceContainerHigh = n.tone(92), surfaceContainerHighest = n.tone(90),
        )
    } else {
        val black = 0xFF000000.toInt()
        SchemeArgb(
            primary = p.tone(80), onPrimary = p.tone(20), primaryContainer = p.tone(30), onPrimaryContainer = p.tone(90),
            inversePrimary = p.tone(40),
            secondary = s.tone(80), onSecondary = s.tone(20), secondaryContainer = s.tone(30), onSecondaryContainer = s.tone(90),
            tertiary = t.tone(80), onTertiary = t.tone(20), tertiaryContainer = t.tone(30), onTertiaryContainer = t.tone(90),
            background = if (amoled) black else n.tone(6), onBackground = n.tone(90),
            surface = if (amoled) black else n.tone(6), onSurface = n.tone(90),
            surfaceVariant = nv.tone(30), onSurfaceVariant = nv.tone(80), inverseSurface = n.tone(90), inverseOnSurface = n.tone(20),
            outline = nv.tone(60), outlineVariant = nv.tone(30),
            surfaceDim = if (amoled) black else n.tone(6), surfaceBright = n.tone(if (amoled) 20 else 24),
            surfaceContainerLowest = if (amoled) black else n.tone(4),
            surfaceContainerLow = n.tone(if (amoled) 4 else 10),
            surfaceContainer = n.tone(if (amoled) 8 else 12),
            surfaceContainerHigh = n.tone(if (amoled) 12 else 17),
            surfaceContainerHighest = n.tone(if (amoled) 17 else 22),
        )
    }
}

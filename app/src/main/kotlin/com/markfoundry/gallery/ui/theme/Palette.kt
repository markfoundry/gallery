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

/**
 * An accent the user can pick when wallpaper colours are off. The index in [AccentSeeds] is what settings store.
 * [lightPrimary] and [darkPrimary] are the design's values (2.2); the other accent roles come from the seed's hue.
 */
data class AccentSeed(val name: String, val argb: Int, val lightPrimary: Int, val darkPrimary: Int)

/**
 * Order matters: settings store the index (design 2.2). Only append. Schema 3 replaced the v2 list's last three
 * (Forest, Coral, Graphite); [com.markfoundry.gallery.settings.SettingsMigration] moves old indices.
 */
val AccentSeeds = listOf(
    AccentSeed("Blue", 0xFF5B8DEF.toInt(), 0xFF2F5FC4.toInt(), 0xFFB0C6FF.toInt()),
    AccentSeed("Verdigris", 0xFF177C74.toInt(), 0xFF136B64.toInt(), 0xFF84D5CB.toInt()),
    AccentSeed("Amber", 0xFFD9822B.toInt(), 0xFF8F4F00.toInt(), 0xFFFFB877.toInt()),
    AccentSeed("Rose", 0xFFC2456B.toInt(), 0xFFA3305A.toInt(), 0xFFFFB1C5.toInt()),
    AccentSeed("Violet", 0xFF7A5BD6.toInt(), 0xFF6146BE.toInt(), 0xFFCBBEFF.toInt()),
    AccentSeed("Persimmon", 0xFFCC4A1E.toInt(), 0xFFA83E12.toInt(), 0xFFFFB599.toInt()),
    AccentSeed("Graphite", 0xFF5F5B58.toInt(), 0xFF4C4744.toInt(), 0xFFD0C8C4.toInt()),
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

/** Every role of a Material colour scheme as ARGB (fixed roles are derived when converting, see [toColorScheme]). */
data class SchemeArgb(
    val primary: Int, val onPrimary: Int, val primaryContainer: Int, val onPrimaryContainer: Int, val inversePrimary: Int,
    val secondary: Int, val onSecondary: Int, val secondaryContainer: Int, val onSecondaryContainer: Int,
    val tertiary: Int, val onTertiary: Int, val tertiaryContainer: Int, val onTertiaryContainer: Int,
    val error: Int, val onError: Int, val errorContainer: Int, val onErrorContainer: Int,
    val background: Int, val onBackground: Int, val surface: Int, val onSurface: Int,
    val surfaceVariant: Int, val onSurfaceVariant: Int, val inverseSurface: Int, val inverseOnSurface: Int,
    val outline: Int, val outlineVariant: Int,
    val surfaceDim: Int, val surfaceBright: Int,
    val surfaceContainerLowest: Int, val surfaceContainerLow: Int, val surfaceContainer: Int,
    val surfaceContainerHigh: Int, val surfaceContainerHighest: Int,
)

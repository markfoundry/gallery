package com.markfoundry.gallery.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/** The surface and text roles that never take the accent (design 2.1 and 2.3): photos carry the colour. */
data class Neutrals(
    val background: Int, val onBackground: Int, val surface: Int, val onSurface: Int,
    val surfaceVariant: Int, val onSurfaceVariant: Int, val surfaceDim: Int, val surfaceBright: Int,
    val surfaceContainerLowest: Int, val surfaceContainerLow: Int, val surfaceContainer: Int,
    val surfaceContainerHigh: Int, val surfaceContainerHighest: Int,
    val outline: Int, val outlineVariant: Int, val inverseSurface: Int, val inverseOnSurface: Int,
) {
    companion object {
        val Light = Neutrals(
            background = 0xFFFCFAF8.toInt(), onBackground = 0xFF1D1B1A.toInt(),
            surface = 0xFFFCFAF8.toInt(), onSurface = 0xFF1D1B1A.toInt(),
            surfaceVariant = 0xFFE4E1DE.toInt(), onSurfaceVariant = 0xFF4C4744.toInt(),
            surfaceDim = 0xFFDDD9D6.toInt(), surfaceBright = 0xFFFCFAF8.toInt(),
            surfaceContainerLowest = 0xFFFFFFFF.toInt(), surfaceContainerLow = 0xFFF6F3F1.toInt(),
            surfaceContainer = 0xFFF0EDEA.toInt(), surfaceContainerHigh = 0xFFEAE7E4.toInt(),
            surfaceContainerHighest = 0xFFE4E1DE.toInt(),
            outline = 0xFF7E7773.toInt(), outlineVariant = 0xFFD0C8C4.toInt(),
            inverseSurface = 0xFF32302E.toInt(), inverseOnSurface = 0xFFF4F0ED.toInt(),
        )
        val Dark = Neutrals(
            background = 0xFF141312.toInt(), onBackground = 0xFFE7E2DF.toInt(),
            surface = 0xFF141312.toInt(), onSurface = 0xFFE7E2DF.toInt(),
            surfaceVariant = 0xFF363432.toInt(), onSurfaceVariant = 0xFFD0C8C4.toInt(),
            surfaceDim = 0xFF141312.toInt(), surfaceBright = 0xFF3A3836.toInt(),
            surfaceContainerLowest = 0xFF0F0E0D.toInt(), surfaceContainerLow = 0xFF1C1B1A.toInt(),
            surfaceContainer = 0xFF20201E.toInt(), surfaceContainerHigh = 0xFF2B2A28.toInt(),
            surfaceContainerHighest = 0xFF363432.toInt(),
            outline = 0xFF99918D.toInt(), outlineVariant = 0xFF4C4744.toInt(),
            inverseSurface = 0xFFE7E2DF.toInt(), inverseOnSurface = 0xFF32302E.toInt(),
        )

        /** Pure black behind everything; containers on a ramp that keeps cards visible (design 2.3). */
        val Amoled = Dark.copy(
            background = BLACK, surface = BLACK, surfaceDim = BLACK, surfaceContainerLowest = BLACK,
            surfaceContainerLow = 0xFF0E0E0D.toInt(), surfaceContainer = 0xFF141312.toInt(),
            surfaceContainerHigh = 0xFF1C1B1A.toInt(), surfaceContainerHighest = 0xFF262524.toInt(),
            surfaceVariant = 0xFF262524.toInt(), surfaceBright = 0xFF2B2A28.toInt(), outlineVariant = 0xFF3A3836.toInt(),
        )

        fun of(dark: Boolean, amoled: Boolean): Neutrals = when {
            !dark -> Light
            amoled -> Amoled
            else -> Dark
        }
    }
}

private const val BLACK = 0xFF000000.toInt()
private const val WHITE = 0xFFFFFFFF.toInt()

/** primary, onPrimary, primaryContainer, onPrimaryContainer. */
private data class Quad(val main: Int, val onMain: Int, val container: Int, val onContainer: Int)

/** Persimmon, exactly as the design's default scheme (2.1). Also the tertiary of the Verdigris accent. */
private val PersimmonLight = Quad(0xFFA83E12.toInt(), WHITE, 0xFFFFDBCE.toInt(), 0xFF380D00.toInt())
private val PersimmonDark = Quad(0xFFFFB599.toInt(), 0xFF5B1B00.toInt(), 0xFF7F2B06.toInt(), 0xFFFFDBCE.toInt())
private val PersimmonSecondaryLight = Quad(0xFF77574B.toInt(), WHITE, 0xFFF6DED5.toInt(), 0xFF2C160D.toInt())
private val PersimmonSecondaryDark = Quad(0xFFE7BDAE.toInt(), 0xFF442A20.toInt(), 0xFF5D4035.toInt(), 0xFFFFDBCE.toInt())

/** Verdigris (the org mark): the "phone is working for you" colour of every accent but Verdigris. */
private val VerdigrisLight = Quad(0xFF1F6A63.toInt(), WHITE, 0xFFBCEBE4.toInt(), 0xFF00201D.toInt())
private val VerdigrisDark = Quad(0xFFA0CFC8.toInt(), 0xFF003732.toInt(), 0xFF1F4E49.toInt(), 0xFFBCEBE4.toInt())

private val ErrorLight = Quad(0xFFB3193A.toInt(), WHITE, 0xFFFFD9DC.toInt(), 0xFF40000F.toInt())
private val ErrorDark = Quad(0xFFFFB0C4.toInt(), 0xFF5F1126.toInt(), 0xFF8F0A2D.toInt(), 0xFFFFD9DC.toInt())

/** The error red for an icon on the always-dark viewer pill: the dark scheme's, in every theme (the light scheme's is dim on it). */
val ErrorOnBlack: Int = ErrorDark.main

private const val PERSIMMON = 5
private const val VERDIGRIS = 1

/**
 * The static scheme for accent [index] (design 2.2): neutrals from 2.1 (or the AMOLED ramp), primary from the
 * design's table, containers at tone 90 / 30 of the seed's hue, secondary the same hue at a third of the chroma,
 * tertiary Verdigris (Persimmon for the Verdigris accent). Persimmon itself is the design's table, role for role.
 */
fun accentScheme(index: Int, dark: Boolean, amoled: Boolean = false): SchemeArgb {
    val i = index.coerceIn(0, AccentSeeds.lastIndex)
    val seed = AccentSeeds[i]
    val (primary, secondary) = if (i == PERSIMMON) {
        if (dark) PersimmonDark to PersimmonSecondaryDark else PersimmonLight to PersimmonSecondaryLight
    } else {
        val lch = ColorMath.toLch(seed.argb)
        val chroma = lch.c.coerceAtMost(90.0)
        val p = TonalPalette(lch.h, chroma)
        val s = TonalPalette(lch.h, chroma / 3)
        if (dark) {
            Quad(seed.darkPrimary, p.tone(20), p.tone(30), p.tone(90)) to Quad(s.tone(80), s.tone(20), s.tone(30), s.tone(90))
        } else {
            Quad(seed.lightPrimary, p.tone(100), p.tone(90), p.tone(10)) to Quad(s.tone(40), s.tone(100), s.tone(90), s.tone(10))
        }
    }
    val tertiary = when {
        i == VERDIGRIS -> if (dark) PersimmonDark else PersimmonLight
        else -> if (dark) VerdigrisDark else VerdigrisLight
    }
    val error = if (dark) ErrorDark else ErrorLight
    val n = Neutrals.of(dark, amoled)
    return SchemeArgb(
        primary = primary.main, onPrimary = primary.onMain, primaryContainer = primary.container,
        onPrimaryContainer = primary.onContainer, inversePrimary = if (dark) seed.lightPrimary else seed.darkPrimary,
        secondary = secondary.main, onSecondary = secondary.onMain, secondaryContainer = secondary.container,
        onSecondaryContainer = secondary.onContainer,
        tertiary = tertiary.main, onTertiary = tertiary.onMain, tertiaryContainer = tertiary.container,
        onTertiaryContainer = tertiary.onContainer,
        error = error.main, onError = error.onMain, errorContainer = error.container, onErrorContainer = error.onContainer,
        background = n.background, onBackground = n.onBackground, surface = n.surface, onSurface = n.onSurface,
        surfaceVariant = n.surfaceVariant, onSurfaceVariant = n.onSurfaceVariant,
        inverseSurface = n.inverseSurface, inverseOnSurface = n.inverseOnSurface,
        outline = n.outline, outlineVariant = n.outlineVariant, surfaceDim = n.surfaceDim, surfaceBright = n.surfaceBright,
        surfaceContainerLowest = n.surfaceContainerLowest, surfaceContainerLow = n.surfaceContainerLow,
        surfaceContainer = n.surfaceContainer, surfaceContainerHigh = n.surfaceContainerHigh,
        surfaceContainerHighest = n.surfaceContainerHighest,
    )
}

/** The Material scheme. Fixed roles (the same in light and dark) are tones 90 / 80 / 10 / 30 of each accent role's hue. */
fun SchemeArgb.toColorScheme(dark: Boolean): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    fun fixed(role: Int): List<Color> {
        val lch = ColorMath.toLch(role)
        val p = TonalPalette(lch.h, lch.c)
        return listOf(p.tone(90), p.tone(80), p.tone(10), p.tone(30)).map(::Color)
    }
    val pf = fixed(primary)
    val sf = fixed(secondary)
    val tf = fixed(tertiary)
    return base.copy(
        primary = Color(primary), onPrimary = Color(onPrimary),
        primaryContainer = Color(primaryContainer), onPrimaryContainer = Color(onPrimaryContainer),
        inversePrimary = Color(inversePrimary),
        secondary = Color(secondary), onSecondary = Color(onSecondary),
        secondaryContainer = Color(secondaryContainer), onSecondaryContainer = Color(onSecondaryContainer),
        tertiary = Color(tertiary), onTertiary = Color(onTertiary),
        tertiaryContainer = Color(tertiaryContainer), onTertiaryContainer = Color(onTertiaryContainer),
        error = Color(error), onError = Color(onError), errorContainer = Color(errorContainer), onErrorContainer = Color(onErrorContainer),
        background = Color(background), onBackground = Color(onBackground),
        surface = Color(surface), onSurface = Color(onSurface),
        surfaceVariant = Color(surfaceVariant), onSurfaceVariant = Color(onSurfaceVariant),
        surfaceTint = Color(primary),
        inverseSurface = Color(inverseSurface), inverseOnSurface = Color(inverseOnSurface),
        outline = Color(outline), outlineVariant = Color(outlineVariant),
        scrim = Color.Black,
        surfaceDim = Color(surfaceDim), surfaceBright = Color(surfaceBright),
        surfaceContainerLowest = Color(surfaceContainerLowest), surfaceContainerLow = Color(surfaceContainerLow),
        surfaceContainer = Color(surfaceContainer), surfaceContainerHigh = Color(surfaceContainerHigh),
        surfaceContainerHighest = Color(surfaceContainerHighest),
        primaryFixed = pf[0], primaryFixedDim = pf[1], onPrimaryFixed = pf[2], onPrimaryFixedVariant = pf[3],
        secondaryFixed = sf[0], secondaryFixedDim = sf[1], onSecondaryFixed = sf[2], onSecondaryFixedVariant = sf[3],
        tertiaryFixed = tf[0], tertiaryFixedDim = tf[1], onTertiaryFixed = tf[2], onTertiaryFixedVariant = tf[3],
    )
}

/** Wallpaper accents over the neutral surfaces (design 2.1, `neutralSurfaces`): no colour cast next to photos. */
fun ColorScheme.withNeutrals(n: Neutrals): ColorScheme = copy(
    background = Color(n.background), onBackground = Color(n.onBackground),
    surface = Color(n.surface), onSurface = Color(n.onSurface),
    surfaceVariant = Color(n.surfaceVariant), onSurfaceVariant = Color(n.onSurfaceVariant),
    surfaceDim = Color(n.surfaceDim), surfaceBright = Color(n.surfaceBright),
    surfaceContainerLowest = Color(n.surfaceContainerLowest), surfaceContainerLow = Color(n.surfaceContainerLow),
    surfaceContainer = Color(n.surfaceContainer), surfaceContainerHigh = Color(n.surfaceContainerHigh),
    surfaceContainerHighest = Color(n.surfaceContainerHighest),
    outline = Color(n.outline), outlineVariant = Color(n.outlineVariant),
    inverseSurface = Color(n.inverseSurface), inverseOnSurface = Color(n.inverseOnSurface),
)

/** Wallpaper surfaces kept tinted (neutral backgrounds off) but on black, with containers still visible. */
fun ColorScheme.amoledTinted(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = lerp(surfaceContainerLow, Color.Black, 0.6f),
    surfaceContainer = lerp(surfaceContainer, Color.Black, 0.45f),
    surfaceContainerHigh = lerp(surfaceContainerHigh, Color.Black, 0.35f),
    surfaceContainerHighest = lerp(surfaceContainerHighest, Color.Black, 0.3f),
)

/**
 * The scheme [GalleryTheme] draws with. [wallpaper] is the system's dynamic scheme, or null when wallpaper colours
 * are off or unavailable (then the accent's static scheme is used).
 */
fun galleryColorScheme(
    accent: Int,
    dark: Boolean,
    amoled: Boolean,
    wallpaper: ColorScheme?,
    neutralSurfaces: Boolean,
): ColorScheme = when {
    wallpaper == null -> accentScheme(accent, dark, amoled).toColorScheme(dark)
    neutralSurfaces -> wallpaper.withNeutrals(Neutrals.of(dark, amoled))
    amoled -> wallpaper.amoledTinted()
    else -> wallpaper
}

/**
 * The Dot style's colours (DESIGN-DOT 3.1): black, white, greys and one signal red, mapped onto the same Material
 * roles so no screen changes. Dark is always pure black; selection and "current" are shown by inversion (white on
 * black becomes black on white), never by red. The signal red ([SchemeArgb.error]) means only now or live, a
 * favourite, or destructive and error. Roles the design does not name follow the nearest named one: secondary and
 * the snackbar action ([SchemeArgb.inversePrimary]) are the plain ink of their surface.
 */
object DotPalette {
    /** The signal red on black (6.1:1) and on white (5.8:1). Our own reds. */
    const val SIGNAL_DARK = 0xFFFF4133.toInt()
    const val SIGNAL_LIGHT = 0xFFC81E10.toInt()

    val Dark = SchemeArgb(
        primary = WHITE, onPrimary = BLACK, primaryContainer = WHITE, onPrimaryContainer = BLACK, inversePrimary = BLACK,
        secondary = WHITE, onSecondary = BLACK, secondaryContainer = WHITE, onSecondaryContainer = BLACK,
        tertiary = WHITE, onTertiary = BLACK, tertiaryContainer = 0xFF111111.toInt(), onTertiaryContainer = WHITE,
        error = SIGNAL_DARK, onError = BLACK, errorContainer = SIGNAL_DARK, onErrorContainer = BLACK,
        background = BLACK, onBackground = WHITE, surface = BLACK, onSurface = WHITE,
        surfaceVariant = 0xFF242424.toInt(), onSurfaceVariant = 0xFFA3A3A3.toInt(),
        inverseSurface = WHITE, inverseOnSurface = BLACK,
        outline = 0xFF6E6E6E.toInt(), outlineVariant = 0xFF3D3D3D.toInt(),
        surfaceDim = BLACK, surfaceBright = 0xFF242424.toInt(),
        surfaceContainerLowest = BLACK, surfaceContainerLow = 0xFF0A0A0A.toInt(), surfaceContainer = 0xFF111111.toInt(),
        surfaceContainerHigh = 0xFF1A1A1A.toInt(), surfaceContainerHighest = 0xFF242424.toInt(),
    )

    val Light = SchemeArgb(
        primary = BLACK, onPrimary = WHITE, primaryContainer = BLACK, onPrimaryContainer = WHITE, inversePrimary = WHITE,
        secondary = BLACK, onSecondary = WHITE, secondaryContainer = BLACK, onSecondaryContainer = WHITE,
        tertiary = BLACK, onTertiary = WHITE, tertiaryContainer = 0xFFF0F0F0.toInt(), onTertiaryContainer = BLACK,
        error = SIGNAL_LIGHT, onError = WHITE, errorContainer = SIGNAL_LIGHT, onErrorContainer = WHITE,
        background = WHITE, onBackground = BLACK, surface = WHITE, onSurface = BLACK,
        surfaceVariant = 0xFFDEDEDE.toInt(), onSurfaceVariant = 0xFF5C5C5C.toInt(),
        inverseSurface = BLACK, inverseOnSurface = WHITE,
        outline = 0xFF767676.toInt(), outlineVariant = 0xFFBDBDBD.toInt(),
        surfaceDim = WHITE, surfaceBright = WHITE,
        surfaceContainerLowest = WHITE, surfaceContainerLow = 0xFFF7F7F7.toInt(), surfaceContainer = 0xFFF0F0F0.toInt(),
        surfaceContainerHigh = 0xFFE8E8E8.toInt(), surfaceContainerHighest = 0xFFDEDEDE.toInt(),
    )
}

/** The Dot scheme: [DotPalette] for [dark]; accent, wallpaper colours, pure black and neutral backgrounds do not apply. */
fun dotScheme(dark: Boolean): SchemeArgb = if (dark) DotPalette.Dark else DotPalette.Light

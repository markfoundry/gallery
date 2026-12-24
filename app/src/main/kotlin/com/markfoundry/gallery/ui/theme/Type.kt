package com.markfoundry.gallery.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.markfoundry.gallery.settings.UiDensity

private fun style(size: Int, line: Int, weight: Int, tracking: Double, family: FontFamily = FontFamily.Default) = TextStyle(
    fontFamily = family,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = FontWeight(weight),
    letterSpacing = tracking.sp,
)

/**
 * The type scale of design 2.4, in the system font. [serifHeaders] (Magazine) switches displaySmall and
 * headlineMedium to serif; [density] COMPACT tightens titleLarge, titleMedium and bodyLarge.
 * Sizes are not multiplied by the text-size setting here: [GalleryTheme] scales the font scale once for every sp.
 */
fun galleryTypography(density: UiDensity = UiDensity.COMFORTABLE, serifHeaders: Boolean = false): Typography {
    val headerFamily = if (serifHeaders) FontFamily.Serif else FontFamily.Default
    val compact = density == UiDensity.COMPACT
    return Typography(
        displaySmall = style(36, 44, 400, -0.5, headerFamily),
        headlineMedium = style(28, 36, 500, -0.25, headerFamily),
        headlineSmall = style(24, 32, 500, 0.0),
        titleLarge = if (compact) style(20, 26, 500, 0.0) else style(22, 28, 500, 0.0),
        titleMedium = if (compact) style(14, 20, 600, 0.1) else style(16, 24, 600, 0.1),
        titleSmall = style(14, 20, 600, 0.1),
        bodyLarge = if (compact) style(15, 22, 400, 0.25) else style(16, 24, 400, 0.25),
        bodyMedium = style(14, 20, 400, 0.2),
        bodySmall = style(12, 16, 400, 0.3),
        labelLarge = style(14, 20, 600, 0.1),
        labelMedium = style(12, 16, 600, 0.4),
        labelSmall = style(11, 16, 600, 0.4),
    )
}

/** Tabular figures, for numbers that change in place (counts, durations, timers). */
val TextStyle.tabular: TextStyle get() = copy(fontFeatureSettings = "tnum")

/** Overline headers: labelMedium, uppercase by the caller, tracking 1.4 (design 3, OVERLINE). */
val Typography.overline: TextStyle get() = labelMedium.copy(letterSpacing = 1.4.sp)

/** Text drawn on a photo cover: the 11 sp subtitle of design 2.9. */
val CoverSubtitleSize: TextUnit = 11.sp

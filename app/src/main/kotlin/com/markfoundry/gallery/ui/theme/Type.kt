package com.markfoundry.gallery.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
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
 * The type scale of design 2.4, in the system font. [serifHeaders] (Settings > App look > Serif headers) switches
 * displaySmall and headlineMedium to serif; [density] COMPACT tightens titleLarge, titleMedium and bodyLarge.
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
        // Lighter than labelLarge (600): a group heading must not read as a button label.
        titleSmall = style(14, 20, 500, 0.1),
        bodyLarge = if (compact) style(15, 22, 400, 0.25) else style(16, 24, 400, 0.25),
        bodyMedium = style(14, 20, 400, 0.2),
        bodySmall = style(12, 16, 400, 0.3),
        labelLarge = style(14, 20, 600, 0.1),
        labelMedium = style(12, 16, 600, 0.4),
        labelSmall = style(11, 16, 600, 0.4),
    )
}

/** Labels in the Dot style (DESIGN-DOT 3.2): system monospace, tracked 0.08 em. */
private fun mono(size: Int, line: Int, weight: Int) = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = FontWeight(weight),
    letterSpacing = dotTracking(size.sp),
)

/** Mono label tracking of the Dot style, in em. */
const val DOT_TRACKING = 0.08f

/**
 * [DOT_TRACKING] of [size], written in sp. Never in em: Material animates between two text styles (a text field's label),
 * and em tracking on one side with sp on the other throws in composition ("Cannot perform operation for Em and Sp").
 * Only a size that is not in sp keeps em, as nothing else can express it.
 */
fun dotTracking(size: TextUnit): TextUnit = if (size.isSp) (size.value * DOT_TRACKING).sp else DOT_TRACKING.em

/**
 * The Dot style's type (DESIGN-DOT 3.2): body and titles stay the system sans of [galleryTypography]; labels, album
 * names and numbers become system monospace (labelLarge 12 / 600, labelMedium 11 / 500, labelSmall 10 / 500,
 * titleSmall 11 / 600). Display sizes are drawn as dots by the Dot parts, not by this. A [TextStyle] cannot upper-case
 * text: the Dot parts pass upper-case strings themselves; other buttons keep the case they are given.
 */
fun dotTypography(density: UiDensity = UiDensity.COMFORTABLE): Typography = galleryTypography(density).copy(
    labelLarge = mono(12, 16, 600),
    labelMedium = mono(11, 16, 500),
    labelSmall = mono(10, 14, 500),
    titleSmall = mono(11, 16, 600),
)

/** Tabular figures, for numbers that change in place (counts, durations, timers). */
val TextStyle.tabular: TextStyle get() = copy(fontFeatureSettings = "tnum")

/** Overline headers: labelMedium, uppercase by the caller, tracking 1.4 (design 3, OVERLINE). */
val Typography.overline: TextStyle get() = labelMedium.copy(letterSpacing = 1.4.sp)

/** Text drawn on a photo cover: the 11 sp subtitle of design 2.9. */
val CoverSubtitleSize: TextUnit = 11.sp

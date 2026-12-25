package com.markfoundry.gallery.ui.components.dot

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.dotScheme
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.theme.toColorScheme

/*
 * Small style switches for screens (DESIGN-DOT 3 and 5), so a screen states the Dot rule in one call instead of
 * branching on `LocalUiStyle` itself. Each returns the Standard value unchanged when Dot is off.
 */

/** A photo's clip: [standard] in the Standard style, square under Dot ("a photo is content, not a component", 3.3). */
@Composable
fun photoShape(standard: Shape): Shape = if (LocalUiStyle.current.isDot) RectangleShape else standard

/** A container's fill: [standard] in the Standard style, none under Dot (containers are outlines, 3.3). */
@Composable
fun containerFill(standard: Color): Color = if (LocalUiStyle.current.isDot) Color.Transparent else standard

/** Under Dot, the 1 dp `outlineVariant` outline of a container in [shape] (28 dp by default); nothing in Standard. */
@Composable
fun Modifier.dotOutlined(shape: Shape = DotContainerShape): Modifier = if (LocalUiStyle.current.isDot) dotOutline(shape) else this

/** A container's shape: [standard] in the Standard style, the 28 dp Dot container corner under Dot. */
@Composable
fun containerShape(standard: Shape): Shape = if (LocalUiStyle.current.isDot) DotContainerShape else standard

/** [this] style in Standard; in system mono, tracked, under Dot (labels and numbers, 3.2). */
@Composable
fun TextStyle.monoIfDot(): TextStyle = if (LocalUiStyle.current.isDot) mono() else this

/**
 * A section or sheet heading (DESIGN-DOT 5): under Dot drawn in dot type at dot.header when it is 16 characters or
 * fewer and every character is on the sheet, else mono capitals in labelLarge; in Standard plain [style] text. Always a
 * heading for TalkBack, which hears [text] as written. [maxLines] applies to the text forms (a long sheet title wraps).
 */
@Composable
fun DotHeading(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.titleMedium,
    color: Color = Color.Unspecified,
    maxLines: Int = 1,
) {
    when {
        !LocalUiStyle.current.isDot -> Text(text, modifier.semantics { heading() }, color = color, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
        text.length <= DotType.MAX_CHARS && DotFont.supports(text) ->
            DotText(text, DotType.header, modifier, color = color, spoken = text, heading = true, fallback = MaterialTheme.typography.labelLarge)
        else -> Text(
            text.uppercase(),
            modifier.semantics { heading() },
            color = color,
            style = MaterialTheme.typography.labelLarge.mono(),
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Content drawn on an always-black surface (the viewer, compare pages, full-screen video): under Dot it gets the Dot
 * dark scheme even in the light theme, where `primary` and `secondaryContainer` are black and would vanish on black.
 * [active] false keeps the current scheme with the same call shape, for content that moves on and off black without
 * being rebuilt (a snackbar host shared with the vault viewer). Standard: unchanged.
 */
@Composable
fun OnBlack(active: Boolean = true, content: @Composable () -> Unit) {
    if (!LocalUiStyle.current.isDot) return content()
    val scheme = if (active) DotDarkScheme else MaterialTheme.colorScheme
    MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes, content = content)
}

private val DotDarkScheme = dotScheme(dark = true).toColorScheme(dark = true)

/**
 * A top bar's colour once content scrolls under it: [standard] in the Standard style; under Dot the plain background
 * (no tonal fill), with [dotBarHairline] marking the edge instead.
 */
@Composable
fun scrolledBarColor(standard: Color): Color = if (LocalUiStyle.current.isDot) MaterialTheme.colorScheme.background else standard

/**
 * Under Dot, a 1 dp `outlineVariant` line along the bottom of a top bar, drawn at [shown] (0 to 1, read while drawing:
 * pass the scroll behaviour's `state.overlappedFraction` or `collapsedFraction`). Nothing in Standard.
 */
@Composable
fun Modifier.dotBarHairline(shown: () -> Float): Modifier {
    if (!LocalUiStyle.current.isDot) return this
    val line = MaterialTheme.colorScheme.outlineVariant
    return drawWithContent {
        drawContent()
        val a = shown().coerceIn(0f, 1f)
        if (a > 0f) {
            val w = DotSizes.outline.toPx()
            drawRect(line, Offset(0f, size.height - w), Size(size.width, w), alpha = a)
        }
    }
}

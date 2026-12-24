package com.markfoundry.gallery.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.BadgeStyle
import com.markfoundry.gallery.settings.HeaderStyle
import com.markfoundry.gallery.settings.NavBarStyle
import com.markfoundry.gallery.settings.NavLabels
import com.markfoundry.gallery.settings.TileShape
import com.markfoundry.gallery.settings.UiDensity
import com.markfoundry.gallery.settings.UiStyle

/** Window width classes of design 4.5: compact under 600 dp, medium 600 to 839, expanded 840 and up. */
enum class WidthClass {
    COMPACT, MEDIUM, EXPANDED;

    companion object {
        fun of(widthDp: Float): WidthClass = when {
            widthDp < 600f -> COMPACT
            widthDp < 840f -> MEDIUM
            else -> EXPANDED
        }
    }
}

/**
 * Everything a Look decides, resolved for this window (design 10.1). Screens read `LocalLookTokens.current`, never
 * the [AppSettings] fields. [GalleryTheme] animates [gap], [tileCorner], [gridEdge] and [albumCorner] for 300 ms
 * after a Look change, so a layout that is costly to rebuild per frame should key on the setting instead.
 */
@Immutable
data class LookTokens(
    /** Resolved for orientation and width class. */
    val columns: Int,
    val gap: Dp, val tileCorner: Dp, val gridEdge: Dp,
    /** Width over height: 1 (SQUARE, ORIGINAL) or 0.75 (TALL). */
    val tileAspect: Float,
    /** ORIGINAL: the photo fits inside its cell on `surfaceContainer` instead of filling it. */
    val tileFit: Boolean,
    val headerStyle: HeaderStyle, val headerSerif: Boolean,
    val stickyHeaders: Boolean, val sectionLead: Boolean,
    val showVideoBadge: Boolean, val showFavoriteBadge: Boolean, val badgeStyle: BadgeStyle,
    val density: UiDensity,
    val listItemMinHeight: Dp, val topBarHeight: Dp, val chipHeight: Dp,
    val albumColumns: Int, val albumCorner: Dp,
    val navBarStyle: NavBarStyle, val navLabels: NavLabels, val hideBarsOnScroll: Boolean,
    val showMemoriesStrip: Boolean,
    /** The palette, type, shape and motion language (DESIGN-DOT 2.5). Components that read nothing else use [LocalUiStyle]. */
    val uiStyle: UiStyle = UiStyle.STANDARD,
)

/**
 * A dynamic local (not static as the design sketch has it) so the 300 ms token animation recomposes only the
 * screens that read it. Reading it outside [GalleryTheme] is a bug and fails loudly.
 */
val LocalLookTokens = compositionLocalOf<LookTokens> { error("no LookTokens: wrap the content in GalleryTheme") }

/**
 * The style in use, from [GalleryTheme] (DESIGN-DOT 2.5): static, so a component that has no other reason to read the
 * Look tokens branches on it cheaply (`if (LocalUiStyle.current == UiStyle.DOT) ...`).
 */
val LocalUiStyle = staticCompositionLocalOf { UiStyle.STANDARD }

/** True under the Dot style. */
val UiStyle.isDot: Boolean get() = this == UiStyle.DOT

/** The window's width class, from [GalleryTheme]. */
val LocalWidthClass = staticCompositionLocalOf { WidthClass.COMPACT }

/**
 * Resolves the Look fields for this window. Columns: phones upright use `columnsPortrait`; landscape and medium
 * windows `columnsLandscape`; expanded windows two more, capped at [AppSettings.MAX_COLUMNS_LANDSCAPE] (4.5).
 * Album grid: 2 columns (3 when compact), two more on medium and expanded windows. Album cover corner: the tile
 * corner + 8, kept between 12 and 28, and 0 stays 0. (The design's formula `max(corner, 12) + 8` gives Minimal 20;
 * its table says 12, which this formula gives. The table wins.)
 */
fun AppSettings.toLookTokens(landscape: Boolean, width: WidthClass): LookTokens {
    val compact = density == UiDensity.COMPACT
    val columns = when {
        width == WidthClass.EXPANDED -> (columnsLandscape + 2).coerceAtMost(AppSettings.MAX_COLUMNS_LANDSCAPE)
        width == WidthClass.MEDIUM || landscape -> columnsLandscape
        else -> columnsPortrait
    }
    val albumColumns = (if (compact) 3 else 2) + if (width == WidthClass.COMPACT) 0 else 2
    return LookTokens(
        columns = columns.coerceAtLeast(AppSettings.MIN_COLUMNS),
        gap = spacingDp.dp,
        tileCorner = tileCornerDp.dp,
        gridEdge = gridEdgeDp.dp,
        tileAspect = if (tileShape == TileShape.TALL) 0.75f else 1f,
        tileFit = tileShape == TileShape.ORIGINAL,
        headerStyle = headerStyle,
        headerSerif = headerSerif,
        stickyHeaders = stickyHeaders,
        sectionLead = sectionLead,
        showVideoBadge = showVideoBadge,
        showFavoriteBadge = showFavoriteBadge,
        badgeStyle = badgeStyle,
        density = density,
        listItemMinHeight = if (compact) 56.dp else 64.dp,
        topBarHeight = if (compact) 56.dp else 64.dp,
        chipHeight = if (compact) 28.dp else 32.dp,
        albumColumns = albumColumns,
        albumCorner = albumCorner(tileCornerDp).dp,
        navBarStyle = navBarStyle,
        navLabels = navLabels,
        hideBarsOnScroll = hideBarsOnScroll,
        showMemoriesStrip = showMemoriesStrip,
        uiStyle = uiStyle,
    )
}

internal fun albumCorner(tileCornerDp: Int): Int = if (tileCornerDp == 0) 0 else (tileCornerDp + 8).coerceIn(12, 28)

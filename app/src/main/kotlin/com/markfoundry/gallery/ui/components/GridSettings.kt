package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.domain.ZoomLadder
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.theme.WidthClass

/**
 * True when this window lays the grid out with `columnsPortrait` (an upright phone), false when it uses
 * `columnsLandscape` (landscape, and medium or expanded windows). Mirrors `toLookTokens` (design 4.5).
 */
fun usesPortraitColumns(landscape: Boolean, width: WidthClass): Boolean = width == WidthClass.COMPACT && !landscape

/** The ladder a pinch steps through in this window (design 5.5). */
fun pinchLadder(landscape: Boolean, width: WidthClass): List<Int> = ZoomLadder.of(!usesPortraitColumns(landscape, width))

/**
 * A copy with [columns], as shown in this window, saved to the field the window reads. Expanded windows show
 * `columnsLandscape` + 2, so they save two fewer. Pinching writes only this; it never turns the Look into Custom.
 */
fun AppSettings.withShownColumns(landscape: Boolean, width: WidthClass, columns: Int): AppSettings = when {
    usesPortraitColumns(landscape, width) -> copy(columnsPortrait = columns.coerceIn(AppSettings.MIN_COLUMNS, AppSettings.MAX_COLUMNS))
    width == WidthClass.EXPANDED -> copy(columnsLandscape = (columns - 2).coerceIn(AppSettings.MIN_COLUMNS, AppSettings.MAX_COLUMNS_LANDSCAPE))
    else -> copy(columnsLandscape = columns.coerceIn(AppSettings.MIN_COLUMNS, AppSettings.MAX_COLUMNS_LANDSCAPE))
}

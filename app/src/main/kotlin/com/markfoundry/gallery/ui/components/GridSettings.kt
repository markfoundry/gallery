package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.settings.AppSettings

/** The column count saved for this orientation, clamped to what the grid supports. */
fun AppSettings.columns(landscape: Boolean): Int =
    (if (landscape) columnsLandscape else columnsPortrait).coerceIn(AppSettings.MIN_COLUMNS, AppSettings.MAX_COLUMNS)

/** A copy with [columns] saved for this orientation (clamped). */
fun AppSettings.withColumns(landscape: Boolean, columns: Int): AppSettings {
    val c = columns.coerceIn(AppSettings.MIN_COLUMNS, AppSettings.MAX_COLUMNS)
    return if (landscape) copy(columnsLandscape = c) else copy(columnsPortrait = c)
}

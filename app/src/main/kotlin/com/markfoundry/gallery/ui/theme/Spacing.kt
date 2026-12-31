package com.markfoundry.gallery.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The 4 dp spacing grid of design 2.6. Screens use these (or [LookTokens]) instead of raw dp numbers. */
object Spacing {
    val xs: Dp = 4.dp
    val s: Dp = 8.dp
    val sm: Dp = 12.dp
    val m: Dp = 16.dp
    val l: Dp = 24.dp
    val xl: Dp = 32.dp
    val xxl: Dp = 48.dp

    /** Text and cards keep this from the screen edge. Grids use [LookTokens.gridEdge] instead. */
    val screenMargin: Dp = m
    val cardPadding: Dp = m
    val listItemHorizontal: Dp = 14.dp
    val listItemVertical: Dp = 10.dp
    /** Between items of one group. */
    val groupItemGap: Dp = 3.dp
    /** Between two groups of rows, on every page that lists groups (Settings, the Vault, People): one value, so the pages have one rhythm. */
    val groupGap: Dp = sm
    val sectionHeaderTop: Dp = 18.dp
    val sectionHeaderBottom: Dp = 10.dp
    val sectionHeaderStart: Dp = m

    /** The floating bar: its height, and its gap above the bottom system inset. */
    val barHeight: Dp = 64.dp
    val barBottom: Dp = l
    /** Bottom padding that lets the last row scroll clear of the floating bar: 64 + 24 + 16. */
    val barClearance: Dp = barHeight + barBottom + m
    val touchTarget: Dp = xxl
    val icon: Dp = l
    val badgeIcon: Dp = sm

    /** The widest a column of form-like content gets (Back up, the cloud form): wider screens centre it instead of stretching it. */
    val contentMaxWidth: Dp = 600.dp

    /**
     * The padding at each side that centres a column of [contentMaxWidth] on a screen [available] wide. The page itself keeps the whole
     * width, so a scroll or a swipe beside the column still moves it. On a phone it is the [screenMargin].
     */
    fun centredSide(available: Dp): Dp = ((available - contentMaxWidth) / 2).coerceAtLeast(0.dp) + screenMargin

    /** The least width of a More menu: its longest label ("Convert to HEIC...") no longer touches the edge. */
    val menuMinWidth: Dp = 232.dp
}

/** [Spacing] as a composition local, as the design lists it (10.1). The values are the same everywhere. */
val LocalSpacing = staticCompositionLocalOf { Spacing }

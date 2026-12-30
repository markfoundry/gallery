package com.markfoundry.gallery.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Sizes of the dot map (docs/MAP.md) that the 4 dp grid does not name; the Map screen converts them to pixels once. */
object MapSizes {
    /** Land dots are never closer than this: the mask level is the finest one whose cells are this far apart. */
    val landPitchMin: Dp = 4.dp
    /** Land dots fade out as their spacing grows from the first value to the second (zoomed past the mask). */
    val landFadeFrom: Dp = 28.dp
    val landFadeTo: Dp = 64.dp
    val landDotMin: Dp = 1.5.dp
    val landDotMax: Dp = 5.dp

    /** One cluster cell is about this wide on screen. */
    val clusterCell: Dp = 56.dp
    /** A photo dot's radius: one photo, and the biggest cluster. */
    val dotMin: Dp = 7.dp
    val dotMax: Dp = 24.dp
    /** The ring in the canvas colour around a dot, so dots that touch stay apart. */
    val dotRing: Dp = 2.dp
    /** The selected dot's outline: its distance from the dot and its stroke. */
    val selectOffset: Dp = 5.dp
    val selectStroke: Dp = 2.dp
    /** The dashed ring of the place a photo's "Show on map" opened on: one dash and one gap are this long. */
    val markDash: Dp = 5.dp
    /** A tap this far outside a dot still hits it. */
    val tapSlop: Dp = 10.dp

    /** The most the map zooms in: pixels (dp) per degree, about 54 m a dp. */
    val maxScalePerDegree: Dp = 2048.dp
    /** Opening and "show all" leave this much room around the photos. */
    val fitPadding: Dp = 56.dp
    /** One photo alone (or a few in one place) fits at this scale at most: a region, not a street. */
    val fitMaxScalePerDegree: Dp = 48.dp
    /**
     * "Show on map" from a photo's details looks at its place at this scale: a city and what is round it, a few hundred km
     * across a phone. Land dots (0.25 degree apart, 25 dp here) are still at full strength, they fade from 28 dp.
     */
    val focusScalePerDegree: Dp = 100.dp

    /** The cluster sheet's thumbnails. */
    val sheetThumb: Dp = 72.dp
    /** A thumbnail is asked for at this size. */
    val sheetThumbPx: Dp = 144.dp
    /** The Utilities card's little map, and the radius of a photo dot on it. */
    val previewWidth: Dp = 84.dp
    val previewHeight: Dp = 44.dp
    val previewDot: Dp = 2.dp
}

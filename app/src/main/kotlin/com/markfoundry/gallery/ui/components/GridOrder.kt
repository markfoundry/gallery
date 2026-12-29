package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.GridDirection

/** A photo kept in view across a change of order: its index in the shown list and how far below the view's top its line starts. */
data class GridAnchor(val item: Int, val y: Int)

/**
 * The scroll direction of a grid (`gridDirection`) as pure logic, shared by [MediaGrid] and its tests. A BOTTOM_UP grid
 * lays the caller's list out reversed in the same top-down grid: sections run oldest to newest, a section reads left to
 * right and top to bottom, and the start of the list (the newest, by default) is the last row, where the grid opens
 * and stays. Its fast scroller reads the row at the bottom edge instead of the top one and lands with a period's last
 * row at the bottom, so the thumb, which starts at the bottom, names the photos next to it.
 */
object GridOrder {
    /** Within this many pixels of the end counts as at the end (layout rounding). */
    const val END_SLACK = 2

    /** What the grid lays out top to bottom: [items] itself, or a reversed view of it (no copy, so 50,000 items cost nothing). */
    fun <T> displayed(items: List<T>, direction: GridDirection): List<T> =
        if (direction == GridDirection.BOTTOM_UP) items.asReversed() else items

    /** The caller's index for shown index [index]; the mapping is its own inverse. */
    fun sourceIndex(index: Int, size: Int, direction: GridDirection): Int =
        if (direction == GridDirection.BOTTOM_UP) size - 1 - index else index

    /**
     * The list and start page for the viewer, from the caller's [items] and [index] (what `onOpen` gives): the viewer
     * then pages in the order the grid shows, so the photo on a tile's right is the next page in both directions.
     */
    fun <T> forViewer(items: List<T>, index: Int, direction: GridDirection): Pair<List<T>, Int> =
        displayed(items, direction) to sourceIndex(index, items.size, direction)

    /** The row a grid opens on when nothing restores it: the top, or for BOTTOM_UP the last row (the newest end). */
    fun startRow(rowCount: Int, direction: GridDirection): Int =
        if (direction == GridDirection.BOTTOM_UP) (rowCount - 1).coerceAtLeast(0) else 0

    /**
     * The row at the far edge from where a grid opens: the last, or for BOTTOM_UP the first. A grid with end content (the
     * Photos tab's Albums) has it there, so this is where the album button goes.
     */
    fun farRow(rowCount: Int, direction: GridDirection): Int =
        if (direction == GridDirection.BOTTOM_UP) 0 else (rowCount - 1).coerceAtLeast(0)

    /**
     * True when a fast scroller let go at [fraction] stays where it is instead of landing on a month: at the far end of
     * the track ([farRow]'s end) of a grid with end content ([hasEnd]), which the user dragged there to reach.
     */
    fun staysAtFarEnd(fraction: Float, direction: GridDirection, hasEnd: Boolean): Boolean =
        hasEnd && if (direction == GridDirection.BOTTOM_UP) fraction <= 0f else fraction >= 1f

    /**
     * True when a grid that was at its start edge ([wasAtStart]) is sent back there after a change. Only a BOTTOM_UP
     * grid: its start, the newest end at the bottom, moves when new photos or a taller banner change its geometry
     * ([geometryChanged]) or its padding changes ([viewportChanged]). A padding that changes while [selecting] (the
     * selection toolbar coming in) leaves it be, so nothing moves under a held finger. A TOP_DOWN grid is never moved:
     * not at its far end, not when it fits on screen (review r20-delta P2-1, P2-2).
     */
    fun keepsStart(direction: GridDirection, wasAtStart: Boolean, geometryChanged: Boolean, viewportChanged: Boolean, selecting: Boolean): Boolean =
        direction == GridDirection.BOTTOM_UP && wasAtStart && (geometryChanged || viewportChanged && !selecting)

    /** True when scrolled to the start edge: the top, or for BOTTOM_UP the bottom end. */
    fun isAtStart(geometry: GridGeometry, scrollPx: Int, viewport: Int, direction: GridDirection): Boolean =
        if (direction == GridDirection.BOTTOM_UP) scrollPx >= geometry.maxScroll(viewport) - END_SLACK else scrollPx <= 0

    /** The photo in the middle of the view: the first tile of the middle line (after a header, the next tile). */
    fun anchorAt(geometry: GridGeometry, scrollPx: Int, viewport: Int): GridAnchor? {
        val item = geometry.itemAt(scrollPx + viewport / 2)
        if (item < 0) return null
        return GridAnchor(item, geometry.topOf(geometry.rowOfItem(item)) - scrollPx)
    }

    /** After a reorder, the scroll that puts the photo now at [index] back at [y] below the view's top. */
    fun keep(geometry: GridGeometry, index: Int, y: Int): ScrollTarget = geometry.targetPutting(geometry.rowOfItem(index), y)

    /** The item the fast scroller names when scrolled to [scrollPx]: the top line's first, or for BOTTOM_UP the bottom line's last. */
    fun probeItem(geometry: GridGeometry, scrollPx: Int, viewport: Int, direction: GridDirection): Int =
        if (direction == GridDirection.BOTTOM_UP) geometry.itemAtBottom(scrollPx, viewport) else geometry.itemAt(scrollPx)

    /** How far below the view's top the scroller reads: 0, or the whole view for BOTTOM_UP (its year marks shift by this). */
    fun probePx(viewport: Int, direction: GridDirection): Int = if (direction == GridDirection.BOTTOM_UP) viewport else 0

    /** A BOTTOM_UP scroller's landing for a period ending at [item]: that item's line at the bottom of the view. */
    fun bottomLanding(geometry: GridGeometry, item: Int, viewport: Int): ScrollTarget {
        val row = geometry.rowOfItem(item)
        return geometry.targetAt(geometry.topOf(row) + geometry.height(row) - viewport)
    }

    /** Back from the viewer to a photo out of view: its line a third of the view from the start edge. */
    fun revealScroll(top: Int, height: Int, viewport: Int, direction: GridDirection): Int =
        if (direction == GridDirection.BOTTOM_UP) top + height - (viewport - viewport / 3) else top - viewport / 3
}

/**
 * Opens [items] at [index] (what `MediaGrid`'s `onOpen` gives: an index into [items]) through [open] in the order the
 * grid shows them (see [GridOrder.forViewer]).
 */
fun openInGridOrder(items: List<MediaItem>, index: Int, direction: GridDirection, open: (List<MediaItem>, Int) -> Unit) {
    val (list, at) = GridOrder.forViewer(items, index, direction)
    open(list, at)
}

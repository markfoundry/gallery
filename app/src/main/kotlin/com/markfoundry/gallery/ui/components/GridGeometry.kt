package com.markfoundry.gallery.ui.components

import androidx.collection.IntList
import androidx.collection.MutableIntList
import com.markfoundry.gallery.domain.Row
import kotlin.math.roundToInt

/** Where a scroll lands: the first row of a grid line and how far into that line, in pixels. */
data class ScrollTarget(val row: Int, val offset: Int)

/**
 * The pixel layout of the grid, computed up front so the fast scroller, drag-select, pinch zoom and the pinned
 * header can map between rows, lines and pixel offsets without measuring anything. Row indices are the lazy grid's
 * item indices ([Row.Top] and [Row.End] included), so there is one index space everywhere.
 *
 * `GridCells.Fixed(columns)`: a tile takes one cell, its height the cell width / [aspect] (TALL is 0.75). Headers,
 * [Row.Top] and [Row.End] take a whole line of their own height. Offsets exclude the grid's content padding; [widthPx]
 * is the width between the grid edges.
 */
class GridGeometry private constructor(
    val columns: Int,
    private val spans: IntArray,
    private val heights: IntArray,
    private val lineOfRow: IntArray,
    private val lineFirstRow: IntList,
    private val lineTop: IntArray,
    private val itemOfRow: IntArray,
    private val rowOfItemIndex: IntArray,
    private val headerRows: IntList,
    /** Total height of all lines and the gaps between them. */
    val contentHeight: Int,
    /** The [Row.End] line, or -1. */
    private val endRow: Int = -1,
    /** The first line after the last section ([Row.Top] in a bottom-up grid, else [Row.End]), or -1: its header stops being pinned there. */
    private val sectionsEnd: Int = -1,
) {
    val rowCount: Int get() = spans.size
    val lineCount: Int get() = lineFirstRow.size
    val headerCount: Int get() = headerRows.size

    /**
     * The bottom of everything before the end content when [Row.End] is the last line (the Photos tab's Albums after the
     * photos), else the whole [contentHeight]. A bottom-up grid's newest end is here, with the end content below it.
     */
    val bodyBottom: Int = when {
        endRow < 0 || endRow != spans.size - 1 -> contentHeight
        endRow == 0 -> 0
        else -> lineTop[lineOfRow[endRow - 1]] + heights[endRow - 1]
    }

    fun span(row: Int): Int = spans[row]

    /** Height of the row's line in pixels. */
    fun height(row: Int): Int = heights[row]

    fun line(row: Int): Int = lineOfRow[row]

    /** Index into the item list, or -1 for a header or the top or end content. */
    fun itemIndex(row: Int): Int = itemOfRow[row]

    fun rowOfItem(itemIndex: Int): Int = rowOfItemIndex[itemIndex]

    /** A header or the top or end content: anything that is not a tile. */
    fun isHeader(row: Int): Boolean = itemOfRow[row] < 0

    /** Top of [row]'s line, from the top of the content. */
    fun topOf(row: Int): Int = lineTop[lineOfRow[row]]

    /** The header of the section [row] is in (the header itself for a header row), or -1 above the first header. */
    fun headerFor(row: Int): Int = headerSlot(row).let { if (it < 0) -1 else headerRows[it] }

    /** The first header after [row]'s section, or -1 when [row] is in the last one. */
    fun nextHeader(row: Int): Int {
        val next = headerSlot(row) + 1
        return if (next >= headerRows.size) -1 else headerRows[next]
    }

    /**
     * The header to pin at the top when scrolled to ([firstVisibleRow], [offset]): the current section's header once
     * it has started to scroll away, else -1 (no headers, above the first, the real header still at the very top, or
     * the top or end content after the last section at the top).
     */
    fun pinnedHeader(firstVisibleRow: Int, offset: Int): Int {
        if (rowCount == 0) return -1
        val first = firstVisibleRow.coerceIn(0, rowCount - 1)
        val h = headerFor(first)
        if (h >= 0 && h < sectionsEnd && first >= sectionsEnd) return -1
        return if (h >= 0 && scrollOf(first, offset) > topOf(h)) h else -1
    }

    /**
     * 0, or how far up (negative) the next section's header pushes the [pinned] one of [headerPx] height. After the
     * last section what follows it (the top or end content) pushes it the same way.
     */
    fun pinnedPush(pinned: Int, firstVisibleRow: Int, offset: Int, headerPx: Int): Int {
        if (pinned < 0) return 0
        val next = nextHeader(pinned).takeIf { it >= 0 } ?: sectionsEnd.takeIf { it > pinned } ?: return 0
        return minOf(0, topOf(next) - scrollOf(firstVisibleRow, offset) - headerPx)
    }

    /** Index in [headerRows] of the last header at or before [row]; -1 above the first. */
    private fun headerSlot(row: Int): Int {
        if (headerRows.isEmpty() || row < headerRows[0]) return -1
        var lo = 0
        var hi = headerRows.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (headerRows[mid] <= row) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** Pixels scrolled, from `LazyGridState.firstVisibleItemIndex` and `firstVisibleItemScrollOffset`. */
    fun scrollOf(firstVisibleRow: Int, offset: Int): Int {
        if (rowCount == 0) return 0
        return lineTop[lineOfRow[firstVisibleRow.coerceIn(0, rowCount - 1)]] + offset
    }

    /** [viewport] is the visible height minus the content padding. */
    fun maxScroll(viewport: Int): Int = (contentHeight - viewport).coerceAtLeast(0)

    fun fractionOf(firstVisibleRow: Int, offset: Int, viewport: Int): Float {
        val max = maxScroll(viewport)
        if (max == 0) return 0f
        return (scrollOf(firstVisibleRow, offset).toFloat() / max).coerceIn(0f, 1f)
    }

    /** The scroll position at [scrollPx] from the top: the first row of that line plus the offset into it. */
    fun targetAt(scrollPx: Int): ScrollTarget {
        if (lineCount == 0) return ScrollTarget(0, 0)
        val y = scrollPx.coerceIn(0, contentHeight)
        val line = lineAtY(y)
        return ScrollTarget(lineFirstRow[line], y - lineTop[line])
    }

    fun targetAt(fraction: Float, viewport: Int): ScrollTarget = targetAt(scrollPx(fraction, viewport))

    /** The item shown at the top when scrolled to [scrollPx]: the line's first tile (after a header, the next one). */
    fun itemAt(scrollPx: Int): Int = if (lineCount == 0) -1 else firstItemFrom(targetAt(scrollPx).row)

    fun itemAt(fraction: Float, viewport: Int): Int = itemAt(scrollPx(fraction, viewport))

    /** The first item at or after [row] (skipping headers), or the last item when only headers follow; -1 when empty. */
    fun firstItemFrom(row: Int): Int {
        if (rowCount == 0) return -1
        var r = row.coerceIn(0, rowCount - 1)
        while (r < rowCount && itemOfRow[r] < 0) r++
        if (r >= rowCount) {
            r = rowCount - 1
            while (r > 0 && itemOfRow[r] < 0) r--
        }
        return itemOfRow[r]
    }

    /** The last item at or before [row] (skipping headers), or the first one after when only headers precede; -1 when empty. */
    fun lastItemUpTo(row: Int): Int {
        if (rowCount == 0) return -1
        var r = row.coerceIn(0, rowCount - 1)
        while (r >= 0 && itemOfRow[r] < 0) r--
        return if (r < 0) firstItemFrom(0) else itemOfRow[r]
    }

    /**
     * The item at the bottom when scrolled to [scrollPx] with a [viewport] tall view: the last tile of the line the
     * view's bottom edge is on (before a header there, the tile above it). The bottom-up grid's scroller names this one.
     */
    fun itemAtBottom(scrollPx: Int, viewport: Int): Int {
        if (lineCount == 0) return -1
        val line = lineAtY((scrollPx + viewport - 1).coerceIn(0, (contentHeight - 1).coerceAtLeast(0)))
        val lastRow = if (line + 1 < lineCount) lineFirstRow[line + 1] - 1 else rowCount - 1
        return lastItemUpTo(lastRow)
    }

    /** The scroll position that puts the top of [row]'s line [y] pixels below the top of the view. */
    fun targetPutting(row: Int, y: Int): ScrollTarget = targetAt(topOf(row) - y)

    /** True when [row]'s whole line lies between [fromPx] and [toPx] (content coordinates). */
    fun isWithin(row: Int, fromPx: Int, toPx: Int): Boolean = topOf(row) >= fromPx && topOf(row) + heights[row] <= toPx

    /** Pixels scrolled at [fraction] of the scroll range. */
    fun scrollAt(fraction: Float, viewport: Int): Int = scrollPx(fraction, viewport)

    private fun scrollPx(fraction: Float, viewport: Int): Int = (fraction.coerceIn(0f, 1f) * maxScroll(viewport)).roundToInt()

    private fun lineAtY(y: Int): Int {
        var lo = 0
        var hi = lineCount - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (lineTop[mid] <= y) lo = mid else hi = mid - 1
        }
        return lo
    }

    companion object {
        val EMPTY = build(emptyList(), 4, 1, 0, 1)

        /** Width of one cell when [columns] cells and the gaps between them share [widthPx]. */
        fun cellPx(widthPx: Int, columns: Int, gapPx: Int): Int = ((widthPx - gapPx * (columns - 1)) / columns).coerceAtLeast(1)

        /**
         * [headerPx] is the height of every header (one style per grid), [topPx] that of [Row.Top] and [endPx] that of
         * [Row.End] (measured), [aspect] the tiles' width over height.
         */
        fun build(
            rows: List<Row>,
            columns: Int,
            widthPx: Int,
            gapPx: Int,
            headerPx: Int,
            topPx: Int = 0,
            aspect: Float = 1f,
            endPx: Int = 0,
        ): GridGeometry {
            val n = rows.size
            val cols = columns.coerceAtLeast(1)
            val width = widthPx.coerceAtLeast(1)
            val spans = IntArray(n)
            val heights = IntArray(n)
            val lineOfRow = IntArray(n)
            val itemOfRow = IntArray(n)
            val lineFirst = MutableIntList(n / cols + 16)
            val lineHeight = MutableIntList(n / cols + 16)
            val headers = MutableIntList()
            var items = 0
            for (row in rows) if (row is Row.Tile) items++
            val rowOfItem = IntArray(items)

            val cell = cellPx(width, cols, gapPx)
            val tile = (cell / aspect.coerceIn(0.25f, 4f)).roundToInt().coerceAtLeast(1)

            fun wholeLine(row: Int, height: Int) {
                spans[row] = cols
                heights[row] = height
                lineOfRow[row] = lineFirst.size
                lineFirst.add(row)
                lineHeight.add(height)
            }

            var item = 0
            var r = 0
            var endRow = -1
            var sectionsEnd = -1
            while (r < n) {
                val current = rows[r]
                if (current !is Row.Tile) {
                    val height = when (current) {
                        Row.Top -> topPx.coerceAtLeast(0)
                        Row.End -> endPx.coerceAtLeast(0)
                        else -> headerPx
                    }
                    wholeLine(r, height)
                    itemOfRow[r] = -1
                    if (current is Row.Header) headers.add(r)
                    if (current is Row.End && endRow < 0) endRow = r
                    // Top content after a section (bottom-up) ends the sections as the end content does.
                    if (sectionsEnd < 0 && (current is Row.End || current is Row.Top && headers.isNotEmpty())) sectionsEnd = r
                    r++
                    continue
                }
                // A run of tiles up to the next header.
                var end = r
                while (end < n && rows[end] is Row.Tile) end++
                for (k in 0 until end - r) {
                    val row = r + k
                    if (k % cols == 0) {
                        lineFirst.add(row)
                        lineHeight.add(tile)
                    }
                    spans[row] = 1
                    heights[row] = tile
                    lineOfRow[row] = lineFirst.size - 1
                }
                for (row in r until end) {
                    itemOfRow[row] = item
                    rowOfItem[item] = row
                    item++
                }
                r = end
            }

            val lines = lineFirst.size
            val tops = IntArray(lines)
            var y = 0
            for (l in 0 until lines) {
                tops[l] = y
                y += lineHeight[l] + if (l < lines - 1) gapPx else 0
            }
            return GridGeometry(cols, spans, heights, lineOfRow, lineFirst, tops, itemOfRow, rowOfItem, headers, y, endRow, sectionsEnd)
        }
    }
}

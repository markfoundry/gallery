package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Row
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/** Where a scroll lands: the first row of a grid line and how far into that line, in pixels. */
data class ScrollTarget(val row: Int, val offset: Int)

/**
 * The pixel layout of the timeline grid, computed up front so the fast scroller, drag-select and
 * pinch zoom can map between rows, lines and pixel offsets without measuring anything.
 *
 * Square tiles: `GridCells.Fixed(columns)`, one slot per tile. Justified tiles ("original" shape):
 * `GridCells.Fixed([JUSTIFIED_SLOTS])`, each tile spans slots in proportion to its aspect ratio and every
 * full line sums to exactly [slots], so the lazy grid breaks lines exactly where this model does.
 * Headers always take a whole line. Offsets exclude the grid's content padding.
 */
class GridGeometry private constructor(
    val slots: Int,
    val columns: Int,
    val justified: Boolean,
    private val spans: IntArray,
    private val heights: IntArray,
    private val lineOfRow: IntArray,
    private val lineFirstRow: IntArray,
    private val lineTop: IntArray,
    private val itemOfRow: IntArray,
    private val rowOfItemIndex: IntArray,
    /** Total height of all lines and the gaps between them. */
    val contentHeight: Int,
) {
    val rowCount: Int get() = spans.size
    val lineCount: Int get() = lineFirstRow.size

    fun span(row: Int): Int = spans[row]

    /** Height of the row's line in pixels (tiles in a justified line share it). */
    fun height(row: Int): Int = heights[row]

    fun line(row: Int): Int = lineOfRow[row]

    /** Index into the item list, or -1 for a header. */
    fun itemIndex(row: Int): Int = itemOfRow[row]

    fun rowOfItem(itemIndex: Int): Int = rowOfItemIndex[itemIndex]

    fun isHeader(row: Int): Boolean = itemOfRow[row] < 0

    /** Top of [row]'s line, from the top of the content. */
    fun topOf(row: Int): Int = lineTop[lineOfRow[row]]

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

    fun targetAt(fraction: Float, viewport: Int): ScrollTarget =
        targetAt((fraction.coerceIn(0f, 1f) * maxScroll(viewport)).roundToInt())

    /** The item shown at the top when scrolled to [scrollPx]: the line's first tile (after a header, the next one). */
    fun itemAt(scrollPx: Int): Int {
        if (lineCount == 0) return -1
        var row = targetAt(scrollPx).row
        while (row < rowCount && itemOfRow[row] < 0) row++
        if (row >= rowCount) {
            row = rowCount - 1
            while (row > 0 && itemOfRow[row] < 0) row--
        }
        return itemOfRow[row]
    }

    fun itemAt(fraction: Float, viewport: Int): Int = itemAt((fraction.coerceIn(0f, 1f) * maxScroll(viewport)).roundToInt())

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
        /** Slots per line in justified mode: divisible by 2 to 8, fine enough for 8 columns. */
        const val JUSTIFIED_SLOTS = 120

        val EMPTY = build(emptyList(), 4, 1, 0, 1, justified = false)

        /** Layout aspect ratio: extremes are cropped so a panorama or a long screenshot never takes over a line. */
        fun aspectOf(item: MediaItem): Float =
            if (item.width <= 0 || item.height <= 0) 1f else (item.width.toFloat() / item.height).coerceIn(0.5f, 2f)

        fun build(
            rows: List<Row>,
            columns: Int,
            widthPx: Int,
            gapPx: Int,
            headerPx: Int,
            justified: Boolean,
            aspect: (MediaItem) -> Float = ::aspectOf,
        ): GridGeometry {
            val n = rows.size
            val cols = columns.coerceAtLeast(1)
            val width = widthPx.coerceAtLeast(1)
            val slots = if (justified) JUSTIFIED_SLOTS else cols
            val spans = IntArray(n)
            val heights = IntArray(n)
            val lineOfRow = IntArray(n)
            val itemOfRow = IntArray(n)
            val lineFirst = IntList(n / cols + 16)
            val lineHeight = IntList(n / cols + 16)
            var items = 0
            for (row in rows) if (row is Row.Tile) items++
            val rowOfItem = IntArray(items)

            val cell = ((width - gapPx * (cols - 1)) / cols).coerceAtLeast(1)
            var item = 0
            var r = 0
            while (r < n) {
                if (rows[r] !is Row.Tile) {
                    spans[r] = slots
                    heights[r] = headerPx
                    itemOfRow[r] = -1
                    lineOfRow[r] = lineFirst.size
                    lineFirst.add(r)
                    lineHeight.add(headerPx)
                    r++
                    continue
                }
                // A run of tiles up to the next header.
                var end = r
                while (end < n && rows[end] is Row.Tile) end++
                if (justified) {
                    val aspects = FloatArray(end - r) { aspect((rows[r + it] as Row.Tile).item) }
                    for (line in Justify.pack(aspects, width, (width / cols).coerceAtLeast(1), slots, cols * 3)) {
                        val l = lineFirst.size
                        lineFirst.add(r + line.start)
                        lineHeight.add(line.height)
                        for (k in line.start until line.end) {
                            val row = r + k
                            spans[row] = line.spans[k - line.start]
                            heights[row] = line.height
                            lineOfRow[row] = l
                        }
                    }
                } else {
                    for (k in 0 until end - r) {
                        val row = r + k
                        if (k % cols == 0) {
                            lineFirst.add(row)
                            lineHeight.add(cell)
                        }
                        spans[row] = 1
                        heights[row] = cell
                        lineOfRow[row] = lineFirst.size - 1
                    }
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
            return GridGeometry(slots, cols, justified, spans, heights, lineOfRow, lineFirst.toArray(), tops, itemOfRow, rowOfItem, y)
        }
    }
}

/** Greedy justified-line packing: every line but a section's last fills the width exactly. */
internal object Justify {
    class Line(val start: Int, val end: Int, val height: Int, val spans: IntArray)

    fun pack(aspects: FloatArray, width: Int, target: Int, slots: Int, maxPerLine: Int): List<Line> {
        val out = ArrayList<Line>(aspects.size / 3 + 1)
        val n = aspects.size
        val perLine = maxPerLine.coerceIn(1, slots)
        var i = 0
        while (i < n) {
            var sum = 0f
            var j = i
            while (j < n && j - i < perLine) {
                sum += aspects[j]
                j++
                if (width / sum <= target) break
            }
            var h = width / sum
            if (h > target && j == n) {
                // The section's last line is not full: keep the target height, left-aligned.
                val spans = IntArray(j - i) { k -> ((aspects[i + k] * target / width) * slots).roundToInt().coerceAtLeast(1) }
                if (spans.sum() <= slots) {
                    out += Line(i, j, target, spans)
                    break
                }
            } else if (h <= target && j - i > 1) {
                val without = sum - aspects[j - 1]
                val hWithout = width / without
                if (abs(ln(hWithout / target)) < abs(ln(h / target))) {
                    j--
                    sum = without
                    h = hWithout
                }
            }
            out += Line(i, j, h.roundToInt().coerceAtLeast(1), distribute(aspects, i, j, sum, slots))
            i = j
        }
        return out
    }

    /** Spans proportional to the aspect ratios, at least 1 each, summing to exactly [slots] (largest remainder). */
    fun distribute(aspects: FloatArray, from: Int, to: Int, sum: Float, slots: Int): IntArray {
        val count = to - from
        val spans = IntArray(count)
        val rest = FloatArray(count)
        var used = 0
        for (k in 0 until count) {
            val exact = aspects[from + k] / sum * slots
            spans[k] = exact.toInt().coerceAtLeast(1)
            rest[k] = exact - exact.toInt()
            used += spans[k]
        }
        while (used < slots) {
            var best = 0
            for (k in 1 until count) if (rest[k] > rest[best]) best = k
            spans[best]++
            rest[best] = -1f
            used++
            if (rest.all { it < 0f }) rest.fill(0f)
        }
        while (used > slots) {
            var best = 0
            for (k in 1 until count) if (spans[k] > spans[best]) best = k
            if (spans[best] <= 1) break
            spans[best]--
            used--
        }
        return spans
    }
}

/** A growable int array (avoids boxing 50,000 Integers). */
internal class IntList(capacity: Int) {
    private var data = IntArray(capacity.coerceAtLeast(4))
    var size = 0
        private set

    fun add(v: Int) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = v
    }

    operator fun get(i: Int): Int = data[i]

    fun toArray(): IntArray = data.copyOf(size)
}

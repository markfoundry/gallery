package com.markfoundry.gallery.ml.cutout

import kotlin.math.max
import kotlin.math.min

/** A whole-pixel rectangle: columns [left, right) and rows [top, bottom). */
data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val isEmpty: Boolean get() = right <= left || bottom <= top

    fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom
}

/**
 * The connected parts of a mask: [labels] holds 0 for background and 1 to [count] for each part, in the order a raster scan
 * first meets them. [areas] and the boxes are indexed by label (index 0 is the background and unused).
 */
class Labeling(
    val width: Int,
    val height: Int,
    val labels: IntArray,
    val count: Int,
    private val areas: IntArray,
    private val boxes: IntArray,
) {
    /** Pixels of part [label]. */
    fun area(label: Int): Int = areas[label]

    /** The smallest rectangle holding part [label]. */
    fun box(label: Int): PixelRect = PixelRect(boxes[4 * label], boxes[4 * label + 1], boxes[4 * label + 2] + 1, boxes[4 * label + 3] + 1)

    /** Whether part [label] has a pixel on the picture's edge. */
    fun touchesEdge(label: Int): Boolean {
        val b = box(label)
        return b.left == 0 || b.top == 0 || b.right == width || b.bottom == height
    }

    /** The mask of part [label]. */
    fun maskOf(label: Int): BooleanArray = BooleanArray(labels.size) { labels[it] == label }
}

/** Connected-component labelling of a mask: 4-connected (a diagonal touch does not join two parts), two-pass with union-find. */
object ConnectedComponents {
    fun label(mask: BooleanArray, w: Int, h: Int): Labeling {
        require(mask.size == w * h) { "mask has ${mask.size} cells, expected ${w * h}" }
        val labels = IntArray(w * h)
        // A label per provisional run; at most half the cells can start a new one (a checkerboard of isolated cells).
        val parent = IntArray(w * h / 2 + 2)
        var next = 1
        fun find(a: Int): Int {
            var r = a
            while (parent[r] != r) r = parent[r]
            var c = a
            while (parent[c] != r) {
                val n = parent[c]
                parent[c] = r
                c = n
            }
            return r
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                if (!mask[i]) continue
                val left = if (x > 0) labels[i - 1] else 0
                val up = if (y > 0) labels[i - w] else 0
                when {
                    left == 0 && up == 0 -> {
                        parent[next] = next
                        labels[i] = next++
                    }
                    left != 0 && up != 0 -> {
                        val a = find(left)
                        val b = find(up)
                        // The smaller root wins, so labels stay in first-seen order after the flatten below.
                        if (a < b) parent[b] = a else if (b < a) parent[a] = b
                        labels[i] = min(a, b)
                    }
                    else -> labels[i] = max(left, up)
                }
            }
        }
        // Second pass: every provisional label becomes its root's final number, counted in the order the roots first appear.
        val finalOf = IntArray(next)
        var count = 0
        for (l in 1 until next) {
            val r = find(l)
            if (r == l) finalOf[l] = ++count
        }
        for (l in 1 until next) if (find(l) != l) finalOf[l] = finalOf[find(l)]
        val areas = IntArray(count + 1)
        val boxes = IntArray(4 * (count + 1))
        for (l in 1..count) {
            boxes[4 * l] = Int.MAX_VALUE
            boxes[4 * l + 1] = Int.MAX_VALUE
            boxes[4 * l + 2] = -1
            boxes[4 * l + 3] = -1
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                val p = labels[i]
                if (p == 0) continue
                val l = finalOf[p]
                labels[i] = l
                areas[l]++
                if (x < boxes[4 * l]) boxes[4 * l] = x
                if (y < boxes[4 * l + 1]) boxes[4 * l + 1] = y
                if (x > boxes[4 * l + 2]) boxes[4 * l + 2] = x
                if (y > boxes[4 * l + 3]) boxes[4 * l + 3] = y
            }
        }
        return Labeling(w, h, labels, count, areas, boxes)
    }
}

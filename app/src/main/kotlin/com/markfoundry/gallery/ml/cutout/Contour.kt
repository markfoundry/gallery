package com.markfoundry.gallery.ml.cutout

import kotlin.math.hypot

/**
 * The outline of a subject as vector lines, for the lift's thin outline: marching squares with linear interpolation on the alpha,
 * so the line runs through where the alpha crosses [level] (not along pixel stairs), then simplified. A vector keeps its width on the
 * screen however far the photo is zoomed, which a bitmap of the ring would not.
 */
object Contour {
    /**
     * Every closed line round the pixels of [alpha] ([w] x [h], 0 to 255) at [level] or more, as x0, y0, x1, y1 ... in pixels (a pixel's
     * centre is at +0.5), each loop without its first point repeated at the end. Outer edges and the edges of holes are separate loops.
     * Points closer than [tolerance] px to a straight line between their neighbours are dropped. A shape touching the frame is closed along it.
     */
    fun trace(alpha: ByteArray, w: Int, h: Int, level: Int = 128, tolerance: Float = 0.6f, cancelled: () -> Boolean = Matte.NEVER): List<FloatArray> {
        fun v(x: Int, y: Int): Int = if (x < 0 || y < 0 || x >= w || y >= h) 0 else alpha[y * w + x].toInt() and 0xFF
        val stride = w + 2
        // An edge between two pixels: horizontal (to the right of (x, y)) or vertical (below it), numbered so both fit one int.
        fun hEdge(x: Int, y: Int) = 2 * ((y + 1) * stride + x + 1)
        fun vEdge(x: Int, y: Int) = 2 * ((y + 1) * stride + x + 1) + 1
        val first = LinkedHashMap<Int, Int>()
        val second = HashMap<Int, Int>()
        fun link(a: Int, b: Int) {
            if (first.containsKey(a)) second[a] = b else first[a] = b
            if (first.containsKey(b)) second[b] = a else first[b] = a
        }
        for (cy in -1 until h) {
            throwIfCancelled(cancelled)
            for (cx in -1 until w) {
                val tl = v(cx, cy) >= level
                val tr = v(cx + 1, cy) >= level
                val br = v(cx + 1, cy + 1) >= level
                val bl = v(cx, cy + 1) >= level
                val kind = (if (tl) 8 else 0) or (if (tr) 4 else 0) or (if (br) 2 else 0) or (if (bl) 1 else 0)
                if (kind == 0 || kind == 15) continue
                val top = hEdge(cx, cy)
                val bottom = hEdge(cx, cy + 1)
                val left = vEdge(cx, cy)
                val right = vEdge(cx + 1, cy)
                when (kind) {
                    1, 14 -> link(left, bottom)
                    2, 13 -> link(bottom, right)
                    3, 12 -> link(left, right)
                    4, 11 -> link(top, right)
                    6, 9 -> link(top, bottom)
                    7, 8 -> link(top, left)
                    5, 10 -> {
                        // Two opposite corners in: the middle decides whether they are joined.
                        val centre = (v(cx, cy) + v(cx + 1, cy) + v(cx + 1, cy + 1) + v(cx, cy + 1)) / 4 >= level
                        if ((kind == 5) == centre) {
                            link(top, left)
                            link(bottom, right)
                        } else {
                            link(top, right)
                            link(left, bottom)
                        }
                    }
                }
            }
        }
        // Where the alpha crosses the level on an edge.
        fun point(edge: Int): Pair<Float, Float> {
            val cell = edge / 2
            val x = cell % stride - 1
            val y = cell / stride - 1
            return if (edge % 2 == 0) {
                val a = v(x, y)
                val b = v(x + 1, y)
                (x + (level - a).toFloat() / (b - a) + 0.5f) to (y + 0.5f)
            } else {
                val a = v(x, y)
                val b = v(x, y + 1)
                (x + 0.5f) to (y + (level - a).toFloat() / (b - a) + 0.5f)
            }
        }
        val seen = HashSet<Int>()
        val loops = ArrayList<FloatArray>()
        for (start in first.keys) {
            if (start in seen) continue
            throwIfCancelled(cancelled)
            val edges = ArrayList<Int>()
            var previous = -1
            var current = start
            while (current !in seen) {
                seen += current
                edges += current
                val a = first.getValue(current)
                val b = second[current] ?: a
                val next = if (a != previous) a else b
                previous = current
                current = next
            }
            val pts = FloatArray(edges.size * 2)
            for ((i, e) in edges.withIndex()) {
                val (px, py) = point(e)
                pts[2 * i] = px
                pts[2 * i + 1] = py
            }
            val simple = simplify(pts, tolerance)
            if (simple.size >= 6) loops += simple
        }
        return loops
    }

    /** A closed polyline with the points that lie within [tolerance] of a straight line between kept ones removed (Ramer, Douglas and Peucker, from the point farthest from the first). */
    fun simplify(points: FloatArray, tolerance: Float): FloatArray {
        val n = points.size / 2
        if (n <= 3) return points
        var far = 0
        var best = -1f
        for (i in 1 until n) {
            val d = hypot(points[2 * i] - points[0], points[2 * i + 1] - points[1])
            if (d > best) {
                best = d
                far = i
            }
        }
        val keep = BooleanArray(n)
        keep[0] = true
        keep[far] = true
        fun run(from: Int, to: Int) {
            // [from, to] on the ring, `to` after `from` (indices may wrap past n).
            val stack = ArrayDeque<IntArray>()
            stack.addLast(intArrayOf(from, to))
            while (stack.isNotEmpty()) {
                val (a, b) = stack.removeLast()
                if (b - a < 2) continue
                val ax = points[2 * (a % n)]
                val ay = points[2 * (a % n) + 1]
                val bx = points[2 * (b % n)]
                val by = points[2 * (b % n) + 1]
                var worst = -1f
                var at = -1
                for (i in a + 1 until b) {
                    val d = distanceToSegment(points[2 * (i % n)], points[2 * (i % n) + 1], ax, ay, bx, by)
                    if (d > worst) {
                        worst = d
                        at = i
                    }
                }
                if (worst > tolerance) {
                    keep[at % n] = true
                    stack.addLast(intArrayOf(a, at))
                    stack.addLast(intArrayOf(at, b))
                }
            }
        }
        run(0, far)
        run(far, n)
        val out = ArrayList<Float>()
        for (i in 0 until n) if (keep[i]) {
            out += points[2 * i]
            out += points[2 * i + 1]
        }
        return out.toFloatArray()
    }

    private fun distanceToSegment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        if (len2 == 0f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    /** The box of everything a viewer can see of [alpha]: every pixel at [Compositing.MIN_ALPHA] or more (the soft edge and the faint rim included, which [bounds] at its half-alpha default would cut). */
    fun visibleBounds(alpha: ByteArray, w: Int, h: Int): PixelRect? = bounds(alpha, w, h, Compositing.MIN_ALPHA)

    /** The smallest rectangle holding every pixel of [alpha] at [level] or more, or null when there is none. Right and bottom are exclusive. */
    fun bounds(alpha: ByteArray, w: Int, h: Int, level: Int = 128): PixelRect? {
        var left = w
        var top = h
        var right = -1
        var bottom = -1
        for (y in 0 until h) {
            for (x in 0 until w) {
                if ((alpha[y * w + x].toInt() and 0xFF) < level) continue
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
            }
        }
        return if (right < 0) null else PixelRect(left, top, right + 1, bottom + 1)
    }

    /** True when every point of [loop] is within [tolerance] of [other] (used by the tests). */
    internal fun within(loop: FloatArray, other: FloatArray, tolerance: Float): Boolean {
        val n = other.size / 2
        for (i in 0 until loop.size / 2) {
            var best = Float.MAX_VALUE
            for (j in 0 until n) {
                val d = distanceToSegment(loop[2 * i], loop[2 * i + 1], other[2 * j], other[2 * j + 1], other[2 * ((j + 1) % n)], other[2 * ((j + 1) % n) + 1])
                if (d < best) best = d
            }
            if (best > tolerance) return false
        }
        return true
    }
}

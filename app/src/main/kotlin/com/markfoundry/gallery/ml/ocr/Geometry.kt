package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.Pt
import kotlin.math.hypot

/** The small amount of plane geometry DB box extraction needs, without OpenCV: convex hull and minimum-area rectangle. */
object Geometry {
    /** [width] along the unit axis ([ux], [uy]), [height] along its left normal; both may be 0. */
    class MinRect(val centre: Pt, val ux: Float, val uy: Float, val width: Float, val height: Float) {
        val shortSide: Float get() = minOf(width, height)

        fun corners(): List<Pt> {
            val vx = -uy
            val vy = ux
            val hw = width / 2f
            val hh = height / 2f
            return listOf(
                Pt(centre.x - ux * hw - vx * hh, centre.y - uy * hw - vy * hh),
                Pt(centre.x + ux * hw - vx * hh, centre.y + uy * hw - vy * hh),
                Pt(centre.x + ux * hw + vx * hh, centre.y + uy * hw + vy * hh),
                Pt(centre.x - ux * hw + vx * hh, centre.y - uy * hw + vy * hh),
            )
        }
    }

    /** Andrew's monotone chain: the hull's corners, without repeats or collinear points. */
    fun convexHull(points: List<Pt>): List<Pt> {
        val sorted = points.distinct().sortedWith(compareBy<Pt> { it.x }.thenBy { it.y })
        if (sorted.size <= 2) return sorted
        fun cross(o: Pt, a: Pt, b: Pt) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
        val lower = ArrayList<Pt>()
        for (p in sorted) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0f) lower.removeAt(lower.size - 1)
            lower += p
        }
        val upper = ArrayList<Pt>()
        for (p in sorted.asReversed()) {
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0f) upper.removeAt(upper.size - 1)
            upper += p
        }
        lower.removeAt(lower.size - 1)
        upper.removeAt(upper.size - 1)
        return lower + upper
    }

    /** The smallest rectangle round [points] (OpenCV's `minAreaRect`): one side of it lies along an edge of the hull. */
    fun minAreaRect(points: List<Pt>): MinRect {
        val hull = convexHull(points)
        if (hull.isEmpty()) return MinRect(Pt(0f, 0f), 1f, 0f, 0f, 0f)
        if (hull.size == 1) return MinRect(hull[0], 1f, 0f, 0f, 0f)
        if (hull.size == 2) {
            val a = hull[0]
            val b = hull[1]
            val len = hypot(b.x - a.x, b.y - a.y)
            return MinRect(Pt((a.x + b.x) / 2f, (a.y + b.y) / 2f), (b.x - a.x) / len, (b.y - a.y) / len, len, 0f)
        }
        var best: MinRect? = null
        var bestArea = Float.MAX_VALUE
        for (i in hull.indices) {
            val a = hull[i]
            val b = hull[(i + 1) % hull.size]
            val len = hypot(b.x - a.x, b.y - a.y)
            if (len == 0f) continue
            val ux = (b.x - a.x) / len
            val uy = (b.y - a.y) / len
            var minU = Float.MAX_VALUE
            var maxU = -Float.MAX_VALUE
            var minV = Float.MAX_VALUE
            var maxV = -Float.MAX_VALUE
            for (p in hull) {
                val u = p.x * ux + p.y * uy
                val v = -p.x * uy + p.y * ux
                if (u < minU) minU = u
                if (u > maxU) maxU = u
                if (v < minV) minV = v
                if (v > maxV) maxV = v
            }
            val w = maxU - minU
            val h = maxV - minV
            val area = w * h
            if (area < bestArea) {
                bestArea = area
                val cu = (minU + maxU) / 2f
                val cv = (minV + maxV) / 2f
                best = MinRect(Pt(ux * cu - uy * cv, uy * cu + ux * cv), ux, uy, w, h)
            }
        }
        return best ?: MinRect(hull[0], 1f, 0f, 0f, 0f)
    }

    /**
     * Four corners in PaddleOCR's order (`get_mini_boxes`): by x, the two left ones then the two right ones; of each pair
     * the higher is the top. Top left, top right, bottom right, bottom left.
     */
    fun orderCorners(corners: List<Pt>): Quad {
        require(corners.size == 4) { "a quad has four corners" }
        val byX = corners.sortedBy { it.x }
        val (tl, bl) = if (byX[1].y > byX[0].y) byX[0] to byX[1] else byX[1] to byX[0]
        val (tr, br) = if (byX[3].y > byX[2].y) byX[2] to byX[3] else byX[3] to byX[2]
        return Quad(tl, tr, br, bl)
    }
}

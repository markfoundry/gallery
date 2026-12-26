package com.markfoundry.gallery.ml.cutout

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Which part of the model's answer a press means. The answer is a 320 x 320 grid stretched over the photo, so a cell is not
 * square in the photo (a 4:3 photo makes it wider than tall): distances are measured in the photo's own unit, never in cells.
 */
object SubjectPicker {
    /** The matte's "inside the subject" line. */
    const val THRESHOLD = 0.5f

    /** A part smaller than this share of the picture is a speck and never a subject: taste (0.3%), not measured. */
    const val MIN_SHARE = 0.003f

    fun mask(matte: FloatArray, threshold: Float = THRESHOLD): BooleanArray = BooleanArray(matte.size) { matte[it] >= threshold }

    /** The parts big enough to be a subject, by label (index 0 is always false). */
    fun keepers(lab: Labeling): BooleanArray {
        val minArea = lab.width.toFloat() * lab.height * MIN_SHARE
        return BooleanArray(lab.count + 1) { it > 0 && lab.area(it) >= minArea }
    }

    /** The biggest part that is not a speck (the first of equals), or null. What "lift subject" picks without a point (TalkBack). */
    fun largest(lab: Labeling): Int? {
        val keep = keepers(lab)
        var best = 0
        for (l in 1..lab.count) if (keep[l] && (best == 0 || lab.area(l) > lab.area(best))) best = l
        return best.takeIf { it > 0 }
    }

    /**
     * The part under a press at ([x], [y]) in cells (0 to the grid's width and height). One cell measures [cellW] x [cellH] in
     * whatever unit [slop] is in (the photo's pixels, or a fraction of its long side). The part nearest the press within [slop]
     * wins (a press inside a part is at distance 0, so that part); else null. A part under [MIN_SHARE] counts only when the press is on it. Equally near parts: the bigger, then the lower label.
     */
    fun choose(lab: Labeling, x: Float, y: Float, cellW: Float, cellH: Float, slop: Float): Int? {
        if (lab.count == 0 || cellW <= 0f || cellH <= 0f) return null
        val keep = keepers(lab)
        val w = lab.width
        val h = lab.height
        val cx = floor(x).toInt().coerceIn(0, w - 1)
        val cy = floor(y).toInt().coerceIn(0, h - 1)
        val rx = ceil(slop / cellW).toInt() + 1
        val ry = ceil(slop / cellH).toInt() + 1
        var best = 0
        var bestDist = Float.MAX_VALUE
        for (yy in max(0, cy - ry)..min(h - 1, cy + ry)) {
            for (xx in max(0, cx - rx)..min(w - 1, cx + rx)) {
                val l = lab.labels[yy * w + xx]
                // A speck is never picked by being near; it is when the finger is on it (a small thing, zoomed in on).
                if (l == 0 || (!keep[l] && !(xx == cx && yy == cy))) continue
                // The press to the nearest point of this cell, in the photo's unit.
                val dx = max(max(xx - x, x - (xx + 1)), 0f) * cellW
                val dy = max(max(yy - y, y - (yy + 1)), 0f) * cellH
                val d = sqrt(dx * dx + dy * dy)
                if (d > slop) continue
                val closer = d < bestDist - TIE
                val tied = !closer && d <= bestDist + TIE
                if (best == 0 || closer || (tied && (lab.area(l) > lab.area(best) || (lab.area(l) == lab.area(best) && l < best)))) {
                    best = l
                    bestDist = min(bestDist, d)
                }
            }
        }
        return best.takeIf { it > 0 }
    }

    /**
     * A point that is on part [label]: the middle of the cell of the part nearest the centre of its box, as fractions of the picture
     * (a press there picks the part again, whatever shape it has: the centre of a ring or a C is not on it).
     */
    fun anchor(lab: Labeling, label: Int): PressPoint? {
        if (label <= 0 || label > lab.count) return null
        val box = lab.box(label)
        val cx = (box.left + box.right) / 2f
        val cy = (box.top + box.bottom) / 2f
        var best = -1
        var bestD = Float.MAX_VALUE
        for (y in box.top until box.bottom) {
            for (x in box.left until box.right) {
                if (lab.labels[y * lab.width + x] != label) continue
                val dx = x + 0.5f - cx
                val dy = y + 0.5f - cy
                val d = dx * dx + dy * dy
                if (d < bestD) {
                    bestD = d
                    best = y * lab.width + x
                }
            }
        }
        if (best < 0) return null
        return PressPoint(((best % lab.width) + 0.5f) / lab.width, ((best / lab.width) + 0.5f) / lab.height, 0f)
    }

    private const val TIE = 1e-4f
}

package com.markfoundry.gallery.ml.cutout

import kotlin.math.min

/** Grow and shrink a mask by a square window of radius r (so (2r + 1) cells across). Cells outside the picture are ignored, so a subject that touches the frame is not eaten from there. */
object Morphology {
    /** Every cell with a set cell within [r] (in both directions). */
    fun dilate(mask: BooleanArray, w: Int, h: Int, r: Int, cancelled: () -> Boolean = Matte.NEVER): BooleanArray {
        if (r <= 0) return mask.copyOf()
        val rows = BooleanArray(w * h)
        for (y in 0 until h) {
            throwIfCancelled(cancelled)
            val base = y * w
            var count = 0
            for (x in 0..min(w - 1, r)) if (mask[base + x]) count++
            for (x in 0 until w) {
                rows[base + x] = count > 0
                val enter = x + r + 1
                val leave = x - r
                if (enter < w && mask[base + enter]) count++
                if (leave >= 0 && mask[base + leave]) count--
            }
        }
        val out = BooleanArray(w * h)
        for (x in 0 until w) {
            throwIfCancelled(cancelled)
            var count = 0
            for (y in 0..min(h - 1, r)) if (rows[y * w + x]) count++
            for (y in 0 until h) {
                out[y * w + x] = count > 0
                val enter = y + r + 1
                val leave = y - r
                if (enter < h && rows[enter * w + x]) count++
                if (leave >= 0 && rows[leave * w + x]) count--
            }
        }
        return out
    }

    /** Every set cell whose whole window (inside the picture) is set. */
    fun erode(mask: BooleanArray, w: Int, h: Int, r: Int, cancelled: () -> Boolean = Matte.NEVER): BooleanArray {
        if (r <= 0) return mask.copyOf()
        val inverse = BooleanArray(mask.size) { !mask[it] }
        val grown = dilate(inverse, w, h, r, cancelled)
        return BooleanArray(mask.size) { !grown[it] }
    }
}

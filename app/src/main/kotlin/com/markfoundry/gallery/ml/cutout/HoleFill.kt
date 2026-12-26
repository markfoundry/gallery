package com.markfoundry.gallery.ml.cutout

/**
 * Closes the small pockets inside a subject's mask (a speck of background the model left in a face or a coat) and keeps the
 * big ones (the gap of a mug handle, the space between an arm and the body).
 */
object HoleFill {
    /** A pocket is filled when it is at most this share of the subject's area: taste (0.2%), not measured. */
    const val MAX_SHARE = 0.002f

    /**
     * A copy of [mask] with every background pocket that does not touch the picture's edge and holds at most [maxShare] of the
     * mask's own area filled in. Pockets are 4-connected background parts, so a diagonal gap counts as closed.
     */
    fun fill(mask: BooleanArray, w: Int, h: Int, maxShare: Float = MAX_SHARE): BooleanArray {
        val out = mask.copyOf()
        var area = 0
        for (m in mask) if (m) area++
        if (area == 0) return out
        val limit = area * maxShare
        val pockets = ConnectedComponents.label(BooleanArray(mask.size) { !mask[it] }, w, h)
        val fill = BooleanArray(pockets.count + 1)
        for (l in 1..pockets.count) fill[l] = !pockets.touchesEdge(l) && pockets.area(l) <= limit
        for (i in out.indices) if (!out[i] && fill[pockets.labels[i]]) out[i] = true
        return out
    }
}

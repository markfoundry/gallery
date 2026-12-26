package com.markfoundry.gallery.ml.cutout

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Pass 2 of the lift: the model runs again on a crop around the picked subject, so a small one fills its 320 x 320 input
 * instead of a few cells of it. This is the crop and the rule for when it is worth doing.
 */
object CropPlan {
    /** The crop reaches this share of the subject's box beyond it on every side: the owner's 12%. */
    const val MARGIN = 0.12f

    /**
     * A crop is never narrower or shorter than this share of the photo's side: the model needs some surroundings to tell a
     * subject from its background, and a crop of a few cells is mostly guesswork. Taste, not measured.
     */
    const val MIN_SIDE_SHARE = 0.15f

    /** A crop that already holds this share of the photo's area gives the model nearly what it saw in pass 1: skipped. Taste, not measured. */
    const val SKIP_AREA_SHARE = 0.8f

    /**
     * The crop, in photo pixels, around [box] (cells of the [grid] x [grid] matte, which is stretched over the whole photo, one
     * axis at a time): the box grown by [margin] of its own size on each side, at least [minSideShare] of the photo's side
     * across (grown about its centre), and moved or cut so it stays inside the photo. Never empty.
     */
    fun around(
        box: PixelRect,
        grid: Int,
        photoW: Int,
        photoH: Int,
        margin: Float = MARGIN,
        minSideShare: Float = MIN_SIDE_SHARE,
    ): PixelRect {
        val sx = photoW.toDouble() / grid
        val sy = photoH.toDouble() / grid
        val x = span(box.left * sx, box.right * sx, margin, minSideShare.toDouble() * photoW, photoW)
        val y = span(box.top * sy, box.bottom * sy, margin, minSideShare.toDouble() * photoH, photoH)
        return PixelRect(x.first, y.first, x.second, y.second)
    }

    private const val EPS = 1e-4

    /** One axis: [from] to [to] grown by [margin] of its length and to at least [minLength], kept inside 0 to [limit]. */
    private fun span(from: Double, to: Double, margin: Float, minLength: Double, limit: Int): Pair<Int, Int> {
        val centre = (from + to) / 2
        val length = min(limit.toDouble(), max((to - from) * (1 + 2 * margin), minLength))
        val start = (centre - length / 2).coerceIn(0.0, limit - length)
        // A hair of tolerance: a margin written as a float must not push a whole pixel in.
        val a = floor(start + EPS).toInt().coerceIn(0, limit - 1)
        val b = ceil(start + length - EPS).toInt().coerceIn(a + 1, limit)
        return a to b
    }

    /** Whether the crop is small enough for pass 2 to add anything. */
    fun worthIt(crop: PixelRect, photoW: Int, photoH: Int): Boolean =
        crop.width.toLong() * crop.height < SKIP_AREA_SHARE * photoW.toLong() * photoH
}

/** What pass 2 found, and whether it is trusted. */
class Pass2Verdict(
    val accepted: Boolean,
    /** How well pass 2's biggest part matches the part pass 1 picked (0 to 1). */
    val iou: Float,
    val labeling: Labeling,
    /** Pass 2's biggest part (0 when it found none). */
    val label: Int,
)

/** The rule that decides whether pass 2's answer replaces pass 1's for the crop. */
object Pass2Gate {
    /** Pass 2's biggest part must overlap pass 1's picked part by at least this much (intersection over union): the owner's 0.6. */
    const val MIN_IOU = 0.6f

    /** Intersection over union of two masks of the same size; 0 when both are empty. */
    fun iou(a: BooleanArray, b: BooleanArray): Float {
        require(a.size == b.size) { "masks differ in size: ${a.size} and ${b.size}" }
        var both = 0
        var either = 0
        for (i in a.indices) {
            if (a[i] && b[i]) both++
            if (a[i] || b[i]) either++
        }
        return if (either == 0) 0f else both.toFloat() / either
    }

    /**
     * Pass 1's picked part ([pass1Pick] on the [grid] x [grid] grid over the whole photo) as seen on the crop's own grid
     * ([cropGrid] cells across, laid over [crop] of the [photoW] x [photoH] photo), so the two answers can be compared cell by cell.
     */
    fun pass1InCrop(pass1Pick: BooleanArray, grid: Int, photoW: Int, photoH: Int, crop: PixelRect, cropGrid: Int): BooleanArray {
        val out = BooleanArray(cropGrid * cropGrid)
        for (j in 0 until cropGrid) {
            val py = crop.top + (j + 0.5) * crop.height / cropGrid
            val gy = floor(py / photoH * grid).toInt().coerceIn(0, grid - 1)
            for (i in 0 until cropGrid) {
                val px = crop.left + (i + 0.5) * crop.width / cropGrid
                val gx = floor(px / photoW * grid).toInt().coerceIn(0, grid - 1)
                out[j * cropGrid + i] = pass1Pick[gy * grid + gx]
            }
        }
        return out
    }

    /** Judges pass 2's [matte] (on the crop's grid) against pass 1's picked part. */
    fun judge(pass1Pick: BooleanArray, grid: Int, photoW: Int, photoH: Int, crop: PixelRect, matte: FloatArray, cropGrid: Int): Pass2Verdict {
        val lab = ConnectedComponents.label(SubjectPicker.mask(matte), cropGrid, cropGrid)
        var biggest = 0
        for (l in 1..lab.count) if (biggest == 0 || lab.area(l) > lab.area(biggest)) biggest = l
        if (biggest == 0) return Pass2Verdict(false, 0f, lab, 0)
        val overlap = iou(pass1InCrop(pass1Pick, grid, photoW, photoH, crop, cropGrid), lab.maskOf(biggest))
        return Pass2Verdict(overlap >= MIN_IOU, overlap, lab, biggest)
    }
}

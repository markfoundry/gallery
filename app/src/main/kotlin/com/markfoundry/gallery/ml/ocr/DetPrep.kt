package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.ArgbImage
import com.markfoundry.gallery.ml.ImageOps
import kotlin.math.max

/** The size the detector is given: both sides multiples of 32. */
data class DetPlan(val dstWidth: Int, val dstHeight: Int)

/** Detector input, as PaddleOCR's `DetResizeForTest` and `NormalizeImage` make it (docs/LIVE-TEXT.md). */
object DetPrep {
    // ImageNet mean and std. PaddleOCR reads photos with OpenCV (BGR) and applies these by channel index, so channel 0 is blue.
    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    /**
     * Shrinks a photo whose long side is over [maxSide] to it (never enlarges), then rounds each side to the nearest
     * multiple of 32, at least 32 (Python's `round`: halves go to the even neighbour, which [kotlin.math.round] does too).
     */
    fun plan(width: Int, height: Int, maxSide: Int = OcrTuning.DET_MAX_SIDE): DetPlan {
        val longSide = max(width, height)
        val ratio = if (longSide > maxSide) maxSide.toDouble() / longSide else 1.0
        fun side(v: Int): Int = max(kotlin.math.round((v * ratio).toInt() / 32.0).toInt() * 32, 32)
        return DetPlan(side(width), side(height))
    }

    /** How many floats [tensor] fills for [plan]. */
    fun size(plan: DetPlan): Int = 3 * plan.dstWidth * plan.dstHeight

    /**
     * NCHW floats, 1 x 3 x H x W: the photo resized to [plan], channels B, G, R, `(v / 255 - mean) / std`. Every element is
     * written, so [into] (exactly [size] long, say from a pool) need not be cleared; null makes a new array.
     */
    fun tensor(image: ArgbImage, plan: DetPlan, into: FloatArray? = null): FloatArray {
        val resized = ImageOps.resize(image, plan.dstWidth, plan.dstHeight)
        val n = plan.dstWidth * plan.dstHeight
        val out = into ?: FloatArray(3 * n)
        require(out.size == 3 * n) { "DetPrep.tensor: the array is ${out.size} floats, the plan needs ${3 * n}" }
        val px = resized.pixels
        val scale0 = 1f / (255f * STD[0])
        val scale1 = 1f / (255f * STD[1])
        val scale2 = 1f / (255f * STD[2])
        val off0 = MEAN[0] / STD[0]
        val off1 = MEAN[1] / STD[1]
        val off2 = MEAN[2] / STD[2]
        for (i in 0 until n) {
            val p = px[i]
            out[i] = (p and 0xFF) * scale0 - off0
            out[n + i] = ((p shr 8) and 0xFF) * scale1 - off1
            out[2 * n + i] = ((p shr 16) and 0xFF) * scale2 - off2
        }
        return out
    }
}

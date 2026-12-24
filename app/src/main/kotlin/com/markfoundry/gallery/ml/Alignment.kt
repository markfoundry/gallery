package com.markfoundry.gallery.ml

import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * A 2D similarity transform (rotation, uniform scale, translation, no reflection):
 * x' = a*x - b*y + tx, y' = b*x + a*y + ty.
 */
data class Similarity(val a: Float, val b: Float, val tx: Float, val ty: Float) {
    val scale: Float get() = sqrt(a * a + b * b)
    val rotationRadians: Float get() = atan2(b, a)

    fun apply(p: Pt) = Pt(a * p.x - b * p.y + tx, b * p.x + a * p.y + ty)

    fun inverse(): Similarity {
        val d = a * a + b * b
        require(d > 0f) { "Similarity.inverse: degenerate transform" }
        val ia = a / d
        val ib = -b / d
        // x = ia*x' - ib*y' + itx, solving with the translation removed first.
        return Similarity(ia, ib, -(ia * tx - ib * ty), -(ib * tx + ia * ty))
    }

    companion object {
        val IDENTITY = Similarity(1f, 0f, 0f, 0f)
    }
}

object Alignment {
    /**
     * Where the five landmarks go in the 112 x 112 crop: the ArcFace template that OpenCV's
     * `FaceRecognizerSF::alignCrop` uses for SFace. UNVERIFIED against the current OpenCV source (copied
     * from memory of `face_recognize.cpp`); docs/models.md tracks it. Order matches [Landmarks].
     */
    val TEMPLATE_112: List<Pt> = listOf(
        Pt(38.2946f, 51.6963f),
        Pt(73.5318f, 51.5014f),
        Pt(56.0252f, 71.7366f),
        Pt(41.5493f, 92.3655f),
        Pt(70.7299f, 92.2041f),
    )

    /**
     * The least-squares similarity that maps [src] onto [dst] (same as Umeyama's method in 2D, which
     * OpenCV uses for the crop). Needs at least two distinct points.
     */
    fun estimate(src: List<Pt>, dst: List<Pt>): Similarity {
        require(src.size == dst.size && src.size >= 2) { "Alignment.estimate: need matching point lists" }
        val n = src.size
        var sx = 0.0; var sy = 0.0; var dx = 0.0; var dy = 0.0
        for (i in 0 until n) {
            sx += src[i].x; sy += src[i].y; dx += dst[i].x; dy += dst[i].y
        }
        sx /= n; sy /= n; dx /= n; dy /= n
        var num1 = 0.0; var num2 = 0.0; var den = 0.0
        for (i in 0 until n) {
            val x = src[i].x - sx
            val y = src[i].y - sy
            val u = dst[i].x - dx
            val v = dst[i].y - dy
            num1 += x * u + y * v
            num2 += x * v - y * u
            den += x * x + y * y
        }
        require(den > 1e-9) { "Alignment.estimate: source points coincide" }
        val a = num1 / den
        val b = num2 / den
        val tx = dx - (a * sx - b * sy)
        val ty = dy - (b * sx + a * sy)
        return Similarity(a.toFloat(), b.toFloat(), tx.toFloat(), ty.toFloat())
    }

    /** The transform from a face's landmarks (image pixels) to the [ALIGNED_SIZE] crop. */
    fun toCrop(landmarks: Landmarks): Similarity = estimate(landmarks.toList(), TEMPLATE_112)

    /**
     * Warps [src] by [t] (source pixels to output pixels) into a [outW] x [outH] image, sampling
     * bilinearly. Outside the source is black, as OpenCV's warpAffine does by default.
     */
    fun warp(src: ArgbImage, t: Similarity, outW: Int = ALIGNED_SIZE, outH: Int = ALIGNED_SIZE): ArgbImage {
        val inv = t.inverse()
        val out = IntArray(outW * outH)
        for (y in 0 until outH) {
            for (x in 0 until outW) {
                val p = inv.apply(Pt(x.toFloat(), y.toFloat()))
                out[y * outW + x] = sample(src, p.x, p.y)
            }
        }
        return ArgbImage(outW, outH, out)
    }

    /** One detected face, aligned into the embedder's crop. */
    fun alignedCrop(src: ArgbImage, face: DetectedFace): ArgbImage = warp(src, toCrop(face.landmarks))

    internal fun sample(img: ArgbImage, fx: Float, fy: Float): Int {
        val x0 = floor(fx).toInt()
        val y0 = floor(fy).toInt()
        val wx = fx - x0
        val wy = fy - y0
        val p00 = px(img, x0, y0)
        val p10 = px(img, x0 + 1, y0)
        val p01 = px(img, x0, y0 + 1)
        val p11 = px(img, x0 + 1, y0 + 1)
        var outPx = 0xFF shl 24
        for (shift in intArrayOf(16, 8, 0)) {
            val c00 = (p00 shr shift) and 0xFF
            val c10 = (p10 shr shift) and 0xFF
            val c01 = (p01 shr shift) and 0xFF
            val c11 = (p11 shr shift) and 0xFF
            val top = c00 + (c10 - c00) * wx
            val bottom = c01 + (c11 - c01) * wx
            val v = (top + (bottom - top) * wy + 0.5f).toInt().coerceIn(0, 255)
            outPx = outPx or (v shl shift)
        }
        return outPx
    }

    private fun px(img: ArgbImage, x: Int, y: Int): Int =
        if (x < 0 || y < 0 || x >= img.width || y >= img.height) 0 else img.pixels[y * img.width + x]
}

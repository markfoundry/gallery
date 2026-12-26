package com.markfoundry.gallery.ml.cutout

import kotlin.math.max
import kotlin.math.min

/** Mean over a square window of radius r (clamped to the picture, so the edges average what is there), as two running-sum passes. */
internal object BoxFilter {
    /** [dst] = the mean of [src] over every window; [tmp] is scratch of the same size; [column] is scratch of [w] doubles. All of them distinct. */
    fun mean(src: FloatArray, dst: FloatArray, tmp: FloatArray, column: DoubleArray, w: Int, h: Int, r: Int) {
        for (y in 0 until h) {
            val base = y * w
            var sum = 0.0
            for (x in 0..min(w - 1, r)) sum += src[base + x]
            for (x in 0 until w) {
                val lo = max(0, x - r)
                val hi = min(w - 1, x + r)
                tmp[base + x] = (sum / (hi - lo + 1)).toFloat()
                if (x + r + 1 < w) sum += src[base + x + r + 1]
                if (x - r >= 0) sum -= src[base + x - r]
            }
        }
        java.util.Arrays.fill(column, 0, w, 0.0)
        for (y in 0..min(h - 1, r)) {
            val base = y * w
            for (x in 0 until w) column[x] += tmp[base + x]
        }
        for (y in 0 until h) {
            val lo = max(0, y - r)
            val hi = min(h - 1, y + r)
            val inv = 1.0 / (hi - lo + 1)
            val base = y * w
            for (x in 0 until w) dst[base + x] = (column[x] * inv).toFloat()
            if (y + r + 1 < h) {
                val enter = (y + r + 1) * w
                for (x in 0 until w) column[x] += tmp[enter + x]
            }
            if (y - r >= 0) {
                val leave = (y - r) * w
                for (x in 0 until w) column[x] -= tmp[leave + x]
            }
        }
    }
}

/**
 * The guided filter of He, Sun and Tang with a colour guide: filters the matte [p] so that its edges follow the edges of the
 * photo, which is what a stretched 320 x 320 answer lacks. In each window the matte is modelled as a linear function of the
 * photo's colour, a . I + b; [radius] is the window's radius and [eps] how much colour variance counts as an edge (the guide is
 * 0 to 1 per channel). Scratch planes are made once for pictures up to [maxW] x [maxH], so a loop over tiles allocates nothing.
 */
class GuidedFilter(private val maxW: Int, private val maxH: Int, private val radius: Int, private val eps: Float = EdgeRefiner.EPS) {
    private val n = maxW * maxH
    private val tmp = FloatArray(n)
    private val column = DoubleArray(maxW)
    private val prod = FloatArray(n)
    private val meanI = Array(3) { FloatArray(n) }
    private val meanP = FloatArray(n)
    private val corrIp = Array(3) { FloatArray(n) }
    private val corrII = Array(6) { FloatArray(n) }

    /**
     * [out] = the filtered [p] for the [w] x [h] picture whose colour planes are [r], [g], [b] (0 to 1). Every array holds at
     * least [w] x [h] values; [out] must not be one of the inputs.
     */
    fun filter(w: Int, h: Int, r: FloatArray, g: FloatArray, b: FloatArray, p: FloatArray, out: FloatArray) {
        require(w <= maxW && h <= maxH) { "$w x $h does not fit $maxW x $maxH" }
        val size = w * h
        val guide = arrayOf(r, g, b)
        fun box(src: FloatArray, dst: FloatArray) = BoxFilter.mean(src, dst, tmp, column, w, h, radius)
        for (c in 0 until 3) box(guide[c], meanI[c])
        box(p, meanP)
        for (c in 0 until 3) {
            for (i in 0 until size) prod[i] = guide[c][i] * p[i]
            box(prod, corrIp[c])
        }
        var k = 0
        for (c in 0 until 3) {
            for (d in c until 3) {
                for (i in 0 until size) prod[i] = guide[c][i] * guide[d][i]
                box(prod, corrII[k++])
            }
        }
        // Per pixel: a = (var(I) + eps U)^-1 cov(I, p), b = mean(p) - a . mean(I). a goes over corrIp and b over meanP.
        for (i in 0 until size) {
            val m0 = meanI[0][i]
            val m1 = meanI[1][i]
            val m2 = meanI[2][i]
            val mp = meanP[i]
            val v00 = corrII[0][i] - m0 * m0 + eps
            val v01 = corrII[1][i] - m0 * m1
            val v02 = corrII[2][i] - m0 * m2
            val v11 = corrII[3][i] - m1 * m1 + eps
            val v12 = corrII[4][i] - m1 * m2
            val v22 = corrII[5][i] - m2 * m2 + eps
            val c0 = corrIp[0][i] - m0 * mp
            val c1 = corrIp[1][i] - m1 * mp
            val c2 = corrIp[2][i] - m2 * mp
            val i00 = v11 * v22 - v12 * v12
            val i01 = v02 * v12 - v01 * v22
            val i02 = v01 * v12 - v02 * v11
            val i11 = v00 * v22 - v02 * v02
            val i12 = v01 * v02 - v00 * v12
            val i22 = v00 * v11 - v01 * v01
            val det = v00 * i00 + v01 * i01 + v02 * i02
            val inv = 1f / det
            val a0 = (i00 * c0 + i01 * c1 + i02 * c2) * inv
            val a1 = (i01 * c0 + i11 * c1 + i12 * c2) * inv
            val a2 = (i02 * c0 + i12 * c1 + i22 * c2) * inv
            corrIp[0][i] = a0
            corrIp[1][i] = a1
            corrIp[2][i] = a2
            meanP[i] = mp - a0 * m0 - a1 * m1 - a2 * m2
        }
        // The mean of a and b over each window (into the planes no longer needed), then q = mean(a) . I + mean(b).
        for (c in 0 until 3) box(corrIp[c], meanI[c])
        box(meanP, corrII[0])
        for (i in 0 until size) out[i] = meanI[0][i] * r[i] + meanI[1][i] * g[i] + meanI[2][i] * b[i] + corrII[0][i]
    }

    companion object {
        /** The bytes of scratch a filter for [w] x [h] holds: 15 planes of floats, one tmp, and a column of doubles. */
        fun scratchBytes(w: Int, h: Int): Long = (w.toLong() * h * (3 + 1 + 3 + 6 + 2) + w * 2L) * 4
    }
}

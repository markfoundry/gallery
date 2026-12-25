package com.markfoundry.gallery.ml.cutout

import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Throws when [cancelled] says so. The long loops below call it once per row or column, so a newer request stops an older one at once. */
internal fun throwIfCancelled(cancelled: () -> Boolean) {
    if (cancelled()) throw CancellationException("Cut out cancelled")
}

/** Turning the model's raw answer into an alpha channel at the photo's size. All pure, all on plain arrays. */
object Matte {
    /** [raw] stretched so its smallest value is 0 and its largest 1. A flat answer (nothing stands out) becomes all 0. */
    fun minMax(raw: FloatArray): FloatArray {
        var lo = Float.POSITIVE_INFINITY
        var hi = Float.NEGATIVE_INFINITY
        for (v in raw) {
            if (v < lo) lo = v
            if (v > hi) hi = v
        }
        val range = hi - lo
        if (raw.isEmpty() || !(range > 0f) || !range.isFinite()) return FloatArray(raw.size)
        return FloatArray(raw.size) { (raw[it] - lo) / range }
    }

    /**
     * A [srcW] x [srcH] matte (0 to 1) as [dstW] x [dstH] alpha bytes, bilinear with half-pixel centres and the edges
     * clamped, so a constant stays constant and the picture does not shift.
     */
    fun resizeToAlpha(matte: FloatArray, srcW: Int, srcH: Int, dstW: Int, dstH: Int, cancelled: () -> Boolean = NEVER): ByteArray {
        val out = ByteArray(dstW * dstH)
        val sx = srcW.toDouble() / dstW
        val sy = srcH.toDouble() / dstH
        val x0 = IntArray(dstW)
        val x1 = IntArray(dstW)
        val fx = FloatArray(dstW)
        for (x in 0 until dstW) {
            val p = ((x + 0.5) * sx - 0.5).coerceIn(0.0, (srcW - 1).toDouble())
            val i = floor(p).toInt()
            x0[x] = i
            x1[x] = min(srcW - 1, i + 1)
            fx[x] = (p - i).toFloat()
        }
        for (y in 0 until dstH) {
            throwIfCancelled(cancelled)
            val p = ((y + 0.5) * sy - 0.5).coerceIn(0.0, (srcH - 1).toDouble())
            val j = floor(p).toInt()
            val j1 = min(srcH - 1, j + 1)
            val fy = (p - j).toFloat()
            val top = j * srcW
            val bottom = j1 * srcW
            val row = y * dstW
            for (x in 0 until dstW) {
                val a = matte[top + x0[x]] * (1f - fx[x]) + matte[top + x1[x]] * fx[x]
                val b = matte[bottom + x0[x]] * (1f - fx[x]) + matte[bottom + x1[x]] * fx[x]
                out[row + x] = ((a * (1f - fy) + b * fy) * 255f).roundToInt().coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    /** "Soften edge" 0 to 1 as a blur radius in pixels: up to 0.6% of the long side (24 px on a 4000 px photo). */
    fun featherRadius(amount: Float, width: Int, height: Int): Int {
        val a = if (amount.isNaN()) 0f else amount.coerceIn(0f, 1f)
        return (a * max(width, height) * MAX_FEATHER_SHARE).roundToInt()
    }

    /** A box blur of radius [radius] over the alpha, rows then columns, edges clamped. Radius 0 returns [alpha] itself, no copy. */
    fun feather(alpha: ByteArray, w: Int, h: Int, radius: Int, cancelled: () -> Boolean = NEVER): ByteArray {
        throwIfCancelled(cancelled)
        if (radius <= 0 || alpha.isEmpty()) return alpha
        val tmp = ByteArray(alpha.size)
        blurRows(alpha, tmp, w, h, radius, cancelled)
        // Columns: blur the transposed picture's rows by walking columns with a stride.
        val out = ByteArray(alpha.size)
        blurColumns(tmp, out, w, h, radius, cancelled)
        return out
    }

    private fun blurRows(src: ByteArray, dst: ByteArray, w: Int, h: Int, r: Int, cancelled: () -> Boolean) {
        val window = 2 * r + 1
        for (y in 0 until h) {
            throwIfCancelled(cancelled)
            val base = y * w
            var sum = 0
            for (k in -r..r) sum += src[base + k.coerceIn(0, w - 1)].toInt() and 0xFF
            for (x in 0 until w) {
                dst[base + x] = ((sum + window / 2) / window).toByte()
                sum += (src[base + min(w - 1, x + r + 1)].toInt() and 0xFF) - (src[base + max(0, x - r)].toInt() and 0xFF)
            }
        }
    }

    private fun blurColumns(src: ByteArray, dst: ByteArray, w: Int, h: Int, r: Int, cancelled: () -> Boolean) {
        val window = 2 * r + 1
        for (x in 0 until w) {
            throwIfCancelled(cancelled)
            var sum = 0
            for (k in -r..r) sum += src[k.coerceIn(0, h - 1) * w + x].toInt() and 0xFF
            for (y in 0 until h) {
                dst[y * w + x] = ((sum + window / 2) / window).toByte()
                sum += (src[min(h - 1, y + r + 1) * w + x].toInt() and 0xFF) - (src[max(0, y - r) * w + x].toInt() and 0xFF)
            }
        }
    }

    /** The share of pixels whose alpha is at least half: how much of the photo the subject takes. */
    fun coverage(alpha: ByteArray): Float {
        if (alpha.isEmpty()) return 0f
        var n = 0
        for (b in alpha) if ((b.toInt() and 0xFF) >= HALF) n++
        return n.toFloat() / alpha.size
    }

    /** The same for a 0 to 1 matte: the share of values of at least one half. */
    fun coverage(matte: FloatArray): Float {
        if (matte.isEmpty()) return 0f
        var n = 0
        for (v in matte) if (v >= 0.5f) n++
        return n.toFloat() / matte.size
    }

    const val HALF = 128
    internal val NEVER: () -> Boolean = { false }
    private const val MAX_FEATHER_SHARE = 0.006f
}

package com.markfoundry.gallery.ml.cutout

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The "Sticker" look: the cut-out with a white border around it, like a die-cut sticker. The border is the area within
 * [outlineRadius] pixels of the subject, with a one pixel soft edge; the canvas grows by that radius on every side so
 * the border is never cut off.
 */
object Sticker {
    /** About 2.5% of the long side, at least 2 px. */
    fun outlineRadius(width: Int, height: Int): Int = max(2, (max(width, height) * RADIUS_SHARE).roundToInt())

    fun paddedSize(width: Int, height: Int, radius: Int): PixelSize = PixelSize(width + 2 * radius, height + 2 * radius)

    /**
     * The border's coverage (0 to 255) on the padded canvas: 255 up to [radius] - 0.5 px from the nearest subject pixel
     * (a pixel counts as subject at half alpha or more), fading to 0 over the next pixel. Exact Euclidean distances
     * (Felzenszwalb and Huttenlocher's distance transform), so the border follows the shape and rounds its corners.
     */
    fun outlineAlpha(alpha: ByteArray, w: Int, h: Int, radius: Int, cancelled: () -> Boolean = Matte.NEVER): ByteArray {
        throwIfCancelled(cancelled)
        val pw = w + 2 * radius
        val ph = h + 2 * radius
        val dist2 = FloatArray(pw * ph) { INF }
        for (y in 0 until h) {
            throwIfCancelled(cancelled)
            for (x in 0 until w) {
                if ((alpha[y * w + x].toInt() and 0xFF) >= Matte.HALF) dist2[(y + radius) * pw + x + radius] = 0f
            }
        }
        // Columns, then rows.
        val n = max(pw, ph)
        val f = FloatArray(n)
        val d = FloatArray(n)
        val v = IntArray(n)
        val z = FloatArray(n + 1)
        for (x in 0 until pw) {
            throwIfCancelled(cancelled)
            for (y in 0 until ph) f[y] = dist2[y * pw + x]
            transform1d(f, ph, d, v, z)
            for (y in 0 until ph) dist2[y * pw + x] = d[y]
        }
        for (y in 0 until ph) {
            throwIfCancelled(cancelled)
            for (x in 0 until pw) f[x] = dist2[y * pw + x]
            transform1d(f, pw, d, v, z)
            for (x in 0 until pw) dist2[y * pw + x] = d[x]
        }
        throwIfCancelled(cancelled)
        val reach = radius + 0.5f
        return ByteArray(pw * ph) { i ->
            val dist = if (dist2[i] >= INF) Float.POSITIVE_INFINITY else sqrt(dist2[i])
            ((reach - dist).coerceIn(0f, 1f) * 255f).roundToInt().toByte()
        }
    }

    /** One sticker pixel: the cut-out pixel [subject] (straight ARGB, 0 where there is none) on the white border of coverage [outline]. */
    fun pixel(subject: Int, outline: Int): Int = Compositing.over(subject, Compositing.withMatte(Compositing.WHITE, outline))

    /** Squared distance transform of one line: [d][i] = min over q of (i - q)^2 + [f][q]. */
    private fun transform1d(f: FloatArray, n: Int, d: FloatArray, v: IntArray, z: FloatArray) {
        var k = 0
        v[0] = 0
        z[0] = Float.NEGATIVE_INFINITY
        z[1] = Float.POSITIVE_INFINITY
        for (q in 1 until n) {
            var s: Float
            while (true) {
                val p = v[k]
                s = ((f[q] + q.toFloat() * q) - (f[p] + p.toFloat() * p)) / (2f * q - 2f * p)
                if (s <= z[k] && k > 0) k-- else break
            }
            k++
            v[k] = q
            z[k] = s
            z[k + 1] = Float.POSITIVE_INFINITY
        }
        k = 0
        for (q in 0 until n) {
            while (z[k + 1] < q) k++
            val p = v[k]
            val dq = (q - p).toFloat()
            d[q] = min(INF, dq * dq + f[p])
        }
    }

    private const val RADIUS_SHARE = 0.025f
    private const val INF = 1e20f
}

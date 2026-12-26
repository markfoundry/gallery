package com.markfoundry.gallery.ml.cutout

import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * A photo with a known answer: a hard-edged subject (an ellipse with a round knob and a bite out of it) over a background, both
 * textured, so the true alpha ([truth], 0 to 1, antialiased by 3 x 3 supersampling) is known for every pixel and
 * `photo = truth * subject + (1 - truth) * background` exactly. See [Kind] for how alike the two sides are.
 */
class SyntheticScene(val w: Int, val h: Int, kind: Kind = Kind.TEXTURED, private val seed: Int = 7) {
    /** [TEXTURED]: red subject on blue, both noisy. [SIMILAR]: colours 0.07 apart. [CLOSE]: 0.03 apart, the edge is nearly invisible. */
    enum class Kind { TEXTURED, SIMILAR, CLOSE }

    val truth = FloatArray(w * h)
    val pixels = IntArray(w * h)

    private fun inside(x: Double, y: Double): Boolean {
        val cx = w * 0.46
        val cy = h * 0.52
        val ellipse = hypot((x - cx) / (w * 0.30), (y - cy) / (h * 0.30)) <= 1.0
        val knob = hypot((x - w * 0.80) / (w * 0.09), (y - h * 0.40) / (w * 0.09)) <= 1.0
        val bite = hypot((x - w * 0.40) / (w * 0.07), (y - h * 0.80) / (w * 0.07)) <= 1.0
        return (ellipse || knob) && !bite
    }

    private fun noise(x: Int, y: Int, channel: Int, salt: Int): Float {
        var v = x * 73856093 xor y * 19349663 xor channel * 83492791 xor salt * 2654435761L.toInt() xor seed
        v = (v xor (v ushr 13)) * 1274126177
        v = v xor (v ushr 16)
        return ((v and 0xFFFF) / 65535f) * 2f - 1f
    }

    init {
        val subject = when (kind) {
            Kind.TEXTURED -> floatArrayOf(0.80f, 0.30f, 0.20f)
            Kind.SIMILAR -> floatArrayOf(0.55f, 0.50f, 0.45f)
            Kind.CLOSE -> floatArrayOf(0.53f, 0.50f, 0.47f)
        }
        val background = if (kind == Kind.TEXTURED) floatArrayOf(0.20f, 0.50f, 0.70f) else floatArrayOf(0.50f, 0.50f, 0.50f)
        val texture = if (kind == Kind.TEXTURED) 0.10f else 0.015f
        for (y in 0 until h) {
            for (x in 0 until w) {
                var covered = 0
                for (sy in 0 until 3) for (sx in 0 until 3) if (inside(x + (sx + 0.5) / 3, y + (sy + 0.5) / 3)) covered++
                val t = covered / 9f
                truth[y * w + x] = t
                var argb = 0xFF shl 24
                for (c in 0 until 3) {
                    val f = (subject[c] + texture * noise(x, y, c, 1)).coerceIn(0f, 1f)
                    val b = (background[c] + texture * noise(x, y, c, 2)).coerceIn(0f, 1f)
                    val v = (t * f + (1 - t) * b).coerceIn(0f, 1f)
                    argb = argb or ((v * 255f).roundToInt() shl (16 - 8 * c))
                }
                pixels[y * w + x] = argb
            }
        }
    }

    val source: PixelSource = object : PixelSource {
        override val width: Int get() = w
        override val height: Int get() = h
        override fun readRows(firstRow: Int, rows: Int, into: IntArray) = System.arraycopy(pixels, firstRow * w, into, 0, rows * w)
    }

    /** The truth as alpha bytes, moved by ([dx], [dy]) and blurred by a box of radius [blur] twice: a stand-in for the model's stretched, soft, slightly off answer. */
    fun coarse(blur: Int, dx: Int = 0, dy: Int = 0): ByteArray {
        val moved = ByteArray(w * h) { i ->
            val x = (i % w - dx).coerceIn(0, w - 1)
            val y = (i / w - dy).coerceIn(0, h - 1)
            (truth[y * w + x] * 255f).roundToInt().toByte()
        }
        return Matte.feather(Matte.feather(moved, w, h, blur), w, h, blur)
    }

    /** Mean absolute difference between [alpha] (bytes) and the truth over the pixels within [reach] of the true edge. */
    fun bandError(alpha: ByteArray, reach: Int): Double {
        val set = BooleanArray(w * h) { truth[it] >= 0.5f }
        val near = Morphology.dilate(set, w, h, reach)
        val far = Morphology.erode(set, w, h, reach)
        var sum = 0.0
        var n = 0
        for (i in alpha.indices) {
            if (!near[i] || far[i]) continue
            sum += kotlin.math.abs((alpha[i].toInt() and 0xFF) / 255.0 - truth[i])
            n++
        }
        return sum / n
    }

    /** The total alpha laid on pixels that are really background (what leaked out of the subject), as a share of the pixels. */
    fun leak(alpha: ByteArray): Double {
        var sum = 0.0
        for (i in alpha.indices) if (truth[i] == 0f) sum += (alpha[i].toInt() and 0xFF) / 255.0
        return sum / alpha.size
    }

    /** The total alpha missing from pixels that are really the subject, as a share of the pixels. */
    fun loss(alpha: ByteArray): Double {
        var sum = 0.0
        for (i in alpha.indices) if (truth[i] == 1f) sum += 1.0 - (alpha[i].toInt() and 0xFF) / 255.0
        return sum / alpha.size
    }
}

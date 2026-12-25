package com.markfoundry.gallery.actions

/**
 * RGB to YUV 4:2:0 planar (I420: the Y plane, then U, then V) with full-range BT.601, the colour maths of JPEG (JFIF),
 * fixed point: what HeifWriter's buffer input takes (`ImageFormat.YUV_420_888`, planes one after the other). Width and
 * height must be even. Chroma is the rounded mean of each 2 x 2 block.
 */
object Yuv420 {
    fun size(w: Int, h: Int): Int {
        require(w > 0 && h > 0 && w % 2 == 0 && h % 2 == 0) { "Yuv420.size: $w x $h must be even" }
        return w * h * 3 / 2
    }

    /** Rows [y] and [y] + 1 of ARGB (sRGB) pixels into [out]; [y] is even. */
    fun putRows(out: ByteArray, w: Int, h: Int, y: Int, row0: IntArray, row1: IntArray) {
        val uAt = w * h
        val vAt = uAt + (w / 2) * (h / 2)
        val c = (y / 2) * (w / 2)
        var x = 0
        while (x < w) {
            var sr = 0
            var sg = 0
            var sb = 0
            for (k in 0 until 4) {
                val p = (if (k < 2) row0 else row1)[x + (k and 1)]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                out[(y + (k shr 1)) * w + x + (k and 1)] = ((19595 * r + 38470 * g + 7471 * b + 32768) shr 16).toByte()
                sr += r
                sg += g
                sb += b
            }
            out[uAt + c + x / 2] = (((-11059 * sr - 21709 * sg + 32768 * sb + 131072) shr 18) + 128).coerceIn(0, 255).toByte()
            out[vAt + c + x / 2] = (((32768 * sr - 27439 * sg - 5329 * sb + 131072) shr 18) + 128).coerceIn(0, 255).toByte()
            x += 2
        }
    }
}

package com.markfoundry.gallery.convert

import kotlin.math.abs

/**
 * RGB to YUV 4:2:0 planar (I420: the Y plane, then U, then V) with full-range BT.601, the colour maths of JPEG
 * (JFIF), fixed point. HeifWriter's buffer input takes exactly this (`ImageFormat.YUV_420_888`, planes concatenated),
 * and on the emulator it came back exact where its bitmap input came back as noise (plan a). Width and height must be
 * even. Chroma is the rounded mean of each 2 x 2 block.
 */
object I420 {
    fun allocate(w: Int, h: Int): ByteArray {
        require(w > 0 && h > 0 && w % 2 == 0 && h % 2 == 0) { "I420.allocate: $w x $h must be even" }
        return ByteArray(w * h * 3 / 2)
    }

    /** Rows [y] and [y] + 1 (both ARGB, sRGB) into [out]; [y] is even. */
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
            val u = ((-11059 * sr - 21709 * sg + 32768 * sb + 131072) shr 18) + 128
            val v = ((32768 * sr - 27439 * sg - 5329 * sb + 131072) shr 18) + 128
            out[uAt + c + x / 2] = u.coerceIn(0, 255).toByte()
            out[vAt + c + x / 2] = v.coerceIn(0, 255).toByte()
            x += 2
        }
    }

    /**
     * The I420 frame of a [w] x [h] picture (both even), two rows at a time: [readRow] fills `into` (exactly [w] ARGB
     * pixels) with row `y`. Only rows 0 until [h] are asked for and only [w] pixels of each, so a photo with an odd side
     * is encoded as its even region (see [OddSize]) and the comparison afterwards is of that region too.
     */
    fun frame(w: Int, h: Int, readRow: (y: Int, into: IntArray) -> Unit): ByteArray {
        val out = allocate(w, h)
        val r0 = IntArray(w)
        val r1 = IntArray(w)
        for (y in 0 until h step 2) {
            readRow(y, r0)
            readRow(y + 1, r1)
            putRows(out, w, h, y, r0, r1)
        }
        return out
    }

    /** The luma of one ARGB pixel, as [putRows] writes it. */
    fun luma(p: Int): Int = (19595 * ((p shr 16) and 0xFF) + 38470 * ((p shr 8) and 0xFF) + 7471 * (p and 0xFF) + 32768) shr 16
}

/**
 * The encoder takes only even sides (4:2:0 chroma, and HeifWriter's buffer input throws on odd ones). A photo with an
 * odd width and/or height is encoded without its last column and/or row: one pixel, never more.
 */
object OddSize {
    fun isOdd(w: Int, h: Int): Boolean = w % 2 != 0 || h % 2 != 0

    /** The even frame of a [w] x [h] photo, or null when a side would be trimmed to nothing. */
    fun frame(w: Int, h: Int): Pair<Int, Int>? {
        val fw = w - (w and 1)
        val fh = h - (h and 1)
        return if (fw < 2 || fh < 2) null else fw to fh
    }
}

/** How close a HEIC is to the JPG it came from, on the planes the encoder was given. */
object PlaneCompare {
    private const val C1 = 6.5025 // (0.01 * 255)^2
    private const val C2 = 58.5225 // (0.03 * 255)^2
    private const val WINDOW = 8

    /** Mean SSIM over 8 x 8 windows, every [stride] pixels, of two luma planes of [w] x [h]. */
    fun ssim(a: ByteArray, b: ByteArray, w: Int, h: Int, stride: Int = WINDOW): Double {
        var sum = 0.0
        var n = 0
        var y = 0
        while (y + WINDOW <= h) {
            var x = 0
            while (x + WINDOW <= w) {
                var ma = 0.0
                var mb = 0.0
                for (j in 0 until WINDOW) {
                    val row = (y + j) * w + x
                    for (i in 0 until WINDOW) {
                        ma += a[row + i].toInt() and 0xFF
                        mb += b[row + i].toInt() and 0xFF
                    }
                }
                ma /= WINDOW * WINDOW
                mb /= WINDOW * WINDOW
                var va = 0.0
                var vb = 0.0
                var cov = 0.0
                for (j in 0 until WINDOW) {
                    val row = (y + j) * w + x
                    for (i in 0 until WINDOW) {
                        val da = (a[row + i].toInt() and 0xFF) - ma
                        val db = (b[row + i].toInt() and 0xFF) - mb
                        va += da * da
                        vb += db * db
                        cov += da * db
                    }
                }
                val d = WINDOW * WINDOW - 1.0
                va /= d
                vb /= d
                cov /= d
                sum += ((2 * ma * mb + C1) * (2 * cov + C2)) / ((ma * ma + mb * mb + C1) * (va + vb + C2))
                n++
                x += stride
            }
            y += stride
        }
        return if (n == 0) 1.0 else sum / n
    }

    /** Mean absolute difference of bytes [from] until [to] (a chroma plane), 0 to 255. */
    fun meanAbsDiff(a: ByteArray, b: ByteArray, from: Int, to: Int): Double {
        if (to <= from) return 0.0
        var s = 0L
        for (i in from until to) s += abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
        return s.toDouble() / (to - from)
    }
}

/**
 * Pixels one conversion may have (plan a): HeifWriter's buffer input keeps the frame three times in the Java heap
 * (two pool buffers and ours) at 1.5 bytes a pixel each, so 4.5 bytes a pixel, within 60 % of the heap; and never more
 * than the editor's whole-decode budget (`DecodeBudget`).
 */
object HeicBudget {
    const val HEAP_BYTES_PER_PIXEL = 4.5
    const val HEAP_SHARE = 0.6

    fun pixels(maxHeapBytes: Long, decodeBudget: Long): Long = minOf((maxHeapBytes * HEAP_SHARE / HEAP_BYTES_PER_PIXEL).toLong(), decodeBudget)
}

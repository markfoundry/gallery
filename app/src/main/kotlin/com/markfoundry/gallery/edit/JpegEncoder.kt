package com.markfoundry.gallery.edit

import java.io.OutputStream

/**
 * A streaming baseline JPEG encoder (JFIF, YCbCr 4:2:0, standard Annex K tables, IJG quality scaling).
 * Rows arrive in any chunk size through [writeRows]; it keeps only one 16-row strip, so a 50 MP export
 * needs about width x 16 x 4 bytes here instead of a full-size Bitmap. Android's Bitmap.compress needs
 * the whole image in memory, which is why the export does not use it.
 *
 * Call [finish] after the last row; it writes EOI. The caller owns [out].
 */
class JpegEncoder(private val out: OutputStream, val width: Int, val height: Int, quality: Int) {
    private val q = quality.coerceIn(1, 100)
    private val paddedW = (width + 15) / 16 * 16
    private val strip = IntArray(width * 16)
    private var stripRows = 0
    private var rowsIn = 0
    private var finished = false

    private val yQuant = IntArray(64)
    private val cQuant = IntArray(64)
    private val yDiv = FloatArray(64)
    private val cDiv = FloatArray(64)
    private val yPlane = FloatArray(paddedW * 16)
    private val cbPlane = FloatArray(paddedW / 2 * 8)
    private val crPlane = FloatArray(paddedW / 2 * 8)
    private val block = FloatArray(64)
    private val coefs = IntArray(64)
    private var dcY = 0
    private var dcCb = 0
    private var dcCr = 0
    private var bitBuf = 0
    private var bitCount = 0
    private val buf = ByteArray(BUF_SIZE)
    private var bufLen = 0

    init {
        require(width in 1..65535 && height in 1..65535) { "JpegEncoder: size ${width}x$height out of range" }
        buildQuant()
        writeHeaders()
    }

    /** Appends [count] rows of packed RGB (alpha ignored) from [pixels], starting at [offset]. */
    fun writeRows(pixels: IntArray, offset: Int = 0, count: Int) {
        check(!finished) { "JpegEncoder: already finished" }
        require(rowsIn + count <= height) { "JpegEncoder: ${rowsIn + count} rows for an image of $height" }
        var src = offset
        repeat(count) {
            System.arraycopy(pixels, src, strip, stripRows * width, width)
            src += width
            stripRows++
            rowsIn++
            if (stripRows == 16) encodeStrip()
        }
    }

    /** Pads the last strip (repeating the last row), flushes the bits and writes EOI. */
    fun finish() {
        if (finished) return
        check(rowsIn == height) { "JpegEncoder: got $rowsIn of $height rows" }
        if (stripRows > 0) {
            val last = (stripRows - 1) * width
            for (r in stripRows until 16) System.arraycopy(strip, last, strip, r * width, width)
            stripRows = 16
            encodeStrip()
        }
        // Pad the final byte with 1 bits.
        if (bitCount > 0) writeBits((1 shl (8 - bitCount)) - 1, 8 - bitCount)
        writeMarker(0xD9)
        flush()
        finished = true
    }

    private fun buildQuant() {
        val scale = if (q < 50) 5000 / q else 200 - q * 2
        for (i in 0..63) {
            yQuant[ZIGZAG[i]] = ((Y_BASE[i] * scale + 50) / 100).coerceIn(1, 255)
            cQuant[ZIGZAG[i]] = ((C_BASE[i] * scale + 50) / 100).coerceIn(1, 255)
        }
        // Divisors in natural order, folding in the AAN DCT's row and column scale factors.
        for (row in 0..7) for (col in 0..7) {
            val i = row * 8 + col
            yDiv[i] = (1.0 / (yQuant[ZIGZAG[i]] * AAN[row] * AAN[col] * 8.0)).toFloat()
            cDiv[i] = (1.0 / (cQuant[ZIGZAG[i]] * AAN[row] * AAN[col] * 8.0)).toFloat()
        }
    }

    private fun encodeStrip() {
        // Colour conversion with edge replication to the padded width.
        val cw = paddedW / 2
        for (r in 0 until 16) {
            for (x in 0 until paddedW) {
                val p = strip[r * width + minOf(x, width - 1)]
                val red = Pixels.r(p).toFloat()
                val green = Pixels.g(p).toFloat()
                val blue = Pixels.b(p).toFloat()
                yPlane[r * paddedW + x] = 0.299f * red + 0.587f * green + 0.114f * blue - 128f
            }
        }
        for (r in 0 until 8) for (cx in 0 until cw) {
            var cb = 0f
            var cr = 0f
            for (dy in 0..1) for (dx in 0..1) {
                val p = strip[(r * 2 + dy) * width + minOf(cx * 2 + dx, width - 1)]
                val red = Pixels.r(p).toFloat()
                val green = Pixels.g(p).toFloat()
                val blue = Pixels.b(p).toFloat()
                cb += -0.168736f * red - 0.331264f * green + 0.5f * blue
                cr += 0.5f * red - 0.418688f * green - 0.081312f * blue
            }
            cbPlane[r * cw + cx] = cb / 4
            crPlane[r * cw + cx] = cr / 4
        }
        for (mcu in 0 until paddedW / 16) {
            val x0 = mcu * 16
            dcY = encodeBlock(yPlane, paddedW, x0, 0, yDiv, dcY, DC_Y, AC_Y)
            dcY = encodeBlock(yPlane, paddedW, x0 + 8, 0, yDiv, dcY, DC_Y, AC_Y)
            dcY = encodeBlock(yPlane, paddedW, x0, 8, yDiv, dcY, DC_Y, AC_Y)
            dcY = encodeBlock(yPlane, paddedW, x0 + 8, 8, yDiv, dcY, DC_Y, AC_Y)
            dcCb = encodeBlock(cbPlane, cw, mcu * 8, 0, cDiv, dcCb, DC_C, AC_C)
            dcCr = encodeBlock(crPlane, cw, mcu * 8, 0, cDiv, dcCr, DC_C, AC_C)
        }
        stripRows = 0
    }

    /** DCT, quantise and Huffman-code one 8x8 block. Returns the new DC predictor. */
    private fun encodeBlock(plane: FloatArray, stride: Int, x0: Int, y0: Int, div: FloatArray, prevDc: Int, dc: Huffman, ac: Huffman): Int {
        for (r in 0..7) System.arraycopy(plane, (y0 + r) * stride + x0, block, r * 8, 8)
        fdct(block)
        for (i in 0..63) {
            val v = block[i] * div[i]
            coefs[ZIGZAG[i]] = if (v > 0) (v + 0.5f).toInt() else (v - 0.5f).toInt()
        }
        val diff = coefs[0] - prevDc
        if (diff == 0) {
            writeCode(dc, 0)
        } else {
            val cat = category(diff)
            writeCode(dc, cat)
            writeBits(bitsOf(diff, cat), cat)
        }
        var last = 63
        while (last > 0 && coefs[last] == 0) last--
        var i = 1
        while (i <= last) {
            var run = 0
            while (coefs[i] == 0) {
                run++
                i++
            }
            while (run >= 16) {
                writeCode(ac, 0xF0)
                run -= 16
            }
            val cat = category(coefs[i])
            writeCode(ac, (run shl 4) or cat)
            writeBits(bitsOf(coefs[i], cat), cat)
            i++
        }
        if (last != 63) writeCode(ac, 0x00)
        return coefs[0]
    }

    private fun writeCode(h: Huffman, symbol: Int) = writeBits(h.codes[symbol], h.lengths[symbol])

    private fun writeBits(value: Int, length: Int) {
        if (length == 0) return
        bitBuf = (bitBuf shl length) or (value and ((1 shl length) - 1))
        bitCount += length
        while (bitCount >= 8) {
            val byte = (bitBuf shr (bitCount - 8)) and 0xFF
            putByte(byte)
            if (byte == 0xFF) putByte(0) // byte stuffing
            bitCount -= 8
        }
        bitBuf = bitBuf and ((1 shl bitCount) - 1)
    }

    private fun putByte(b: Int) {
        if (bufLen == buf.size) flush()
        buf[bufLen++] = b.toByte()
    }

    private fun flush() {
        out.write(buf, 0, bufLen)
        bufLen = 0
    }

    private fun writeMarker(m: Int) {
        putByte(0xFF)
        putByte(m)
    }

    private fun write16(v: Int) {
        putByte((v shr 8) and 0xFF)
        putByte(v and 0xFF)
    }

    private fun writeHeaders() {
        writeMarker(0xD8)
        // APP0 JFIF 1.1, no density, no thumbnail.
        writeMarker(0xE0)
        write16(16)
        for (c in "JFIF") putByte(c.code)
        putByte(0); putByte(1); putByte(1); putByte(0)
        write16(1); write16(1)
        putByte(0); putByte(0)
        // DQT: both tables, zigzag order.
        writeMarker(0xDB)
        write16(132)
        putByte(0)
        yQuant.forEach(::putByte)
        putByte(1)
        cQuant.forEach(::putByte)
        // SOF0: 8-bit, 3 components, luma 2x2, chroma 1x1.
        writeMarker(0xC0)
        write16(17)
        putByte(8)
        write16(height)
        write16(width)
        putByte(3)
        putByte(1); putByte(0x22); putByte(0)
        putByte(2); putByte(0x11); putByte(1)
        putByte(3); putByte(0x11); putByte(1)
        // DHT: the four standard tables.
        writeMarker(0xC4)
        write16(2 + listOf(DC_Y, AC_Y, DC_C, AC_C).sumOf { 17 + it.values.size })
        for ((cls, h) in listOf(0x00 to DC_Y, 0x10 to AC_Y, 0x01 to DC_C, 0x11 to AC_C)) {
            putByte(cls)
            for (k in 1..16) putByte(h.counts[k])
            h.values.forEach(::putByte)
        }
        // SOS
        writeMarker(0xDA)
        write16(12)
        putByte(3)
        putByte(1); putByte(0x00)
        putByte(2); putByte(0x11)
        putByte(3); putByte(0x11)
        putByte(0); putByte(63); putByte(0)
    }

    /** Canonical Huffman codes from the bit-length counts (index 1..16) and symbols. */
    internal class Huffman(val counts: IntArray, val values: IntArray) {
        val codes = IntArray(256)
        val lengths = IntArray(256)

        init {
            var code = 0
            var pos = 0
            for (len in 1..16) {
                repeat(counts[len]) {
                    codes[values[pos]] = code
                    lengths[values[pos]] = len
                    pos++
                    code++
                }
                code = code shl 1
            }
        }
    }

    internal companion object {
        private const val BUF_SIZE = 64 * 1024

        fun category(v: Int): Int {
            var a = if (v < 0) -v else v
            var n = 0
            while (a > 0) {
                n++
                a = a shr 1
            }
            return n
        }

        fun bitsOf(v: Int, cat: Int): Int = if (v >= 0) v else v + (1 shl cat) - 1

        /** Float AAN forward DCT in place (rows then columns); output is scaled, see [AAN]. */
        fun fdct(d: FloatArray) {
            for (pass in 0..1) {
                val step = if (pass == 0) 1 else 8
                val stride = if (pass == 0) 8 else 1
                for (k in 0..7) {
                    val o = k * stride
                    val d0 = d[o]; val d1 = d[o + step]; val d2 = d[o + 2 * step]; val d3 = d[o + 3 * step]
                    val d4 = d[o + 4 * step]; val d5 = d[o + 5 * step]; val d6 = d[o + 6 * step]; val d7 = d[o + 7 * step]
                    val t0 = d0 + d7; val t7 = d0 - d7
                    val t1 = d1 + d6; val t6 = d1 - d6
                    val t2 = d2 + d5; val t5 = d2 - d5
                    val t3 = d3 + d4; val t4 = d3 - d4
                    val t10 = t0 + t3; val t13 = t0 - t3
                    val t11 = t1 + t2; val t12 = t1 - t2
                    d[o] = t10 + t11
                    d[o + 4 * step] = t10 - t11
                    val z1 = (t12 + t13) * 0.70710677f
                    d[o + 2 * step] = t13 + z1
                    d[o + 6 * step] = t13 - z1
                    val s10 = t4 + t5
                    val s11 = t5 + t6
                    val s12 = t6 + t7
                    val z5 = (s10 - s12) * 0.38268343f
                    val z2 = 0.5411961f * s10 + z5
                    val z4 = 1.306563f * s12 + z5
                    val z3 = s11 * 0.70710677f
                    val z11 = t7 + z3
                    val z13 = t7 - z3
                    d[o + 5 * step] = z13 + z2
                    d[o + 3 * step] = z13 - z2
                    d[o + step] = z11 + z4
                    d[o + 7 * step] = z11 - z4
                }
            }
        }

        /** AAN scale factors: cos(k pi / 16) * sqrt(2), with 1 for k = 0. */
        val AAN = doubleArrayOf(1.0, 1.387039845, 1.306562965, 1.175875602, 1.0, 0.785694958, 0.541196100, 0.275899379)

        /** Natural index -> zigzag position. */
        val ZIGZAG = intArrayOf(
            0, 1, 5, 6, 14, 15, 27, 28, 2, 4, 7, 13, 16, 26, 29, 42,
            3, 8, 12, 17, 25, 30, 41, 43, 9, 11, 18, 24, 31, 40, 44, 53,
            10, 19, 23, 32, 39, 45, 52, 54, 20, 22, 33, 38, 46, 51, 55, 60,
            21, 34, 37, 47, 50, 56, 59, 61, 35, 36, 48, 49, 57, 58, 62, 63,
        )

        /** Annex K.1 luminance and K.2 chrominance tables, natural order. */
        val Y_BASE = intArrayOf(
            16, 11, 10, 16, 24, 40, 51, 61, 12, 12, 14, 19, 26, 58, 60, 55,
            14, 13, 16, 24, 40, 57, 69, 56, 14, 17, 22, 29, 51, 87, 80, 62,
            18, 22, 37, 56, 68, 109, 103, 77, 24, 35, 55, 64, 81, 104, 113, 92,
            49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99,
        )
        val C_BASE = intArrayOf(
            17, 18, 24, 47, 99, 99, 99, 99, 18, 21, 26, 66, 99, 99, 99, 99,
            24, 26, 56, 99, 99, 99, 99, 99, 47, 66, 99, 99, 99, 99, 99, 99,
            99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99,
            99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99,
        )

        val DC_Y = Huffman(
            intArrayOf(0, 0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0),
            IntArray(12) { it },
        )
        val DC_C = Huffman(
            intArrayOf(0, 0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0),
            IntArray(12) { it },
        )
        val AC_Y = Huffman(
            intArrayOf(0, 0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 0x7d),
            intArrayOf(
                0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07,
                0x22, 0x71, 0x14, 0x32, 0x81, 0x91, 0xa1, 0x08, 0x23, 0x42, 0xb1, 0xc1, 0x15, 0x52, 0xd1, 0xf0,
                0x24, 0x33, 0x62, 0x72, 0x82, 0x09, 0x0a, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x25, 0x26, 0x27, 0x28,
                0x29, 0x2a, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49,
                0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69,
                0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89,
                0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5, 0xa6, 0xa7,
                0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3, 0xc4, 0xc5,
                0xc6, 0xc7, 0xc8, 0xc9, 0xca, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda, 0xe1, 0xe2,
                0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea, 0xf1, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8,
                0xf9, 0xfa,
            ),
        )
        val AC_C = Huffman(
            intArrayOf(0, 0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 0x77),
            intArrayOf(
                0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21, 0x31, 0x06, 0x12, 0x41, 0x51, 0x07, 0x61, 0x71,
                0x13, 0x22, 0x32, 0x81, 0x08, 0x14, 0x42, 0x91, 0xa1, 0xb1, 0xc1, 0x09, 0x23, 0x33, 0x52, 0xf0,
                0x15, 0x62, 0x72, 0xd1, 0x0a, 0x16, 0x24, 0x34, 0xe1, 0x25, 0xf1, 0x17, 0x18, 0x19, 0x1a, 0x26,
                0x27, 0x28, 0x29, 0x2a, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48,
                0x49, 0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68,
                0x69, 0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x82, 0x83, 0x84, 0x85, 0x86, 0x87,
                0x88, 0x89, 0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5,
                0xa6, 0xa7, 0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3,
                0xc4, 0xc5, 0xc6, 0xc7, 0xc8, 0xc9, 0xca, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda,
                0xe2, 0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8,
                0xf9, 0xfa,
            ),
        )
    }
}

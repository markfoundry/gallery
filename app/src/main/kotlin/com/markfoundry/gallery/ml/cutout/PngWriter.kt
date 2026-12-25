package com.markfoundry.gallery.ml.cutout

import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * Writes a PNG with 8-bit red, green, blue and alpha, one row at a time, so a 12 MP cut-out never needs a second full
 * copy in memory. Straight (not premultiplied) pixels in, the same out, except that a fully transparent pixel is
 * written as (0, 0, 0, 0): whatever colour [row] left under it, the file never holds it, so dropping the alpha channel
 * (`magick x.png -alpha off`) cannot bring a removed background back. Marked sRGB. Every row uses the Up filter, which helps photographs and costs nothing on the
 * empty rows around a subject.
 */
object PngWriter {
    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private const val FILTER_UP = 2
    private const val IDAT_CHUNK = 64 * 1024
    private const val LEVEL = 4

    /** Writes [width] x [height] pixels to [out] (not closed); [row] fills the ARGB ints of row y, called for y = 0, 1, ... once. */
    fun writeRgba(out: OutputStream, width: Int, height: Int, row: (y: Int, argb: IntArray) -> Unit) {
        require(width > 0 && height > 0) { "a PNG needs a size, got $width x $height" }
        out.write(SIGNATURE)
        chunk(out, "IHDR", header(width, height), 13)
        chunk(out, "sRGB", byteArrayOf(0), 1)
        val idat = IdatStream(out)
        val deflater = Deflater(LEVEL)
        try {
            val deflate = DeflaterOutputStream(idat, deflater, IDAT_CHUNK)
            val argb = IntArray(width)
            var prev = ByteArray(width * 4)
            var cur = ByteArray(width * 4)
            val line = ByteArray(1 + width * 4)
            line[0] = FILTER_UP.toByte()
            for (y in 0 until height) {
                row(y, argb)
                for (x in 0 until width) {
                    val p = if (argb[x] ushr 24 == 0) 0 else argb[x]
                    val o = x * 4
                    cur[o] = (p shr 16).toByte()
                    cur[o + 1] = (p shr 8).toByte()
                    cur[o + 2] = p.toByte()
                    cur[o + 3] = (p ushr 24).toByte()
                }
                for (i in cur.indices) line[1 + i] = (cur[i] - prev[i]).toByte()
                deflate.write(line)
                val t = prev
                prev = cur
                cur = t
            }
            deflate.finish()
        } finally {
            deflater.end()
        }
        idat.flushChunk()
        chunk(out, "IEND", ByteArray(0), 0)
        out.flush()
    }

    private fun header(width: Int, height: Int) = ByteArray(13).also {
        putInt(it, 0, width)
        putInt(it, 4, height)
        it[8] = 8 // bits per channel
        it[9] = 6 // colour type: RGBA
        // compression 0, filter method 0, no interlace
    }

    private fun putInt(to: ByteArray, at: Int, v: Int) {
        to[at] = (v ushr 24).toByte()
        to[at + 1] = (v ushr 16).toByte()
        to[at + 2] = (v ushr 8).toByte()
        to[at + 3] = v.toByte()
    }

    private fun chunk(out: OutputStream, type: String, data: ByteArray, length: Int) {
        val head = ByteArray(8)
        putInt(head, 0, length)
        for (i in 0 until 4) head[4 + i] = type[i].code.toByte()
        out.write(head)
        out.write(data, 0, length)
        val crc = CRC32()
        crc.update(head, 4, 4)
        crc.update(data, 0, length)
        val tail = ByteArray(4)
        putInt(tail, 0, crc.value.toInt())
        out.write(tail)
    }

    /** Collects what the deflater produces and writes it out as IDAT chunks of up to [IDAT_CHUNK] bytes. */
    private class IdatStream(private val out: OutputStream) : OutputStream() {
        private val buffer = ByteArray(IDAT_CHUNK)
        private var used = 0

        override fun write(b: Int) {
            if (used == buffer.size) flushChunk()
            buffer[used++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var at = off
            var left = len
            while (left > 0) {
                if (used == buffer.size) flushChunk()
                val n = minOf(left, buffer.size - used)
                System.arraycopy(b, at, buffer, used, n)
                used += n
                at += n
                left -= n
            }
        }

        fun flushChunk() {
            if (used == 0) return
            chunk(out, "IDAT", buffer, used)
            used = 0
        }
    }
}

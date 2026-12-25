package com.markfoundry.gallery.ml.cutout

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Inflater

/**
 * A tiny PNG reader for the tests: checks the signature and every chunk's CRC,
 * inflates the pixel data and undoes the filters, for the 8-bit RGBA files [PngWriter] makes. Anything else is refused.
 * (It is not the only check: PngWriterTest also reads a file with the JDK's own ImageIO, called by name because the
 * unit tests compile against the Android jar, which has no javax.imageio, while the JVM that runs them does.)
 */
class DecodedPng(val width: Int, val height: Int, val colourType: Int, val bitDepth: Int, val chunks: List<String>, val pixels: IntArray) {
    val hasAlpha: Boolean get() = colourType == 6
    fun argb(x: Int, y: Int): Int = pixels[y * width + x]
}

object PngReader {
    fun read(bytes: ByteArray): DecodedPng {
        val sig = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        for (i in sig.indices) require((bytes[i].toInt() and 0xFF) == sig[i]) { "not a PNG" }
        var at = 8
        var width = 0
        var height = 0
        var depth = 0
        var colour = -1
        val names = ArrayList<String>()
        val idat = ByteArrayOutputStream()
        while (at < bytes.size) {
            val length = int(bytes, at)
            val type = String(bytes, at + 4, 4, Charsets.US_ASCII)
            val crc = CRC32().also { it.update(bytes, at + 4, 4 + length) }.value
            require(crc.toInt() == int(bytes, at + 8 + length)) { "bad CRC in $type" }
            names += type
            when (type) {
                "IHDR" -> {
                    width = int(bytes, at + 8)
                    height = int(bytes, at + 12)
                    depth = bytes[at + 16].toInt()
                    colour = bytes[at + 17].toInt()
                }
                "IDAT" -> idat.write(bytes, at + 8, length)
            }
            at += 12 + length
        }
        require(names.first() == "IHDR" && names.last() == "IEND") { "chunks: $names" }
        require(depth == 8 && colour == 6) { "only 8-bit RGBA is read here" }
        val raw = ByteArray(height * (1 + width * 4))
        val inflater = Inflater()
        inflater.setInput(idat.toByteArray())
        var got = 0
        while (got < raw.size) {
            val n = inflater.inflate(raw, got, raw.size - got)
            require(n > 0 || !inflater.needsInput()) { "short pixel data" }
            got += n
        }
        inflater.end()
        val stride = width * 4
        val out = IntArray(width * height)
        val prev = ByteArray(stride)
        val cur = ByteArray(stride)
        for (y in 0 until height) {
            val filter = raw[y * (stride + 1)].toInt()
            for (i in 0 until stride) {
                val v = raw[y * (stride + 1) + 1 + i]
                cur[i] = when (filter) {
                    0 -> v
                    2 -> (v + prev[i]).toByte()
                    else -> error("filter $filter is not read here")
                }
            }
            for (x in 0 until width) {
                val o = x * 4
                out[y * width + x] = ((cur[o + 3].toInt() and 0xFF) shl 24) or ((cur[o].toInt() and 0xFF) shl 16) or
                    ((cur[o + 1].toInt() and 0xFF) shl 8) or (cur[o + 2].toInt() and 0xFF)
            }
            System.arraycopy(cur, 0, prev, 0, stride)
        }
        return DecodedPng(width, height, colour, depth, names, out)
    }

    private fun int(b: ByteArray, at: Int) =
        ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)
}

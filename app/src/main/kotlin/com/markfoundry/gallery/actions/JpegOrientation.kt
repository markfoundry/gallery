package com.markfoundry.gallery.actions

import java.security.MessageDigest

/**
 * The lossless rotate (design 5.7, review P1 #7): a JPEG's EXIF Orientation is a 2-byte value inside IFD0, so a
 * quarter turn changes exactly those 2 bytes. Nothing else in the file is rewritten, which keeps a Motion Photo's
 * video, an Ultra HDR gain map and every other tag byte for byte. Pure, so the plan and the checks run on the JVM.
 */
object JpegOrientation {
    private const val ORIENTATION = 0x0112
    private const val SHORT = 3
    private const val MAX_ENTRIES = 1000

    /** The Orientation value [value] stored at file [offset] ([little]-endian). */
    class Found(val offset: Long, val little: Boolean, val value: Int)

    /** The change a rotate makes: [bytes] at [offset], replacing [old]. */
    class Patch(val offset: Long, val old: ByteArray, val bytes: ByteArray, val from: Int, val to: Int)

    /**
     * The Orientation entry of the first EXIF block, or null when the file is not a JPEG, has no EXIF, or keeps
     * the orientation in a form that is not one inline SHORT (then the rotate is saved as a copy instead).
     */
    fun find(src: ByteSource): Found? {
        val start = src.read(0, 2)
        if (start.size < 2 || start[0] != 0xFF.toByte() || start[1] != 0xD8.toByte()) return null
        var pos = 2L
        while (true) {
            val m = src.read(pos, 4)
            if (m.size < 4 || m[0] != 0xFF.toByte()) return null
            val marker = m[1].toInt() and 0xFF
            if (marker == 0xFF) {
                pos++
                continue
            }
            if (marker == 0xDA || marker == 0xD9) return null
            if (marker == 0x01 || marker in 0xD0..0xD7) {
                pos += 2
                continue
            }
            val len = u16(m, 2, little = false)
            if (len < 2) return null
            if (marker == 0xE1) {
                val head = src.read(pos + 4, 6)
                if (head.size == 6 && String(head, Charsets.ISO_8859_1) == "Exif\u0000\u0000") return inTiff(src, pos + 10, pos + 2 + len)
            }
            pos += 2 + len
        }
    }

    /** What a TIFF block says about the Orientation: none, a value the reader understood, or something it cannot read. */
    sealed interface TiffOrientation {
        /** A readable block that has no Orientation tag. */
        data object Absent : TiffOrientation

        class Read(val found: Found) : TiffOrientation

        /** The block, its IFD or the Orientation entry is damaged or of a shape the reader does not take (a LONG, a count other than 1). */
        data object Unreadable : TiffOrientation
    }

    /** The Orientation entry of the TIFF block at [t0] (also the Exif item of a HEIC), which must end by [limit]; null unless it reads ([readTiff]). */
    internal fun inTiff(src: ByteSource, t0: Long, limit: Long): Found? = (readTiff(src, t0, limit) as? TiffOrientation.Read)?.found

    /** [inTiff] with the reason for "no": [TiffOrientation.Absent] only when the block reads and has no such tag. */
    internal fun readTiff(src: ByteSource, t0: Long, limit: Long): TiffOrientation {
        val h = src.read(t0, 8)
        if (h.size < 8) return TiffOrientation.Unreadable
        val little = when (String(h, 0, 2, Charsets.ISO_8859_1)) {
            "II" -> true
            "MM" -> false
            else -> return TiffOrientation.Unreadable
        }
        if (u16(h, 2, little) != 42) return TiffOrientation.Unreadable
        val ifd0 = u32(h, 4, little)
        val countBytes = src.read(t0 + ifd0, 2)
        if (countBytes.size < 2) return TiffOrientation.Unreadable
        val n = u16(countBytes, 0, little)
        for (i in 0 until minOf(n, MAX_ENTRIES)) {
            val e = t0 + ifd0 + 2 + 12L * i
            if (e + 12 > limit) return TiffOrientation.Unreadable
            val entry = src.read(e, 12)
            if (entry.size < 12) return TiffOrientation.Unreadable
            if (u16(entry, 0, little) != ORIENTATION) continue
            if (u16(entry, 2, little) != SHORT || u32(entry, 4, little) != 1L) return TiffOrientation.Unreadable
            return TiffOrientation.Read(Found(e + 8, little, u16(entry, 8, little)))
        }
        return if (n > MAX_ENTRIES) TiffOrientation.Unreadable else TiffOrientation.Absent
    }

    // ExifInterface's rotation orders: a quarter turn moves one step; flipped orientations stay flipped.
    private val ROTATIONS = listOf(1, 6, 3, 8)
    private val FLIPPED = listOf(2, 7, 4, 5)

    /** The Orientation after turning [value] by [degrees] (a multiple of 90; positive is clockwise). 0 counts as 1. */
    fun rotated(value: Int, degrees: Int): Int {
        require(degrees % 90 == 0) { "JpegOrientation.rotated: $degrees is not a quarter turn" }
        val steps = degrees / 90
        val order = when (value) {
            in FLIPPED -> FLIPPED
            in ROTATIONS -> ROTATIONS
            else -> return rotated(1, degrees)
        }
        return order[Math.floorMod(order.indexOf(value) + steps, 4)]
    }

    fun encode(value: Int, little: Boolean): ByteArray =
        if (little) byteArrayOf(value.toByte(), (value shr 8).toByte()) else byteArrayOf((value shr 8).toByte(), value.toByte())

    /** The 2-byte change for a quarter turn of [src], or null when the rotate must be saved as a copy. */
    fun plan(src: ByteSource, degrees: Int): Patch? {
        val found = find(src) ?: return null
        val to = rotated(found.value, degrees)
        return Patch(found.offset, encode(found.value, found.little), encode(to, found.little), found.value, to)
    }

    /**
     * True when [a] and [b] have the same length and the same bytes everywhere except [length] bytes at
     * [offset]: the check that a rotated copy changed nothing but the orientation.
     */
    fun differsOnlyAt(a: ByteSource, b: ByteSource, offset: Long, length: Int, block: Int = 1 shl 20): Boolean {
        if (a.size != b.size) return false
        var pos = 0L
        while (pos < a.size) {
            val x = a.read(pos, block)
            val y = b.read(pos, block)
            if (x.size != y.size || x.isEmpty()) return false
            for (i in x.indices) {
                val at = pos + i
                if (x[i] != y[i] && (at < offset || at >= offset + length)) return false
            }
            pos += x.size
        }
        return true
    }

    /**
     * SHA-256 of the image data: from the first start-of-scan marker to the end of the file (so it also covers what
     * follows the first image: a Motion Photo's video, an Ultra HDR gain map). Null when there is no scan.
     */
    fun pixelHash(src: ByteSource, block: Int = 1 shl 20): String? {
        val sos = scanStart(src) ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        var pos = sos
        while (pos < src.size) {
            val chunk = src.read(pos, block)
            if (chunk.isEmpty()) break
            digest.update(chunk)
            pos += chunk.size
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun scanStart(src: ByteSource): Long? {
        var pos = 2L
        while (true) {
            val m = src.read(pos, 4)
            if (m.size < 2 || m[0] != 0xFF.toByte()) return null
            val marker = m[1].toInt() and 0xFF
            when {
                marker == 0xFF -> pos++
                marker == 0xDA -> return pos
                marker == 0xD9 -> return null
                marker == 0x01 || marker in 0xD0..0xD7 -> pos += 2
                m.size < 4 -> return null
                else -> pos += 2 + u16(m, 2, little = false)
            }
        }
    }

    private fun u16(b: ByteArray, i: Int, little: Boolean): Int =
        if (little) (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) else ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)

    private fun u32(b: ByteArray, i: Int, little: Boolean): Long =
        if (little) (u16(b, i, true).toLong()) or (u16(b, i + 2, true).toLong() shl 16) else (u16(b, i, false).toLong() shl 16) or u16(b, i + 2, false).toLong()
}

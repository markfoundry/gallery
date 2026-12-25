package com.markfoundry.gallery.convert

import com.markfoundry.gallery.actions.ByteSource

/**
 * What the converter needs to know about a JPEG's layout, read from its segments without decoding (pure, testable on
 * bytes): the first EXIF APP1, the frame (SOFn: coding, bit depth, size, components), an Adobe colour transform, ICC
 * and XMP presence, the extra images an MPF index lists (type, size, where they start), and where the first scan starts. [imageEnd]
 * then follows the entropy-coded data to the primary image's end, so bytes appended after it (a Motion Photo's video,
 * a gain map, a Samsung trailer) can be counted. A damaged or truncated file gives what could be read, never a throw.
 */
object JpegStructure {
    enum class Coding { BASELINE, EXTENDED, PROGRESSIVE, LOSSLESS, ARITHMETIC, OTHER }

    data class Frame(val coding: Coding, val precision: Int, val width: Int, val height: Int, val components: Int)

    /** A segment's payload: [offset] of its first byte after the length field, and its [length]. */
    data class Segment(val offset: Long, val length: Int)

    /**
     * One picture after the first in an MPF index: its MP type code ([MPF_THUMBNAIL_1] and [MPF_THUMBNAIL_2] are large
     * thumbnails, 0 is "undefined" as the gain map of an Ultra HDR file is listed, others are panorama, disparity ...),
     * its [size] and the file offset it [start]s at (the index counts it from the start of its own header).
     */
    data class MpfEntry(val type: Int, val size: Long, val start: Long)

    const val MPF_THUMBNAIL_1 = 0x010001
    const val MPF_THUMBNAIL_2 = 0x010002

    data class Info(
        val exif: Segment?,
        val frame: Frame?,
        val adobeTransform: Int?,
        val hasIcc: Boolean,
        val xmp: String?,
        val mpfEntries: List<MpfEntry>,
        /** Offset of the first SOS marker, or null when none was reached. */
        val scanStart: Long?,
    ) {
        /** The sizes of the pictures after the first in the MPF index. */
        val mpfSecondarySizes: List<Long> get() = mpfEntries.map { it.size }

        /**
         * A JPEG the converter's decode and colour maths are made for: 8-bit, Huffman-coded (baseline, extended or
         * progressive), grey or YCbCr. CMYK / YCCK, 12-bit, arithmetic and lossless files keep their JPG.
         */
        val trusted: Boolean
            get() {
                val f = frame ?: return false
                if (f.precision != 8 || f.components !in setOf(1, 3)) return false
                if (f.coding !in setOf(Coding.BASELINE, Coding.EXTENDED, Coding.PROGRESSIVE)) return false
                // Adobe transform 1 = YCbCr; 0 with three components = RGB coded, 2 = YCCK.
                return adobeTransform == null || adobeTransform == 1 || f.components == 1
            }
    }

    private const val EXIF_ID = "Exif\u0000\u0000"
    private const val XMP_ID = "http://ns.adobe.com/xap/1.0/\u0000"
    private const val XMP_EXT_ID = "http://ns.adobe.com/xmp/extension/\u0000"
    private const val ICC_ID = "ICC_PROFILE\u0000"
    private const val MPF_ID = "MPF\u0000"

    /** Most segments the walk follows before giving up (a file of nothing but markers). */
    private const val MAX_SEGMENTS = 4096

    /** Null when [src] is not a JPEG. */
    fun read(src: ByteSource): Info? {
        val soi = src.read(0, 2)
        if (soi.size < 2 || u8(soi, 0) != 0xFF || u8(soi, 1) != 0xD8) return null
        var exif: Segment? = null
        var frame: Frame? = null
        var adobe: Int? = null
        var icc = false
        val xmp = StringBuilder()
        var mpf: List<MpfEntry> = emptyList()
        var scan: Long? = null
        var pos = 2L
        var steps = 0
        while (pos + 4 <= src.size && steps++ < MAX_SEGMENTS) {
            val head = src.read(pos, 4)
            if (head.size < 2 || u8(head, 0) != 0xFF) break
            val marker = u8(head, 1)
            when {
                marker == 0xFF -> { pos++; continue } // fill byte
                marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7 -> { pos += 2; continue }
                marker == 0xD9 -> break
                marker == 0xDA -> { scan = pos; break }
            }
            if (head.size < 4) break
            val length = (u8(head, 2) shl 8) or u8(head, 3)
            if (length < 2 || pos + 2 + length > src.size) break
            val payloadAt = pos + 4
            val payloadLength = length - 2
            when (marker) {
                0xE1 -> {
                    val id = src.read(payloadAt, minOf(payloadLength, XMP_EXT_ID.length))
                    when {
                        exif == null && starts(id, EXIF_ID) -> exif = Segment(payloadAt, payloadLength)
                        starts(id, XMP_ID) -> xmp.append(text(src.read(payloadAt + XMP_ID.length, payloadLength - XMP_ID.length)))
                        starts(id, XMP_EXT_ID) -> xmp.append(text(src.read(payloadAt + XMP_EXT_ID.length, payloadLength - XMP_EXT_ID.length)))
                    }
                }
                0xE2 -> {
                    val id = src.read(payloadAt, minOf(payloadLength, ICC_ID.length))
                    when {
                        starts(id, ICC_ID) -> icc = true
                        starts(id, MPF_ID) -> mpf = mpfEntries(src.read(payloadAt + MPF_ID.length, payloadLength - MPF_ID.length), base = payloadAt + MPF_ID.length)
                    }
                }
                0xEE -> {
                    val p = src.read(payloadAt, minOf(payloadLength, 12))
                    if (p.size >= 12 && starts(p, "Adobe")) adobe = u8(p, 11)
                }
                in SOF_MARKERS -> if (frame == null) {
                    val p = src.read(payloadAt, minOf(payloadLength, 6))
                    if (p.size >= 6) {
                        frame = Frame(codingOf(marker), u8(p, 0), (u8(p, 3) shl 8) or u8(p, 4), (u8(p, 1) shl 8) or u8(p, 2), u8(p, 5))
                    }
                }
            }
            pos += 2 + length
        }
        return Info(exif, frame, adobe, icc, xmp.takeIf { it.isNotEmpty() }?.toString(), mpf, scan)
    }

    /**
     * The offset just after the primary image's EOI, following every scan (progressive files have several, with
     * tables between them). Stuffed bytes (FF 00), restart markers and fill bytes are skipped. Null when the data runs
     * out first (a truncated file) or there is no scan.
     */
    fun imageEnd(src: ByteSource, info: Info): Long? {
        var pos = info.scanStart ?: return null
        // pos sits on a marker: skip its segment, then read entropy-coded data until the next marker.
        while (pos + 2 <= src.size) {
            val head = src.read(pos, 4)
            if (head.size < 2 || u8(head, 0) != 0xFF) return null
            val marker = u8(head, 1)
            if (marker == 0xD9) return pos + 2
            if (marker == 0xFF) { pos++; continue }
            if (head.size < 4) return null
            val length = (u8(head, 2) shl 8) or u8(head, 3)
            if (length < 2) return null
            pos += 2 + length
            if (marker != 0xDA) continue
            pos = nextMarker(src, pos) ?: return null
        }
        return null
    }

    /** The offset of the first real marker at or after [from] in entropy-coded data, or null at the end of the file. */
    private fun nextMarker(src: ByteSource, from: Long): Long? {
        val chunk = 256 * 1024
        var at = from
        while (at < src.size) {
            val buf = src.read(at, chunk)
            if (buf.isEmpty()) return null
            val last = at + buf.size >= src.size
            var i = 0
            while (i < buf.size) {
                if (u8(buf, i) != 0xFF) {
                    i++
                    continue
                }
                if (i + 1 >= buf.size) break // the pair crosses the chunk: read again from this FF
                val b = u8(buf, i + 1)
                when {
                    b == 0x00 || b in 0xD0..0xD7 -> i += 2 // stuffed byte, restart marker
                    b == 0xFF -> i += 1 // fill byte
                    else -> return at + i
                }
            }
            if (i < buf.size) {
                if (last || i == 0) return null
                at += i
            } else {
                at += buf.size
            }
        }
        return null
    }

    private val SOF_MARKERS = setOf(0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF)

    private fun codingOf(marker: Int): Coding = when (marker) {
        0xC0 -> Coding.BASELINE
        0xC1 -> Coding.EXTENDED
        0xC2 -> Coding.PROGRESSIVE
        0xC3, 0xC7 -> Coding.LOSSLESS
        0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF -> Coding.ARITHMETIC
        else -> Coding.OTHER
    }

    /**
     * Every image after the first in an MPF index (TIFF after "MPF\0", whose first byte sits at [base] in the file); empty
     * when it cannot be read. An entry's offset counts from [base], so its [MpfEntry.start] is `base + offset`.
     */
    private fun mpfEntries(t: ByteArray, base: Long): List<MpfEntry> {
        val tiff = Tiff.of(t) ?: return emptyList()
        val ifd = tiff.u32(4)?.takeIf { it < t.size }?.toInt() ?: return emptyList()
        val count = tiff.u16(ifd) ?: return emptyList()
        for (k in 0 until minOf(count, 64)) {
            val e = ifd + 2 + 12 * k
            if (tiff.u16(e) != 0xB002) continue
            val bytes = tiff.u32(e + 4)?.takeIf { it < t.size } ?: return emptyList()
            val at = (if (bytes <= 4) e + 8L else tiff.u32(e + 8)?.takeIf { it < t.size } ?: return emptyList()).toInt()
            val n = (bytes / 16).toInt()
            return (1 until n).mapNotNull { i ->
                val attribute = tiff.u32(at + 16 * i) ?: return@mapNotNull null
                val size = tiff.u32(at + 16 * i + 4) ?: return@mapNotNull null
                val offset = tiff.u32(at + 16 * i + 8) ?: return@mapNotNull null
                MpfEntry((attribute and 0xFFFFFF).toInt(), size, base + offset)
            }
        }
        return emptyList()
    }

    private fun starts(b: ByteArray, prefix: String): Boolean {
        if (b.size < prefix.length) return false
        for (k in prefix.indices) if (b[k] != prefix[k].code.toByte()) return false
        return true
    }

    private fun text(b: ByteArray) = String(b, Charsets.ISO_8859_1)

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
}

/** Reads a TIFF block (EXIF, MPF) in its own byte order; every read is bounds-checked and gives null outside it. */
internal class Tiff private constructor(val bytes: ByteArray, val little: Boolean) {
    fun u16(at: Int): Int? {
        if (at < 0 || at + 2 > bytes.size) return null
        val a = bytes[at].toInt() and 0xFF
        val b = bytes[at + 1].toInt() and 0xFF
        return if (little) a or (b shl 8) else (a shl 8) or b
    }

    fun u32(at: Int): Long? {
        if (at < 0 || at + 4 > bytes.size) return null
        val v = (0 until 4).map { (bytes[at + it].toLong() and 0xFF) }
        return if (little) v[0] or (v[1] shl 8) or (v[2] shl 16) or (v[3] shl 24) else (v[0] shl 24) or (v[1] shl 16) or (v[2] shl 8) or v[3]
    }

    fun put16(at: Int, v: Int) {
        if (little) { bytes[at] = v.toByte(); bytes[at + 1] = (v shr 8).toByte() } else { bytes[at] = (v shr 8).toByte(); bytes[at + 1] = v.toByte() }
    }

    fun put32(at: Int, v: Long) {
        for (k in 0 until 4) {
            val shift = if (little) 8 * k else 8 * (3 - k)
            bytes[at + k] = (v shr shift).toByte()
        }
    }

    companion object {
        /** A TIFF block starting at byte 0 with "II" or "MM" and 42; null otherwise. */
        fun of(bytes: ByteArray): Tiff? {
            if (bytes.size < 8) return null
            val little = when {
                bytes[0] == 'I'.code.toByte() && bytes[1] == 'I'.code.toByte() -> true
                bytes[0] == 'M'.code.toByte() && bytes[1] == 'M'.code.toByte() -> false
                else -> return null
            }
            return Tiff(bytes, little).takeIf { it.u16(2) == 42 }
        }
    }
}

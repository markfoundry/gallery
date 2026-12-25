package com.markfoundry.gallery.convert

import com.markfoundry.gallery.actions.ByteSource

/**
 * The trailer Samsung's camera appends after a JPEG's image data ("SEF"): the file ends with a 4-byte little-endian
 * directory length and `SEFT`; the directory starts with `SEFH`, a version and a count, then one 12-byte entry per
 * block (2 bytes padding, 2 bytes type, 4 bytes distance back from the directory, 4 bytes length). Each block starts
 * with 2 bytes padding, 2 bytes type, a 4-byte name length and the name. The converter reads only the names: a HEIC
 * cannot carry these blocks, so the kind decides whether the JPG may go ([Kind]). A directory that does not add up is
 * [Trailer.readable] = false, which counts as [Kind.OTHER] (the JPG stays).
 */
object SamsungTrailer {
    /** In the order one block's kind outranks another's (a Motion Photo with a depth map is a Motion Photo). */
    enum class Kind { MOTION, EDIT_HISTORY, OTHER, PORTRAIT, METADATA }

    /** [start]: the offset of the trailer's first block (the end of the photo's own bytes). */
    data class Trailer(val start: Long, val names: List<String>, val readable: Boolean)

    private const val MAX_BLOCKS = 256
    private const val MAX_NAME = 128

    /** Small facts about the shot: time, network country, capture mode, colour space. Nothing a HEIC needs. */
    private val METADATA = setOf(
        "Image_UTC_Data", "MCC_Data", "Camera_Capture_Mode_Info", "Color_Display_P3", "Photo_HDR_Info", "Original_Path_Hash_Key",
    )

    fun read(src: ByteSource): Trailer? {
        if (src.size < 8) return null
        val end = src.read(src.size - 8, 8)
        if (end.size < 8 || String(end, 4, 4, Charsets.ISO_8859_1) != "SEFT") return null
        val unreadable = Trailer(src.size - 8, emptyList(), readable = false)
        val dirLength = le32(end, 0)
        val dirAt = src.size - 8 - dirLength
        if (dirLength < 12 || dirAt < 0) return unreadable
        val dir = src.read(dirAt, dirLength.toInt().coerceAtMost(12 + 12 * MAX_BLOCKS))
        if (dir.size < 12 || String(dir, 0, 4, Charsets.ISO_8859_1) != "SEFH") return unreadable
        val count = le32(dir, 8)
        if (count <= 0 || count > MAX_BLOCKS || 12 + 12 * count > dir.size) return unreadable
        val names = ArrayList<String>()
        var start = dirAt
        for (k in 0 until count.toInt()) {
            val e = 12 + 12 * k
            val back = le32(dir, e + 4)
            val at = dirAt - back
            if (back <= 0 || at < 0) return unreadable
            val head = src.read(at, 8)
            if (head.size < 8) return unreadable
            val nameLength = le32(head, 4)
            if (nameLength <= 0 || nameLength > MAX_NAME) return unreadable
            val name = src.read(at + 8, nameLength.toInt())
            if (name.size != nameLength.toInt()) return unreadable
            names += String(name, Charsets.ISO_8859_1)
            start = minOf(start, at)
        }
        return Trailer(start, names, readable = true)
    }

    fun kind(name: String): Kind = when {
        name.startsWith("MotionPhoto") -> Kind.MOTION
        name.startsWith("PhotoEditor") || name.contains("Re_Edit") -> Kind.EDIT_HISTORY
        name.startsWith("DualShot") || name.startsWith("Dual_Shot") || name.contains("Depth") || name.contains("LiveFocus") || name.contains("Live_Focus") -> Kind.PORTRAIT
        name in METADATA -> Kind.METADATA
        else -> Kind.OTHER
    }

    fun kindOf(t: Trailer): Kind {
        if (!t.readable) return Kind.OTHER
        return t.names.map(::kind).minByOrNull { it.ordinal } ?: Kind.METADATA
    }

    private fun le32(b: ByteArray, at: Int): Long =
        (b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24)
}

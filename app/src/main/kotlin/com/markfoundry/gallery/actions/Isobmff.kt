package com.markfoundry.gallery.actions

/**
 * A file this reader does not fully understand, or one that is damaged. Thrown inside the HEIF readers only and
 * caught at their public entry points ([HeifLayout.read], [HeifRotate.plan]): the caller then leaves the file alone.
 */
internal class HeifUnsupported(message: String) : Exception(message)

internal fun unsupported(message: String): Nothing = throw HeifUnsupported(message)

/** One ISO base media box. [start] to [end] is the whole box, header included; positions are in the reader's own frame. */
internal class IsoBox(val type: String, val start: Long, val headerLen: Int, val end: Long) {
    val body: Long get() = start + headerLen
    val size: Long get() = end - start
}

/**
 * Defensive reads of ISO base media (ISO/IEC 14496-12) boxes and fields for the HEIF rotate (docs/ROTATE.md). Every
 * size is checked against its container before anything is read, so a hostile or cut file ends in [HeifUnsupported],
 * never an exception of another kind and never a read past the end.
 */
internal object Isobmff {
    const val MAX_BOXES = 4096

    /**
     * The boxes from [from] to [to] of [src], in order. A size of 0 means "to [to]", 1 means a 64-bit size follows.
     * With [lenient], bytes after the first box that do not form another box are left unread (a file may end in data
     * of its own after its last box); without it they are an error.
     */
    fun boxes(src: ByteSource, from: Long, to: Long, lenient: Boolean = false): List<IsoBox> {
        val out = ArrayList<IsoBox>()
        var pos = from
        while (pos < to) {
            if (out.size >= MAX_BOXES) unsupported("more than $MAX_BOXES boxes")
            val room = to - pos
            val h = src.read(pos, 16)
            if (room < 8 || h.size < 8) {
                // Zero padding after the last box is not a box.
                if (h.all { it.toInt() == 0 } || (lenient && out.isNotEmpty())) break
                unsupported("cut box header at $pos")
            }
            var size = u32(h, 0)
            var header = 8
            if (size == 1L) {
                if (h.size < 16) unsupported("cut 64-bit box header at $pos")
                size = u64(h, 8)
                header = 16
            } else if (size == 0L) {
                size = room
            }
            val type = String(h, 4, 4, Charsets.ISO_8859_1)
            if (size < header || size > room) {
                if (lenient && out.isNotEmpty()) break
                unsupported("box '$type' of $size bytes at $pos does not fit ($room left)")
            }
            out += IsoBox(type, pos, header, pos + size)
            pos += size
        }
        return out
    }

    fun u16(b: ByteArray, at: Int): Int {
        if (at < 0 || at + 2 > b.size) unsupported("u16 at $at past ${b.size}")
        return ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)
    }

    fun u32(b: ByteArray, at: Int): Long {
        if (at < 0 || at + 4 > b.size) unsupported("u32 at $at past ${b.size}")
        return (u16(b, at).toLong() shl 16) or u16(b, at + 2).toLong()
    }

    fun u64(b: ByteArray, at: Int): Long {
        val hi = u32(b, at)
        val lo = u32(b, at + 4)
        // A size or offset above 2^62 is not a file anyone has; keep it positive so comparisons stay sound.
        if (hi >= 0x40000000L) unsupported("64-bit value too large")
        return (hi shl 32) or lo
    }

    /** An unsigned big-endian integer of [width] bytes (0, 1, 2, 4 or 8); 0 bytes read as 0. */
    fun uint(b: ByteArray, at: Int, width: Int): Long = when (width) {
        0 -> 0L
        1 -> if (at < 0 || at >= b.size) unsupported("u8 at $at past ${b.size}") else (b[at].toLong() and 0xFF)
        2 -> u16(b, at).toLong()
        4 -> u32(b, at)
        8 -> u64(b, at)
        else -> unsupported("integer width $width")
    }

    /** [value] as [width] big-endian bytes written at [at] (the value must fit). */
    fun putUint(b: ByteArray, at: Int, width: Int, value: Long) {
        if (width !in intArrayOf(1, 2, 4, 8) || at < 0 || at + width > b.size) unsupported("cannot write $width bytes at $at")
        if (value < 0 || (width < 8 && value ushr (8 * width) != 0L)) unsupported("$value does not fit in $width bytes")
        for (i in 0 until width) b[at + i] = (value ushr (8 * (width - 1 - i))).toByte()
    }

    fun be32(value: Long): ByteArray = ByteArray(4) { (value ushr (8 * (3 - it))).toByte() }

    /** A complete box: the 8-byte header ([type] and size), or the 16-byte one when the body is over 4 GB. */
    fun box(type: String, vararg parts: ByteArray): ByteArray = boxWith(8, type, *parts)

    /**
     * Like [box], but with the header length of a box this one replaces ([headerLen] 16 keeps the 64-bit size form), so a
     * rebuilt box has the length the planner counted on.
     */
    fun boxWith(headerLen: Int, type: String, vararg parts: ByteArray): ByteArray {
        require(type.length == 4) { "Isobmff.box: type '$type'" }
        val body = parts.sumOf { it.size.toLong() }
        val large = headerLen == 16 || body + 8 > 0xFFFFFFFFL
        val out = java.io.ByteArrayOutputStream((body + 16).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        if (large) {
            out.write(be32(1))
            out.write(type.toByteArray(Charsets.ISO_8859_1))
            out.write(be32((body + 16) ushr 32))
            out.write(be32((body + 16) and 0xFFFFFFFFL))
        } else {
            out.write(be32(body + 8))
            out.write(type.toByteArray(Charsets.ISO_8859_1))
        }
        for (p in parts) out.write(p)
        return out.toByteArray()
    }
}

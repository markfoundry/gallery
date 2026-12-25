package com.markfoundry.gallery.actions

import java.time.DateTimeException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * The EXIF capture-date tags "Write to the file" sets (ExifInterface's names): DateTimeOriginal and DateTimeDigitized
 * (ExifTool's CreateDate) as a wall-clock time, and their offsets from UTC. With the offset written, Android's media
 * scanner reads the exact instant back; without it, it drops the date of a file changed today (see `ExifCarry`).
 * DateTime (the time the file was last changed) and the sub-seconds stay as they are.
 */
object ExifDateTags {
    const val ORIGINAL = "DateTimeOriginal"
    const val DIGITIZED = "DateTimeDigitized"
    const val OFFSET_ORIGINAL = "OffsetTimeOriginal"
    const val OFFSET_DIGITIZED = "OffsetTimeDigitized"
    val ALL = listOf(ORIGINAL, DIGITIZED, OFFSET_ORIGINAL, OFFSET_DIGITIZED)

    private val wall = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.ROOT)
    private val offset = DateTimeFormatter.ofPattern("xxx", Locale.ROOT)

    /** The four values that say [ms] in [zone]: "2026:12:24 18:42:05" and "+05:30" (the zone's offset at that instant). */
    fun values(ms: Long, zone: ZoneId): Map<String, String> {
        val t = Instant.ofEpochMilli(ms).atZone(zone)
        val w = wall.format(t)
        val o = offset.format(t)
        return linkedMapOf(ORIGINAL to w, DIGITIZED to w, OFFSET_ORIGINAL to o, OFFSET_DIGITIZED to o)
    }

    /**
     * The zone a new date is written in: the file's own OffsetTimeOriginal when it has a readable one (the camera's
     * clock, so a shift moves its wall clock by the shift only), else [fallback] (the phone's).
     */
    fun zoneOf(tags: Map<String, String>, fallback: ZoneId): ZoneId {
        val o = tags[OFFSET_ORIGINAL]?.trim()?.trimEnd('\u0000') ?: return fallback
        return try {
            ZoneOffset.of(o)
        } catch (_: DateTimeException) {
            fallback
        }
    }

    /** The instant (whole seconds) DateTimeOriginal and its offset in [tags] stand for, or null when either is missing. */
    fun instant(tags: Map<String, String>): Long? {
        val w = tags[ORIGINAL]?.trim()?.take(19) ?: return null
        val o = tags[OFFSET_ORIGINAL]?.trim() ?: return null
        return try {
            OffsetDateTime.parse("${w.replaceFirst(':', '-').replaceFirst(':', '-').replace(' ', 'T')}$o").toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            null
        }
    }

    /** [tags] hold exactly [wanted] (each tag of [wanted] present with that value; ASCII padding ignored). */
    fun holds(tags: Map<String, String>, wanted: Map<String, String?>): Boolean =
        wanted.all { (tag, value) -> tags[tag]?.trimEnd('\u0000', ' ') == value?.trimEnd('\u0000', ' ') }
}

/**
 * Writes EXIF dates into a JPEG in place, the way the rotate writes its orientation (`JpegOrientation`): when every tag
 * to write is already an ASCII entry of exactly the new value's length (20 bytes for a date, 7 for an offset, which is
 * what cameras write), only those bytes change. Nothing in the file moves, so a Motion Photo's video, an Ultra HDR
 * gain map and every other tag stay byte for byte, and the image data hash is unchanged. Anything else (a tag that is
 * missing, another length, not a JPEG) returns null and the caller rewrites the EXIF block (ExifInterface). Pure, so
 * it runs on the JVM.
 */
object ExifDatePatch {
    private const val EXIF_IFD = 0x8769
    private const val ASCII = 2
    private const val LONG = 4

    private val TAGS = mapOf(
        ExifDateTags.ORIGINAL to 0x9003,
        ExifDateTags.DIGITIZED to 0x9004,
        ExifDateTags.OFFSET_ORIGINAL to 0x9011,
        ExifDateTags.OFFSET_DIGITIZED to 0x9012,
    )

    /** One ASCII entry of the Exif IFD: its value's file offset and length. */
    private class Slot(val offset: Long, val count: Int)

    /** The patches that set [values] (tag to value), or null when any of them cannot be written in place. */
    fun plan(src: ByteSource, values: Map<String, String>): List<Patch>? {
        if (values.isEmpty() || values.keys.any { it !in TAGS }) return null
        val slots = slots(src) ?: return null
        return values.map { (tag, value) ->
            val slot = slots[TAGS.getValue(tag)] ?: return null
            val bytes = (value + "\u0000").toByteArray(Charsets.ISO_8859_1)
            if (bytes.size != slot.count || value.any { it.code > 0x7E || it.code < 0x20 }) return null
            Patch(slot.offset, bytes)
        }
    }

    /** The date tags this reads in place (missing ones absent), without their NUL. */
    fun read(src: ByteSource): Map<String, String> {
        val slots = slots(src) ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for ((tag, code) in TAGS) {
            val slot = slots[code] ?: continue
            out[tag] = String(src.read(slot.offset, slot.count), Charsets.ISO_8859_1).trimEnd('\u0000')
        }
        return out
    }

    /** The out-of-line ASCII entries of the first EXIF block's Exif IFD, by tag; null when it has none. */
    private fun slots(src: ByteSource): Map<Int, Slot>? {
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

    private fun inTiff(src: ByteSource, t0: Long, limit: Long): Map<Int, Slot>? {
        val h = src.read(t0, 8)
        if (h.size < 8) return null
        val little = when (String(h, 0, 2, Charsets.ISO_8859_1)) {
            "II" -> true
            "MM" -> false
            else -> return null
        }
        if (u16(h, 2, little) != 42) return null
        val ifd0 = entries(src, t0, t0 + u32(h, 4, little), limit, little) ?: return null
        val pointer = ifd0.firstOrNull { u16(it, 0, little) == EXIF_IFD && u16(it, 2, little) == LONG && u32(it, 4, little) == 1L } ?: return null
        val exif = entries(src, t0, t0 + u32(pointer, 8, little), limit, little) ?: return null
        val out = HashMap<Int, Slot>()
        for (e in exif) {
            val tag = u16(e, 0, little)
            if (tag !in TAGS.values || u16(e, 2, little) != ASCII) continue
            val count = u32(e, 4, little)
            // Values of 4 bytes or fewer sit inside the entry; none of these tags is that short.
            if (count <= 4 || count > 64) continue
            val at = t0 + u32(e, 8, little)
            if (at < t0 || at + count > limit) continue
            out[tag] = Slot(at, count.toInt())
        }
        return out
    }

    /** The 12-byte entries of the IFD at [at], each inside the block; null when it runs past [limit]. */
    private fun entries(src: ByteSource, t0: Long, at: Long, limit: Long, little: Boolean): List<ByteArray>? {
        if (at < t0 || at + 2 > limit) return null
        val n = u16(src.read(at, 2).takeIf { it.size == 2 } ?: return null, 0, little)
        if (n > 1000 || at + 2 + 12L * n > limit) return null
        return (0 until n).map { i -> src.read(at + 2 + 12L * i, 12).takeIf { it.size == 12 } ?: return null }
    }

    private fun u16(b: ByteArray, i: Int, little: Boolean): Int =
        if (little) (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) else ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)

    private fun u32(b: ByteArray, i: Int, little: Boolean): Long =
        if (little) (u16(b, i, true).toLong()) or (u16(b, i + 2, true).toLong() shl 16) else (u16(b, i, false).toLong() shl 16) or u16(b, i + 2, false).toLong()
}

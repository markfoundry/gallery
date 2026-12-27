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
 * The EXIF date tags "Write to the file" sets (ExifInterface's names): DateTimeOriginal, DateTimeDigitized (ExifTool's
 * CreateDate) and DateTime (IFD0, ExifTool's ModifyDate) as a wall-clock time, and their offsets from UTC. A camera writes
 * the three dates equal, and apps read different ones first: this app and Android's media scanner read DateTimeOriginal
 * with its offset (with the offset the scanner reads the exact instant back; without it, it drops the date of a file
 * changed today, see `ExifCarry`), others fall back to CreateDate or DateTime, and Google Drive documents its photo time as
 * the EXIF DateTime. So a set date moves every one of them the file holds ([forFile]), as ExifTool's AllDates does: any of
 * them left behind would be a second date in the file that says otherwise. Only DateTimeOriginal and its offset are added
 * when missing; DateTime is never given the time of the edit. The sub-seconds and the GPS time stamp stay as they are.
 * ExifInterface (1.4.2) reports DateTimeOriginal as DateTime too when a file has no DateTime, and its rewrite writes that one into the
 * file: a JPEG's own EXIF block says whether DateTime is really there ([ExifDatePatch.hasDateTime]), and one that is not is neither moved
 * nor left behind by a rewrite ([FileDates]). A PNG's or a WebP's cannot be told apart from a real one: such a file that has
 * DateTimeOriginal and no DateTime gains a DateTime with the new date when it is rewritten, and keeps one with the old date after Undo.
 */
object ExifDateTags {
    const val ORIGINAL = "DateTimeOriginal"
    const val DIGITIZED = "DateTimeDigitized"
    const val DATE_TIME = "DateTime"
    const val OFFSET_ORIGINAL = "OffsetTimeOriginal"
    const val OFFSET_DIGITIZED = "OffsetTimeDigitized"
    const val OFFSET = "OffsetTime"
    val ALL = listOf(ORIGINAL, DIGITIZED, DATE_TIME, OFFSET_ORIGINAL, OFFSET_DIGITIZED, OFFSET)

    /** What Android's scanner and this app need to read the date back: written even into a file that does not have them yet. */
    private val NEEDED = setOf(ORIGINAL, OFFSET_ORIGINAL)

    private val wall = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.ROOT)
    private val offset = DateTimeFormatter.ofPattern("xxx", Locale.ROOT)

    /** The values of every date tag ([ALL]) that say [ms] in [zone]: "2026:12:24 18:42:05" and "+05:30" (the zone's offset at that instant). */
    fun values(ms: Long, zone: ZoneId): Map<String, String> {
        val t = Instant.ofEpochMilli(ms).atZone(zone)
        val w = wall.format(t)
        val o = offset.format(t)
        return linkedMapOf(ORIGINAL to w, DIGITIZED to w, DATE_TIME to w, OFFSET_ORIGINAL to o, OFFSET_DIGITIZED to o, OFFSET to o)
    }

    /**
     * What a set date writes into a file that holds [now] (its date tags, missing ones absent): [values] for each date tag it holds, and
     * DateTimeOriginal with its offset whether it holds them or not. Nothing else is added, so a camera's file keeps its layout and is
     * changed in place ([ExifDatePatch]), and Undo puts exactly these tags back.
     */
    fun forFile(ms: Long, zone: ZoneId, now: Map<String, String>): Map<String, String> =
        values(ms, zone).filterKeys { it in NEEDED || it in now }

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

    /** DateTime is an entry of IFD0; the others are entries of the Exif IFD. */
    private const val DATE_TIME = 0x0132

    private val TAGS = mapOf(
        ExifDateTags.ORIGINAL to 0x9003,
        ExifDateTags.DIGITIZED to 0x9004,
        ExifDateTags.DATE_TIME to DATE_TIME,
        ExifDateTags.OFFSET_ORIGINAL to 0x9011,
        ExifDateTags.OFFSET_DIGITIZED to 0x9012,
        ExifDateTags.OFFSET to 0x9010,
    )

    /** One ASCII entry: its value's file offset and length. */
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

    /**
     * Whether the first EXIF block has a DateTime entry of any kind, in IFD0, the Exif IFD or the thumbnail's IFD1 (every place ExifInterface
     * reads one from); null when there is no EXIF block this can read. ExifInterface reports DateTimeOriginal as DateTime for a file that has
     * none, and writes it into any file it rewrites ([FileDates]).
     */
    fun hasDateTime(src: ByteSource): Boolean? {
        val t = tiff(src) ?: return null
        val ifd0 = entries(src, t.t0, t.ifd0, t.limit, t.little) ?: return null
        fun has(ifd: List<ByteArray>, tag: Int = DATE_TIME) = ifd.any { u16(it, 0, t.little) == tag }
        val exif = if (has(ifd0, EXIF_IFD)) exifIfd(src, t, ifd0) ?: return null else emptyList()
        if (has(ifd0) || has(exif)) return true
        val next = src.read(t.ifd0 + 2 + 12L * ifd0.size, 4).takeIf { it.size == 4 }?.let { u32(it, 0, t.little) } ?: return null
        if (next == 0L) return false
        return has(entries(src, t.t0, t.t0 + next, t.limit, t.little) ?: return null)
    }

    /** A TIFF block: where it starts ([t0]) and ends, its byte order, and where IFD0 is. */
    private class Tiff(val t0: Long, val limit: Long, val little: Boolean, val ifd0: Long)

    /** The out-of-line ASCII date entries of the first EXIF block (DateTime in IFD0, the rest in the Exif IFD), by tag; null when it has none. */
    private fun slots(src: ByteSource): Map<Int, Slot>? = tiff(src)?.let { inTiff(src, it) }

    /** The TIFF block of the first EXIF block of a JPEG; null when there is none. */
    private fun tiff(src: ByteSource): Tiff? {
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
                if (head.size == 6 && String(head, Charsets.ISO_8859_1) == "Exif\u0000\u0000") return header(src, pos + 10, pos + 2 + len)
            }
            pos += 2 + len
        }
    }

    private fun header(src: ByteSource, t0: Long, limit: Long): Tiff? {
        val h = src.read(t0, 8)
        if (h.size < 8) return null
        val little = when (String(h, 0, 2, Charsets.ISO_8859_1)) {
            "II" -> true
            "MM" -> false
            else -> return null
        }
        if (u16(h, 2, little) != 42) return null
        return Tiff(t0, limit, little, t0 + u32(h, 4, little))
    }

    /** The entries of the Exif IFD [ifd0] points to; null when there is no pointer or it leads nowhere. */
    private fun exifIfd(src: ByteSource, t: Tiff, ifd0: List<ByteArray>): List<ByteArray>? {
        val pointer = ifd0.firstOrNull { u16(it, 0, t.little) == EXIF_IFD && u16(it, 2, t.little) == LONG && u32(it, 4, t.little) == 1L } ?: return null
        return entries(src, t.t0, t.t0 + u32(pointer, 8, t.little), t.limit, t.little)
    }

    private fun inTiff(src: ByteSource, t: Tiff): Map<Int, Slot>? {
        val little = t.little
        val ifd0 = entries(src, t.t0, t.ifd0, t.limit, little) ?: return null
        val exif = exifIfd(src, t, ifd0) ?: return null
        val out = HashMap<Int, Slot>()
        for ((e, inIfd0) in ifd0.map { it to true } + exif.map { it to false }) {
            val tag = u16(e, 0, little)
            if (tag !in TAGS.values || (tag == DATE_TIME) != inIfd0 || u16(e, 2, little) != ASCII) continue
            val count = u32(e, 4, little)
            // Values of 4 bytes or fewer sit inside the entry; none of these tags is that short.
            if (count <= 4 || count > 64) continue
            val at = t.t0 + u32(e, 8, little)
            if (at < t.t0 || at + count > t.limit) continue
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

package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.MotionPhotoReader
import java.util.zip.CRC32
import java.util.zip.Inflater

/** Random reads from a file: a FileChannel on the phone, a byte array in tests. Fewer bytes come back at the end. */
interface ByteSource {
    val size: Long
    fun read(offset: Long, length: Int): ByteArray
}

class ArraySource(private val bytes: ByteArray) : ByteSource {
    override val size: Long get() = bytes.size.toLong()
    override fun read(offset: Long, length: Int): ByteArray {
        if (offset < 0 || offset >= bytes.size || length <= 0) return ByteArray(0)
        return bytes.copyOfRange(offset.toInt(), minOf(bytes.size.toLong(), offset + length).toInt())
    }
}

/** [bytes] written at [offset], replacing as many bytes: nothing in the file moves. */
class Patch(val offset: Long, val bytes: ByteArray)

/** What [LocationStrip.plan] found. */
sealed interface StripPlan {
    /** The whole container was read and holds no location. */
    data object Clean : StripPlan

    /** Location found; writing [patches] over a copy removes it without moving a byte (pixels and video untouched). */
    class Strip(val patches: List<Patch>) : StripPlan

    /** Not a format read here, damaged, or the location cannot be removed in place: the file keeps its location. */
    class Unsupported(val reason: String) : StripPlan
}

/**
 * Finds where a photo or video stores where it was taken, and how to blank it in place (review P1 #5). Every change
 * keeps the file's length and layout, so the picture data, a Motion Photo's video and an Ultra HDR gain map stay
 * byte-identical; nothing is decoded or re-encoded.
 *
 * - EXIF (JPEG APP1, PNG eXIf, WebP EXIF, HEIC/AVIF Exif item, TIFF and DNG): every entry of the GPS IFD and the
 *   values it points to are zeroed and the IFD is left empty; the rest of the EXIF (date, orientation) stays.
 * - XMP (JPEG main and extended packets, PNG iTXt/tEXt, WebP XMP, HEIC/AVIF XMP item, MP4 XMP boxes, TIFF tag 700):
 *   GPS, latitude/longitude and place-name properties (City, State, Country, Location...) are overwritten with
 *   spaces, which keeps the XML valid. A compressed PNG XMP chunk with a location is turned into an unknown
 *   ancillary chunk (ignored by every reader).
 * - MP4, MOV, 3GP (also the video inside a Motion Photo): the `©xyz` and `loci` boxes and QuickTime
 *   `com.apple.quicktime.location.*` items become `free` boxes with zeroed contents.
 * - GIF: XMP inside a GIF cannot be changed in place without breaking the file, so one with a location is reported
 *   as [StripPlan.Unsupported].
 * Not read: maker notes, vendor trailers after the image, and images inside a JPEG that its MPF index does not list.
 */
object LocationStrip {
    /** Bigger XMP packets are not scanned (they are not real photo metadata). */
    private const val MAX_XMP = 8 * 1024 * 1024
    private const val MAX_GIF = 64L * 1024 * 1024

    fun plan(src: ByteSource): StripPlan {
        val head = src.read(0, 16)
        val out = Collector(src)
        try {
            when {
                head.startsWith(0xFF, 0xD8) -> Jpeg.scan(src, 0, out, motion = true)
                head.startsWith(0x89, 'P'.code, 'N'.code, 'G'.code) -> Png.scan(src, out)
                head.ascii(0, 4) == "RIFF" && head.ascii(8, 4) == "WEBP" -> Webp.scan(src, out)
                head.ascii(0, 4) == "II*\u0000" || head.ascii(0, 4) == "MM\u0000*" -> Tiff.strip(src, 0, src.size, out)
                head.ascii(4, 4) == "ftyp" -> Iso.scan(src, 0, src.size, out)
                head.ascii(0, 3) == "GIF" -> Gif.scan(src, out)
                else -> return StripPlan.Unsupported("unknown format")
            }
            return out.result()
        } catch (e: Malformed) {
            return StripPlan.Unsupported(e.message ?: "damaged")
        } catch (e: RuntimeException) {
            // Offsets that point nowhere in a damaged file: never a crash, just "cannot strip".
            return StripPlan.Unsupported("damaged: ${e.javaClass.simpleName}")
        }
    }

    /** True when [src] (the bytes that will be shared) holds no location this can find. */
    fun isClean(src: ByteSource): Boolean = plan(src) == StripPlan.Clean

    // ---- shared ------------------------------------------------------------------------------------------------

    private class Malformed(message: String) : Exception(message)

    private fun malformed(message: String): Nothing = throw Malformed(message)

    private fun ByteArray.startsWith(vararg b: Int) = size >= b.size && b.indices.all { this[it] == b[it].toByte() }

    private fun ByteArray.ascii(at: Int, n: Int): String = if (size < at + n) "" else String(this, at, n, Charsets.ISO_8859_1)

    private fun ByteArray.be16(at: Int) = ((this[at].toInt() and 0xFF) shl 8) or (this[at + 1].toInt() and 0xFF)

    private fun ByteArray.be32(at: Int): Long = (be16(at).toLong() shl 16) or be16(at + 2).toLong()

    private fun ByteArray.le32(at: Int): Long =
        (this[at].toLong() and 0xFF) or ((this[at + 1].toLong() and 0xFF) shl 8) or ((this[at + 2].toLong() and 0xFF) shl 16) or ((this[at + 3].toLong() and 0xFF) shl 24)

    private fun ByteSource.exact(offset: Long, length: Int): ByteArray =
        read(offset, length).also { if (it.size != length) malformed("short read at $offset") }

    /** Patches as they are found, the PNG chunks whose CRC must follow, and why stripping is not possible. */
    private class Collector(val src: ByteSource) {
        val patches = ArrayList<Patch>()
        /** PNG chunks (type and data start, their length, where the CRC is) whose CRC must match the patched bytes. */
        val crcs = ArrayList<Triple<Long, Long, Long>>()
        var unsupported: String? = null

        fun zero(offset: Long, length: Long) {
            if (length <= 0) return
            if (length > Int.MAX_VALUE) malformed("value too large")
            patches += Patch(offset, ByteArray(length.toInt()))
        }

        fun write(offset: Long, bytes: ByteArray) {
            patches += Patch(offset, bytes)
        }

        /** Blanks location properties in one XMP packet stored in [pieces] (file offset, length), in order. */
        fun xmp(pieces: List<Pair<Long, Int>>) {
            val total = pieces.sumOf { it.second.toLong() }
            if (total <= 0) return
            if (total > MAX_XMP) {
                unsupported = "XMP too large"
                return
            }
            val text = StringBuilder()
            for ((at, n) in pieces) text.append(String(src.exact(at, n), Charsets.ISO_8859_1))
            if (text.indexOf("\u0000") in 0 until minOf(text.length, 256)) {
                unsupported = "UTF-16 XMP"
                return
            }
            for (range in Xmp.locationRanges(text)) {
                // Map the range in the joined text back to the pieces it spans.
                var base = 0L
                for ((at, n) in pieces) {
                    val s = maxOf(range.first.toLong(), base)
                    val e = minOf(range.last + 1L, base + n)
                    if (s < e) patches += Patch(at + (s - base), ByteArray((e - s).toInt()) { ' '.code.toByte() })
                    base += n
                }
            }
        }

        fun result(): StripPlan {
            unsupported?.let { return StripPlan.Unsupported(it) }
            if (patches.isEmpty()) return StripPlan.Clean
            for ((start, length, crcAt) in crcs) {
                val inside = patches.filter { it.offset < start + length && it.offset + it.bytes.size > start }
                if (inside.isEmpty()) continue
                val region = src.exact(start, length.toInt())
                for (p in inside) {
                    for (i in p.bytes.indices) {
                        val at = p.offset + i - start
                        if (at in 0 until length) region[at.toInt()] = p.bytes[i]
                    }
                }
                val crc = CRC32().apply { update(region) }.value
                patches += Patch(crcAt, byteArrayOf((crc shr 24).toByte(), (crc shr 16).toByte(), (crc shr 8).toByte(), crc.toByte()))
            }
            return StripPlan.Strip(patches.sortedBy { it.offset })
        }
    }

    // ---- XMP ---------------------------------------------------------------------------------------------------

    internal object Xmp {
        /** Property names that say where: any GPS field, latitude/longitude/altitude, and IPTC/Photoshop place names. */
        private const val NAME = """[A-Za-z][\w.-]*:(?:[Gg][Pp][Ss]\w*|\w*(?:Latitude|Longitude|Longtitude|Altitude)\w*|City|State|Country|CountryCode|CountryName|ProvinceState|Sublocation|Location|LocationCreated|LocationShown|WorldRegion)"""
        private val attribute = Regex("""(?<=[\s"'])$NAME\s*=\s*(?:"[^"]*"|'[^']*')""")
        private val element = Regex("""<($NAME)(?:\s[^>]*?)?(?:/>|>.*?</\1\s*>)""", RegexOption.DOT_MATCHES_ALL)

        fun locationRanges(text: CharSequence): List<IntRange> =
            (attribute.findAll(text) + element.findAll(text)).map { it.range }.toList()

        fun hasLocation(text: CharSequence): Boolean = attribute.containsMatchIn(text) || element.containsMatchIn(text)
    }

    // ---- TIFF (EXIF) -------------------------------------------------------------------------------------------

    private object Tiff {
        private const val GPS_IFD = 0x8825
        private const val XMP_TAG = 0x02BC

        private fun typeSize(type: Int): Long = when (type) {
            1, 2, 6, 7 -> 1
            3, 8 -> 2
            4, 9, 11, 13 -> 4
            5, 10, 12 -> 8
            else -> malformed("TIFF type $type")
        }

        /** The TIFF block whose header is at [t0] and which ends before [limit]. */
        fun strip(src: ByteSource, t0: Long, limit: Long, out: Collector) {
            val h = src.exact(t0, 8)
            val little = when (h.ascii(0, 2)) {
                "II" -> true
                "MM" -> false
                else -> malformed("TIFF byte order")
            }
            fun bytes(off: Long, n: Int): ByteArray {
                if (off < 0 || t0 + off + n > limit) malformed("TIFF offset $off outside")
                return src.exact(t0 + off, n)
            }
            fun u16(off: Long): Int = bytes(off, 2).let { if (little) (it[0].toInt() and 0xFF) or ((it[1].toInt() and 0xFF) shl 8) else it.be16(0) }
            fun u32(off: Long): Long = bytes(off, 4).let { if (little) it.le32(0) else it.be32(0) }

            if (u16(2) != 42) malformed("TIFF magic")
            val ifd0 = u32(4)
            val n = u16(ifd0)
            if (n > 1000) malformed("TIFF IFD0 size")
            var gps: Long? = null
            for (i in 0 until n) {
                val e = ifd0 + 2 + 12L * i
                when (u16(e)) {
                    GPS_IFD -> gps = u32(e + 8)
                    XMP_TAG -> {
                        val len = typeSize(u16(e + 2)) * u32(e + 4)
                        val at = if (len <= 4) e + 8 else u32(e + 8)
                        if (len > MAX_XMP || t0 + at + len > limit) malformed("TIFF XMP outside") else out.xmp(listOf(t0 + at to len.toInt()))
                    }
                }
            }
            val g = gps ?: return
            val m = u16(g)
            if (m > 500) malformed("GPS IFD size")
            for (j in 0 until m) {
                val e = g + 2 + 12L * j
                val size = typeSize(u16(e + 2)) * u32(e + 4)
                if (size > 4) {
                    val at = u32(e + 8)
                    if (t0 + at + size > limit) malformed("GPS value outside")
                    out.zero(t0 + at, size)
                }
                bytes(e, 12)
                out.zero(t0 + e, 12)
            }
            // An empty GPS IFD: readers see no location; the pointer to it stays valid.
            if (m > 0) out.zero(t0 + g, 2)
        }
    }

    // ---- JPEG --------------------------------------------------------------------------------------------------

    private object Jpeg {
        private const val EXIF = "Exif\u0000\u0000"
        private const val XMP = "http://ns.adobe.com/xap/1.0/\u0000"
        private const val XMP_EXT = "http://ns.adobe.com/xmp/extension/\u0000"
        private const val MPF = "MPF\u0000"

        /** The image starting at [start]; [motion]: also the video a Motion Photo appends. */
        fun scan(src: ByteSource, start: Long, out: Collector, motion: Boolean) {
            val extended = LinkedHashMap<String, MutableList<Triple<Long, Long, Int>>>() // guid -> (part offset, file offset, length)
            var mpf: Long? = null
            var pos = start + 2
            while (true) {
                val m = src.read(pos, 4)
                if (m.size < 2) malformed("JPEG ends in the header")
                if (m[0] != 0xFF.toByte()) malformed("JPEG marker at $pos")
                val marker = m[1].toInt() and 0xFF
                when {
                    marker == 0xFF -> pos += 1
                    marker == 0xDA || marker == 0xD9 -> break
                    marker == 0x01 || marker in 0xD0..0xD7 -> pos += 2
                    else -> {
                        if (m.size < 4) malformed("JPEG segment length")
                        val len = m.be16(2)
                        if (len < 2) malformed("JPEG segment length")
                        val body = pos + 4
                        val bodyLen = len - 2
                        if (marker == 0xE1 || marker == 0xE2) {
                            val id = src.read(body, minOf(bodyLen, 80))
                            val tag = String(id, Charsets.ISO_8859_1)
                            when {
                                marker == 0xE1 && tag.startsWith(EXIF) -> Tiff.strip(src, body + EXIF.length, body + bodyLen, out)
                                marker == 0xE1 && tag.startsWith(XMP) -> out.xmp(listOf(body + XMP.length to bodyLen - XMP.length))
                                marker == 0xE1 && tag.startsWith(XMP_EXT) && bodyLen >= XMP_EXT.length + 40 -> {
                                    val guid = tag.substring(XMP_EXT.length, minOf(tag.length, XMP_EXT.length + 32))
                                    val part = src.exact(body + XMP_EXT.length + 36, 4).be32(0)
                                    val data = body + XMP_EXT.length + 40
                                    extended.getOrPut(guid) { ArrayList() } += Triple(part, data, bodyLen - XMP_EXT.length - 40)
                                }
                                marker == 0xE2 && tag.startsWith(MPF) -> mpf = body + MPF.length
                            }
                        }
                        pos += 2 + len
                    }
                }
            }
            for (parts in extended.values) out.xmp(parts.sortedBy { it.first }.map { it.second to it.third })
            mpf?.let { secondaries(src, it, out) }
            if (motion) {
                val head = src.read(0, MotionPhotoReader.HEAD_BYTES)
                val clip = MotionPhotoReader.locate(head, src.size) { p, n -> src.read(p, n).takeIf { it.isNotEmpty() } }
                if (clip != null) Iso.scan(src, clip.offset, clip.offset + clip.length, out)
            }
        }

        /** The other images an MPF index lists (Ultra HDR gain map, depth maps): their own EXIF and XMP. */
        private fun secondaries(src: ByteSource, t0: Long, out: Collector) {
            val h = src.read(t0, 8)
            if (h.size < 8) return
            val little = h.ascii(0, 2) == "II"
            fun u16(b: ByteArray, i: Int) = if (little) (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) else b.be16(i)
            fun u32(b: ByteArray, i: Int) = if (little) b.le32(i) else b.be32(i)
            val ifd = u32(h, 4)
            val count = src.read(t0 + ifd, 2).takeIf { it.size == 2 }?.let { u16(it, 0) } ?: return
            for (i in 0 until minOf(count, 64)) {
                val e = src.read(t0 + ifd + 2 + 12L * i, 12)
                if (e.size < 12 || u16(e, 0) != 0xB002) continue
                val n = u32(e, 4).toInt()
                val entries = src.read(t0 + u32(e, 8), n)
                for (k in 1 until entries.size / 16) {
                    val offset = u32(entries, k * 16 + 8)
                    if (offset <= 0) continue
                    val at = t0 + offset
                    if (src.read(at, 2).startsWith(0xFF, 0xD8)) scan(src, at, out, motion = false)
                }
            }
        }
    }

    // ---- PNG ---------------------------------------------------------------------------------------------------

    private object Png {
        private const val XMP_KEY = "XML:com.adobe.xmp"

        /** A private, ancillary, safe-to-copy chunk type that every reader skips. */
        private val SKIP = "nuLl".toByteArray(Charsets.ISO_8859_1)

        fun scan(src: ByteSource, out: Collector) {
            var pos = 8L
            while (true) {
                val h = src.read(pos, 8)
                if (h.size < 8) malformed("PNG ends without IEND")
                val len = h.be32(0)
                val type = h.ascii(4, 4)
                if (pos + 12 + len > src.size) malformed("PNG chunk $type outside")
                val data = pos + 8
                when (type) {
                    "IEND" -> return
                    "eXIf" -> {
                        out.crcs += Triple(pos + 4, 4 + len, data + len)
                        val prefix = if (src.read(data, 6).ascii(0, 6) == "Exif\u0000\u0000") 6 else 0
                        Tiff.strip(src, data + prefix, data + len, out)
                    }
                    "iTXt", "tEXt", "zTXt" -> text(src, pos, type, len, out)
                }
                pos += 12 + len
            }
        }

        private fun text(src: ByteSource, pos: Long, type: String, len: Long, out: Collector) {
            val data = pos + 8
            val head = src.read(data, minOf(len, 128L).toInt())
            val keyEnd = head.zeroAt(0)
            if (keyEnd < 0 || String(head, 0, keyEnd, Charsets.ISO_8859_1) != XMP_KEY) return
            if (len > MAX_XMP) {
                out.unsupported = "PNG XMP too large"
                return
            }
            out.crcs += Triple(pos + 4, 4 + len, data + len)
            var at = keyEnd + 1
            val compressed = when (type) {
                "tEXt" -> false
                "zTXt" -> true.also { at += 1 }
                else -> {
                    val flag = head.getOrNull(at)?.toInt() ?: malformed("PNG iTXt")
                    at += 2
                    val body = src.exact(data, len.toInt())
                    // Language tag and translated keyword, each ending in a zero byte.
                    repeat(2) { at = body.zeroAt(at).let { z -> if (z < 0) malformed("PNG iTXt") else z + 1 } }
                    flag != 0
                }
            }
            if (!compressed) {
                out.xmp(listOf(data + at to (len - at).toInt()))
                return
            }
            val text = inflate(src.exact(data + at, (len - at).toInt())) ?: run {
                out.unsupported = "PNG XMP cannot be read"
                return
            }
            if (Xmp.hasLocation(text)) {
                // Compressed text cannot be blanked in place: the chunk becomes one readers skip, its contents zeroed.
                out.write(pos + 4, SKIP)
                out.zero(data, len)
            }
        }

        private fun ByteArray.zeroAt(from: Int): Int {
            for (i in from until size) if (this[i].toInt() == 0) return i
            return -1
        }

        private fun inflate(bytes: ByteArray): String? = try {
            val inflater = Inflater()
            inflater.setInput(bytes)
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                out.write(buf, 0, n)
                if (out.size() > MAX_XMP) return null
            }
            inflater.end()
            out.toString("ISO-8859-1")
        } catch (_: Exception) {
            null
        }
    }

    // ---- WebP --------------------------------------------------------------------------------------------------

    private object Webp {
        fun scan(src: ByteSource, out: Collector) {
            val end = minOf(src.size, 8 + src.exact(4, 4).le32(0))
            var pos = 12L
            while (pos + 8 <= end) {
                val h = src.exact(pos, 8)
                val type = h.ascii(0, 4)
                val len = h.le32(4)
                val data = pos + 8
                if (data + len > end) malformed("WebP chunk $type outside")
                when (type) {
                    "EXIF" -> {
                        val prefix = if (src.read(data, 6).ascii(0, 6) == "Exif\u0000\u0000") 6 else 0
                        Tiff.strip(src, data + prefix, data + len, out)
                    }
                    "XMP " -> if (len > MAX_XMP) out.unsupported = "WebP XMP too large" else out.xmp(listOf(data to len.toInt()))
                }
                pos = data + len + (len and 1)
            }
        }
    }

    // ---- ISO base media (HEIC, AVIF, MP4, MOV, 3GP) ------------------------------------------------------------

    private object Iso {
        private val XMP_UUID = byteArrayOf(
            0xBE.toByte(), 0x7A, 0xCF.toByte(), 0xCB.toByte(), 0x97.toByte(), 0xA9.toByte(), 0x42, 0xE8.toByte(),
            0x9C.toByte(), 0x71, 0x99.toByte(), 0x94.toByte(), 0x91.toByte(), 0xE3.toByte(), 0xAF.toByte(), 0xAC.toByte(),
        )
        private const val XYZ = "©xyz"
        private val FREE = "free".toByteArray(Charsets.ISO_8859_1)
        private val containers = setOf("moov", "trak", "udta", "ilst")

        class Box(val start: Long, val headerLen: Int, val end: Long, val type: String) {
            val body: Long get() = start + headerLen
        }

        fun boxes(src: ByteSource, from: Long, to: Long): List<Box> {
            val list = ArrayList<Box>()
            var pos = from
            while (pos + 8 <= to) {
                val h = src.exact(pos, 8)
                val size32 = h.be32(0)
                val type = h.ascii(4, 4)
                val (header, size) = when (size32) {
                    0L -> 8 to (to - pos)
                    1L -> 16 to src.exact(pos + 8, 8).let { (it.be32(0) shl 32) or it.be32(4) }
                    else -> 8 to size32
                }
                if (size < header || pos + size > to) malformed("box $type outside its parent")
                list += Box(pos, header, pos + size, type)
                pos += size
            }
            return list
        }

        fun scan(src: ByteSource, from: Long, to: Long, out: Collector) {
            for (box in boxes(src, from, to)) {
                when (box.type) {
                    "meta" -> {
                        heif(src, box, out)
                        quickTimeMeta(src, box, out)
                    }
                    "moov" -> movie(src, box, out)
                    "uuid" -> uuid(src, box, out)
                }
            }
        }

        private fun uuid(src: ByteSource, box: Box, out: Collector) {
            if (box.end - box.body >= 16 && src.exact(box.body, 16).contentEquals(XMP_UUID)) {
                out.xmp(listOf(box.body + 16 to (box.end - box.body - 16).toInt()))
            }
        }

        /** Where a meta box's children start: after version and flags in ISO files, at once in QuickTime ones. */
        private fun metaChildren(src: ByteSource, box: Box): Long =
            if (src.read(box.body + 4, 4).ascii(0, 4) == "hdlr") box.body else box.body + 4

        private fun toFree(box: Box, out: Collector) {
            out.write(box.start + 4, FREE)
            out.zero(box.body, box.end - box.body)
        }

        private fun movie(src: ByteSource, parent: Box, out: Collector) {
            for (box in boxes(src, parent.body, parent.end)) {
                when (box.type) {
                    XYZ, "loci" -> toFree(box, out)
                    "XMP_" -> out.xmp(listOf(box.body to (box.end - box.body).toInt()))
                    "uuid" -> uuid(src, box, out)
                    "meta" -> quickTimeMeta(src, box, out)
                    in containers -> movie(src, box, out)
                }
            }
        }

        /** QuickTime metadata: `keys` names the items of `ilst` by index; the location ones become free boxes. */
        private fun quickTimeMeta(src: ByteSource, meta: Box, out: Collector) {
            val children = boxes(src, metaChildren(src, meta), meta.end)
            val locationKeys = HashSet<Long>()
            children.firstOrNull { it.type == "keys" }?.let { keys ->
                val count = src.exact(keys.body + 4, 4).be32(0)
                var at = keys.body + 8
                for (index in 1..count) {
                    if (at + 8 > keys.end) malformed("keys outside")
                    val size = src.exact(at, 4).be32(0)
                    if (size < 8 || at + size > keys.end) malformed("key outside")
                    val name = String(src.exact(at + 8, (size - 8).toInt()), Charsets.ISO_8859_1)
                    if (name.contains("location", ignoreCase = true)) locationKeys += index
                    at += size
                }
            }
            for (box in children) {
                if (box.type != "ilst") {
                    if (box.type == XYZ) toFree(box, out)
                    continue
                }
                for (item in boxes(src, box.body, box.end)) {
                    val index = src.exact(item.start + 4, 4).be32(0)
                    if (index in locationKeys || item.type == XYZ) toFree(item, out)
                }
            }
        }

        /** HEIF and AVIF: the Exif item (EXIF with GPS) and XMP items, found through iinf and iloc. */
        private fun heif(src: ByteSource, meta: Box, out: Collector) {
            val children = boxes(src, metaChildren(src, meta), meta.end)
            val idat = children.firstOrNull { it.type == "idat" }?.body
            val types = HashMap<Long, String>()
            children.firstOrNull { it.type == "iinf" }?.let { iinf ->
                val version = src.exact(iinf.body, 1)[0].toInt()
                val first = iinf.body + 4 + if (version == 0) 2 else 4
                for (infe in boxes(src, first, iinf.end).filter { it.type == "infe" }) {
                    val b = src.exact(infe.body, minOf(infe.end - infe.body, 512L).toInt())
                    val v = b[0].toInt()
                    if (v < 2) continue
                    val idLen = if (v == 2) 2 else 4
                    val id = if (idLen == 2) b.be16(4).toLong() else b.be32(4)
                    val type = b.ascii(4 + idLen + 2, 4)
                    var p = 4 + idLen + 2 + 4
                    while (p < b.size && b[p].toInt() != 0) p++ // item name
                    val content = if (type == "mime") String(b, p + 1, (p + 1 until b.size).firstOrNull { b[it].toInt() == 0 }?.minus(p + 1) ?: 0, Charsets.ISO_8859_1) else ""
                    types[id] = if (type == "mime") "mime:$content" else type
                }
            }
            val wanted = types.filterValues { it == "Exif" || it == "mime:application/rdf+xml" }
            if (wanted.isEmpty()) return
            val iloc = children.firstOrNull { it.type == "iloc" } ?: malformed("HEIF without iloc")
            for ((id, extents) in locations(src, iloc, idat)) {
                val type = wanted[id] ?: continue
                if (type == "Exif") {
                    // One extent: 4 bytes give where the TIFF header starts.
                    if (extents.size != 1) {
                        out.unsupported = "HEIF Exif in pieces"
                        continue
                    }
                    val (at, len) = extents[0]
                    val skip = src.exact(at, 4).be32(0)
                    Tiff.strip(src, at + 4 + skip, at + len, out)
                } else {
                    out.xmp(extents.map { it.first to it.second.toInt() })
                }
            }
        }

        private fun locations(src: ByteSource, iloc: Box, idat: Long?): Map<Long, List<Pair<Long, Long>>> {
            val b = src.exact(iloc.body, (iloc.end - iloc.body).toInt().coerceAtMost(1 shl 20))
            var p = 0
            fun n(bytes: Int): Long {
                var v = 0L
                repeat(bytes) { v = (v shl 8) or (b[p++].toLong() and 0xFF) }
                return v
            }
            val version = n(1).toInt()
            p += 3
            val sizes = n(1).toInt()
            val offsetSize = sizes shr 4
            val lengthSize = sizes and 0xF
            val more = n(1).toInt()
            val baseSize = more shr 4
            val indexSize = if (version == 1 || version == 2) more and 0xF else 0
            val count = if (version < 2) n(2) else n(4)
            val result = HashMap<Long, List<Pair<Long, Long>>>()
            for (i in 0 until count) {
                val id = if (version < 2) n(2) else n(4)
                val method = if (version == 1 || version == 2) (n(2) and 0xF).toInt() else 0
                n(2) // data reference index
                val base = n(baseSize)
                val extentCount = n(2)
                val extents = ArrayList<Pair<Long, Long>>()
                for (k in 0 until extentCount) {
                    n(indexSize)
                    val offset = n(offsetSize)
                    val length = n(lengthSize)
                    val at = when (method) {
                        0 -> base + offset
                        1 -> (idat ?: malformed("idat missing")) + base + offset
                        else -> malformed("iloc construction $method")
                    }
                    extents += at to length
                }
                result[id] = extents
            }
            return result
        }
    }

    // ---- GIF ---------------------------------------------------------------------------------------------------

    private object Gif {
        /** GIF keeps XMP as raw bytes inside its block structure: any change breaks the file, so it is only checked. */
        fun scan(src: ByteSource, out: Collector) {
            if (src.size > MAX_GIF) {
                out.unsupported = "GIF too large to check"
                return
            }
            val text = String(src.exact(0, src.size.toInt()), Charsets.ISO_8859_1)
            val start = text.indexOf("<x:xmpmeta")
            if (start < 0) return
            val end = text.indexOf("</x:xmpmeta>", start).let { if (it < 0) text.length else it }
            if (Xmp.hasLocation(text.subSequence(start, end))) out.unsupported = "GIF XMP location"
        }
    }
}

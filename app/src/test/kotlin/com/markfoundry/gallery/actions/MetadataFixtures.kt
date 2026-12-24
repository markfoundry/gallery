package com.markfoundry.gallery.actions

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/** Small, valid-enough files with location in every place [LocationStrip] reads, built byte by byte. */
object MetadataFixtures {
    /** 37 deg 46' 29.64" N, the latitude rationals' bytes appear nowhere else in a fixture. */
    val LAT = longArrayOf(37, 1, 46, 1, 2964, 100)
    val LON = longArrayOf(122, 1, 25, 1, 984, 100)
    const val ISO6709 = "+37.7749-122.4194/"

    const val XMP_WITH_GPS = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
<rdf:Description rdf:about="" xmlns:exif="http://ns.adobe.com/exif/1.0/" xmlns:photoshop="http://ns.adobe.com/photoshop/1.0/"
 xmlns:xmp="http://ns.adobe.com/xap/1.0/" xmp:CreateDate="2026-12-24T10:00:00" exif:GPSLatitude="37,46.494N" exif:GPSLongitude='122,25.164W'
 photoshop:City="San Francisco">
<exif:GPSAltitude>12/1</exif:GPSAltitude><photoshop:Country>United States</photoshop:Country><exif:GPSVersionID><rdf:Seq><rdf:li>2</rdf:li></rdf:Seq></exif:GPSVersionID>
<exif:GPSTimeStamp/></rdf:Description></rdf:RDF></x:xmpmeta>"""

    const val XMP_PLAIN = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF><rdf:Description rdf:about="" xmp:CreateDate="2026-12-24T10:00:00"/></rdf:RDF></x:xmpmeta>"""

    class Out {
        val b = ByteArrayOutputStream()
        val size get() = b.size()
        fun u8(v: Int) = apply { b.write(v and 0xFF) }
        fun u16(v: Int, little: Boolean = false) = apply { if (little) { u8(v); u8(v shr 8) } else { u8(v shr 8); u8(v) } }
        fun u32(v: Long, little: Boolean = false) = apply { if (little) { u16(v.toInt() and 0xFFFF, true); u16((v shr 16).toInt(), true) } else { u16((v shr 16).toInt()); u16(v.toInt() and 0xFFFF) } }
        fun bytes(a: ByteArray) = apply { b.write(a) }
        fun ascii(s: String) = bytes(s.toByteArray(Charsets.ISO_8859_1))
        fun toByteArray(): ByteArray = b.toByteArray()
    }

    /**
     * A TIFF block: IFD0 with Orientation and a GPS pointer (and an XMP tag when [xmp]), a GPS IFD with latitude,
     * longitude and their references. [prefix] bytes before the header are not counted in offsets.
     */
    fun tiff(little: Boolean, orientation: Int = 6, gps: Boolean = true, xmp: String? = null, make: String = "Pixel"): ByteArray {
        val o = Out()
        o.ascii(if (little) "II" else "MM").u16(42, little).u32(8, little)
        val ifd0Count = 2 + (if (gps) 1 else 0) + (if (xmp != null) 1 else 0)
        val ifd0End = 8 + 2 + 12 * ifd0Count + 4
        val makeBytes = (make + "\u0000").toByteArray(Charsets.ISO_8859_1)
        val makeAt = ifd0End
        val gpsAt = makeAt + makeBytes.size + (makeBytes.size and 1)
        val gpsCount = 4
        val gpsEnd = gpsAt + 2 + 12 * gpsCount + 4
        val latAt = gpsEnd
        val lonAt = latAt + 24
        val xmpAt = if (gps) lonAt + 24 else gpsAt
        o.u16(ifd0Count, little)
        o.u16(0x010F, little).u16(2, little).u32(makeBytes.size.toLong(), little).u32(makeAt.toLong(), little)
        o.u16(0x0112, little).u16(3, little).u32(1, little).u16(orientation, little).u16(0, little)
        if (xmp != null) o.u16(0x02BC, little).u16(7, little).u32(xmp.length.toLong(), little).u32(xmpAt.toLong(), little)
        if (gps) o.u16(0x8825, little).u16(4, little).u32(1, little).u32(gpsAt.toLong(), little)
        o.u32(0, little)
        o.bytes(makeBytes)
        if (makeBytes.size and 1 == 1) o.u8(0)
        if (gps) {
            o.u16(gpsCount, little)
            o.u16(1, little).u16(2, little).u32(2, little).ascii("N").u8(0).u16(0, little)
            o.u16(2, little).u16(5, little).u32(3, little).u32(latAt.toLong(), little)
            o.u16(3, little).u16(2, little).u32(2, little).ascii("W").u8(0).u16(0, little)
            o.u16(4, little).u16(5, little).u32(3, little).u32(lonAt.toLong(), little)
            o.u32(0, little)
            for (v in LAT) o.u32(v, little)
            for (v in LON) o.u32(v, little)
        }
        if (xmp != null) o.ascii(xmp)
        return o.toByteArray()
    }

    fun rationalBytes(values: LongArray, little: Boolean): ByteArray = Out().apply { for (v in values) u32(v, little) }.toByteArray()

    private fun segment(o: Out, marker: Int, body: ByteArray) {
        o.u8(0xFF).u8(marker).u16(body.size + 2).bytes(body)
    }

    /** The entropy-coded part every JPEG fixture shares: what "the pixels" are. */
    val SCAN = ByteArray(300) { ((it * 37) % 251).toByte().let { b -> if (b == 0xFF.toByte()) 0 else b } }

    fun jpeg(exif: ByteArray? = tiff(little = false), xmp: String? = XMP_WITH_GPS, extended: List<String> = emptyList(), tail: ByteArray = ByteArray(0)): ByteArray {
        val o = Out().u8(0xFF).u8(0xD8)
        segment(o, 0xE0, "JFIF\u0000\u0001\u0001\u0000\u0000\u0001\u0000\u0001\u0000\u0000".toByteArray(Charsets.ISO_8859_1))
        if (exif != null) segment(o, 0xE1, "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + exif)
        if (xmp != null) segment(o, 0xE1, "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1) + xmp.toByteArray(Charsets.ISO_8859_1))
        val total = extended.sumOf { it.length }
        var offset = 0L
        for (part in extended) {
            val body = Out().ascii("http://ns.adobe.com/xmp/extension/\u0000").ascii("0123456789ABCDEF0123456789ABCDEF").u32(total.toLong()).u32(offset).ascii(part)
            segment(o, 0xE1, body.toByteArray())
            offset += part.length
        }
        segment(o, 0xDB, ByteArray(65) { 1 })
        o.u8(0xFF).u8(0xDA).u16(8).bytes(byteArrayOf(1, 1, 0, 0, 63, 0))
        o.bytes(SCAN)
        o.u8(0xFF).u8(0xD9)
        o.bytes(tail)
        return o.toByteArray()
    }

    private fun chunk(o: Out, type: String, data: ByteArray) {
        o.u32(data.size.toLong()).ascii(type).bytes(data)
        val crc = CRC32().apply { update(type.toByteArray(Charsets.ISO_8859_1)); update(data) }.value
        o.u32(crc)
    }

    fun png(exif: ByteArray? = tiff(little = false), xmp: String? = XMP_WITH_GPS, compressedXmp: Boolean = false): ByteArray {
        val o = Out().bytes(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A))
        chunk(o, "IHDR", Out().u32(1).u32(1).u8(8).u8(2).u8(0).u8(0).u8(0).toByteArray())
        if (exif != null) chunk(o, "eXIf", exif)
        if (xmp != null) {
            val text = xmp.toByteArray(Charsets.ISO_8859_1)
            val body = if (compressedXmp) {
                val d = Deflater().apply { setInput(text); finish() }
                val buf = ByteArray(text.size + 64)
                val n = d.deflate(buf)
                Out().ascii("XML:com.adobe.xmp").u8(0).u8(1).u8(0).u8(0).u8(0).bytes(buf.copyOf(n)).toByteArray()
            } else {
                Out().ascii("XML:com.adobe.xmp").u8(0).u8(0).u8(0).u8(0).u8(0).bytes(text).toByteArray()
            }
            chunk(o, "iTXt", body)
        }
        chunk(o, "IDAT", SCAN)
        chunk(o, "IEND", ByteArray(0))
        return o.toByteArray()
    }

    /** Every chunk's CRC matches its type and data. */
    fun pngCrcsValid(png: ByteArray): Boolean {
        var pos = 8
        while (pos + 12 <= png.size) {
            val len = ((png[pos].toInt() and 0xFF) shl 24) or ((png[pos + 1].toInt() and 0xFF) shl 16) or ((png[pos + 2].toInt() and 0xFF) shl 8) or (png[pos + 3].toInt() and 0xFF)
            val crc = CRC32().apply { update(png, pos + 4, 4 + len) }.value
            val stored = ((png[pos + 8 + len].toLong() and 0xFF) shl 24) or ((png[pos + 9 + len].toLong() and 0xFF) shl 16) or ((png[pos + 10 + len].toLong() and 0xFF) shl 8) or (png[pos + 11 + len].toLong() and 0xFF)
            if (crc != stored) return false
            pos += 12 + len
        }
        return pos == png.size
    }

    fun webp(exif: ByteArray? = tiff(little = true), xmp: String? = XMP_WITH_GPS): ByteArray {
        val body = Out().ascii("WEBP")
        fun riffChunk(type: String, data: ByteArray) {
            body.ascii(type).u32(data.size.toLong(), little = true).bytes(data)
            if (data.size and 1 == 1) body.u8(0)
        }
        riffChunk("VP8X", ByteArray(10))
        riffChunk("VP8 ", SCAN)
        if (exif != null) riffChunk("EXIF", "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + exif)
        if (xmp != null) riffChunk("XMP ", xmp.toByteArray(Charsets.ISO_8859_1))
        val b = body.toByteArray()
        return Out().ascii("RIFF").u32(b.size.toLong(), little = true).bytes(b).toByteArray()
    }

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { a, p -> a + p }
        return Out().u32(8L + body.size).ascii(type).bytes(body).toByteArray()
    }

    private fun fullBox(type: String, version: Int, vararg parts: ByteArray): ByteArray = box(type, byteArrayOf(version.toByte(), 0, 0, 0), *parts)

    /** HEIC: ftyp, meta (hdlr, iinf with an image, an Exif item and an XMP item, iloc pointing into mdat), mdat. */
    fun heic(exif: ByteArray = tiff(little = false), xmp: String = XMP_WITH_GPS): ByteArray {
        val ftyp = box("ftyp", "heic".ascii(), ByteArray(4), "mif1heic".ascii())
        val hdlr = fullBox("hdlr", 0, ByteArray(4), "pict".ascii(), ByteArray(12), byteArrayOf(0))
        fun infe(id: Int, type: String, content: String? = null) =
            fullBox("infe", 2, Out().u16(id).u16(0).ascii(type).u8(0).apply { if (content != null) ascii(content).u8(0) }.toByteArray())
        val iinf = fullBox("iinf", 0, Out().u16(3).toByteArray(), infe(1, "hvc1"), infe(2, "Exif"), infe(3, "mime", "application/rdf+xml"))
        val exifItem = Out().u32(6).ascii("Exif\u0000\u0000").bytes(exif).toByteArray()
        val xmpItem = xmp.ascii()
        // iloc v0, offset 4, length 4, base 0: three items, offsets filled once the mdat position is known.
        fun iloc(mdatData: Long) = fullBox(
            "iloc", 0,
            Out().u8(0x44).u8(0x00).u16(3)
                .u16(1).u16(0).u16(1).u32(mdatData).u32(SCAN.size.toLong())
                .u16(2).u16(0).u16(1).u32(mdatData + SCAN.size).u32(exifItem.size.toLong())
                .u16(3).u16(0).u16(1).u32(mdatData + SCAN.size + exifItem.size).u32(xmpItem.size.toLong())
                .toByteArray(),
        )
        val metaSize = fullBox("meta", 0, hdlr, iinf, iloc(0)).size
        val mdatData = (ftyp.size + metaSize + 8).toLong()
        val meta = fullBox("meta", 0, hdlr, iinf, iloc(mdatData))
        return ftyp + meta + box("mdat", SCAN, exifItem, xmpItem)
    }

    /** MP4: moov with udta/©xyz and QuickTime keys/ilst holding a location item and a make item. */
    fun mp4(): ByteArray {
        val ftyp = box("ftyp", "isom".ascii(), ByteArray(4), "isommp42".ascii())
        val xyz = box("©xyz", Out().u16(ISO6709.length).u16(0x15C7).ascii(ISO6709).toByteArray())
        val udta = box("udta", xyz)
        val hdlr = fullBox("hdlr", 0, ByteArray(4), "mdta".ascii(), ByteArray(12), byteArrayOf(0))
        fun key(name: String) = Out().u32(8L + name.length).ascii("mdta").ascii(name).toByteArray()
        val keys = fullBox("keys", 0, Out().u32(2).toByteArray(), key("com.apple.quicktime.location.ISO6709"), key("com.apple.quicktime.make"))
        fun item(index: Int, value: String): ByteArray {
            val data = box("data", Out().u32(1).u32(0).ascii(value).toByteArray())
            return Out().u32(8L + data.size).u32(index.toLong()).bytes(data).toByteArray()
        }
        val ilst = box("ilst", item(1, ISO6709.replace("/", "+010.000/")), item(2, "Google"))
        val meta = box("meta", hdlr, keys, ilst) // QuickTime style: no version and flags
        val moov = box("moov", box("mvhd", ByteArray(100)), udta, meta)
        return ftyp + moov + box("mdat", SCAN)
    }

    /** A Motion Photo (older Google MicroVideo): a JPEG with the MP4 appended. */
    fun motionPhoto(): ByteArray {
        val video = mp4()
        val xmp = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF><rdf:Description xmlns:GCamera="http://ns.google.com/photos/1.0/camera/" GCamera:MicroVideo="1" GCamera:MicroVideoVersion="1" GCamera:MicroVideoOffset="${video.size}"/></rdf:RDF></x:xmpmeta>"""
        return jpeg(xmp = xmp, tail = video)
    }

    fun gif(xmp: String?): ByteArray = Out().ascii("GIF89a").u16(1, true).u16(1, true).u8(0).u8(0).u8(0)
        .apply { if (xmp != null) u8(0x21).u8(0xFF).u8(11).ascii("XMP DataXMP").ascii(xmp) }
        .u8(0x3B).toByteArray()

    private fun String.ascii(): ByteArray = toByteArray(Charsets.ISO_8859_1)

    fun apply(bytes: ByteArray, plan: StripPlan): ByteArray {
        val out = bytes.copyOf()
        for (p in (plan as StripPlan.Strip).patches) p.bytes.copyInto(out, p.offset.toInt())
        return out
    }

    fun ByteArray.contains(needle: ByteArray): Boolean = indexOf(needle) >= 0

    fun ByteArray.indexOf(needle: ByteArray): Int {
        outer@ for (i in 0..size - needle.size) {
            for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}

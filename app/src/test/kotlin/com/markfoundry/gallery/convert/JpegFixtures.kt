package com.markfoundry.gallery.convert

import java.io.ByteArrayOutputStream

/** One TIFF entry: [tag], [type] (1 BYTE, 2 ASCII, 3 SHORT, 4 LONG, 5 RATIONAL), [count] and its raw value bytes in the file's byte order. */
internal class TiffEntry(val tag: Int, val type: Int, val count: Int, val value: ByteArray)

/** Builds TIFF / EXIF blocks and JPEG files byte by byte for the converter's parser tests. */
internal class TiffBuilder(private val little: Boolean) {
    fun u16(v: Int): ByteArray = if (little) byteArrayOf(v.toByte(), (v shr 8).toByte()) else byteArrayOf((v shr 8).toByte(), v.toByte())
    fun u32(v: Long): ByteArray = if (little) {
        byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    } else {
        byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    }
    fun ascii(s: String) = (s + "\u0000").toByteArray(Charsets.ISO_8859_1)
    fun short(tag: Int, v: Int) = TiffEntry(tag, 3, 1, u16(v))
    fun long(tag: Int, v: Long) = TiffEntry(tag, 4, 1, u32(v))
    fun text(tag: Int, s: String) = ascii(s).let { TiffEntry(tag, 2, it.size, it) }
    fun rationals(tag: Int, vararg nd: Long): TiffEntry {
        val o = ByteArrayOutputStream()
        nd.forEach { o.write(u32(it)) }
        return TiffEntry(tag, 5, nd.size / 2, o.toByteArray())
    }

    private fun size(entries: List<TiffEntry>) = 2 + entries.size * 12 + 4 + entries.sumOf { if (it.value.size > 4) it.value.size + (it.value.size and 1) else 0 }

    private fun ifd(out: ByteArrayOutputStream, entries: List<TiffEntry>, at: Int, next: Long) {
        var data = at + 2 + entries.size * 12 + 4
        val extra = ByteArrayOutputStream()
        out.write(u16(entries.size))
        for (e in entries.sortedBy { it.tag }) {
            out.write(u16(e.tag)); out.write(u16(e.type)); out.write(u32(e.count.toLong()))
            if (e.value.size <= 4) {
                out.write(e.value); repeat(4 - e.value.size) { out.write(0) }
            } else {
                out.write(u32((data + extra.size()).toLong())); extra.write(e.value); if (e.value.size and 1 == 1) extra.write(0)
            }
        }
        out.write(u32(next))
        out.write(extra.toByteArray())
    }

    /**
     * A TIFF block: IFD0 [ifd0] (with pointers to [exif] and [gps] added when given), and an IFD1 with a tiny
     * thumbnail pointer when [thumbnail] is set.
     */
    fun tiff(ifd0: List<TiffEntry>, exif: List<TiffEntry> = emptyList(), gps: List<TiffEntry> = emptyList(), thumbnail: Boolean = false): ByteArray {
        val zero0 = ifd0 + listOfNotNull(if (exif.isNotEmpty()) long(0x8769, 0) else null, if (gps.isNotEmpty()) long(0x8825, 0) else null)
        val at0 = 8
        val atExif = at0 + size(zero0)
        val atGps = atExif + if (exif.isNotEmpty()) size(exif) else 0
        val ifd1 = listOf(long(0x0201, 0), long(0x0202, 4))
        val at1 = atGps + if (gps.isNotEmpty()) size(gps) else 0
        val real0 = ifd0 + listOfNotNull(
            if (exif.isNotEmpty()) long(0x8769, atExif.toLong()) else null,
            if (gps.isNotEmpty()) long(0x8825, atGps.toLong()) else null,
        )
        val out = ByteArrayOutputStream()
        out.write(if (little) "II".toByteArray() else "MM".toByteArray())
        out.write(u16(42)); out.write(u32(8))
        ifd(out, real0, at0, if (thumbnail) at1.toLong() else 0)
        if (exif.isNotEmpty()) ifd(out, exif, atExif, 0)
        if (gps.isNotEmpty()) ifd(out, gps, atGps, 0)
        if (thumbnail) ifd(out, ifd1, at1, 0)
        return out.toByteArray()
    }

    /** A camera-like block: make, model, orientation, dates, offset, size, GPS. */
    fun camera(orientation: Int = 1, width: Int = 4000, height: Int = 3000, gps: Boolean = true, thumbnail: Boolean = false): ByteArray = tiff(
        ifd0 = listOf(text(0x010F, "samsung"), text(0x0110, "SM-S921B"), short(0x0112, orientation), text(0x0132, "2026:12:20 18:04:05")),
        exif = listOf(text(0x9003, "2026:12:20 18:04:05"), text(0x9011, "+05:30"), long(0xA002, width.toLong()), long(0xA003, height.toLong())),
        gps = if (gps) listOf(text(0x0001, "N"), rationals(0x0002, 28, 1, 36, 1, 3012, 100), text(0x0003, "E"), rationals(0x0004, 77, 1, 12, 1, 4518, 100)) else emptyList(),
        thumbnail = thumbnail,
    )
}

internal object Jpeg {
    fun segment(marker: Int, payload: ByteArray): ByteArray {
        val len = payload.size + 2
        return byteArrayOf(0xFF.toByte(), marker.toByte(), (len shr 8).toByte(), len.toByte()) + payload
    }

    fun exif(tiff: ByteArray) = segment(0xE1, "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiff)

    fun xmp(text: String) = segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1) + text.toByteArray(Charsets.UTF_8))

    /** SOFn: [precision] bits, [w] x [h], [components] (1 gray, 3 YCbCr, 4 CMYK). */
    fun sof(marker: Int = 0xC0, precision: Int = 8, w: Int = 16, h: Int = 16, components: Int = 3): ByteArray {
        val p = ByteArrayOutputStream()
        p.write(precision); p.write(h shr 8); p.write(h); p.write(w shr 8); p.write(w); p.write(components)
        repeat(components) { p.write(it + 1); p.write(0x11); p.write(0) }
        return segment(marker, p.toByteArray())
    }

    fun adobe(transform: Int) = segment(0xEE, "Adobe".toByteArray() + byteArrayOf(0, 100, 0, 0, 0, 0, transform.toByte()))

    /** One MPF index entry after the primary: its MP type code, size and offset (from the MPF header). */
    class MpfSpec(val type: Int, val size: Long, val offset: Long)

    /** An MPF APP2 with [sizes] images (the first is the primary), type 0 and made-up offsets. Big-endian. */
    fun mpf(sizes: List<Long>): ByteArray = mpf(4_000_000L, sizes.drop(1).mapIndexed { i, s -> MpfSpec(0, s, 1000L * (i + 1)) })

    /** An MPF APP2 for a primary of [primary] bytes and the pictures after it. Big-endian. */
    fun mpf(primary: Long, pictures: List<MpfSpec>): ByteArray {
        val t = TiffBuilder(little = false)
        val o = ByteArrayOutputStream()
        o.write("MPF\u0000".toByteArray(Charsets.ISO_8859_1))
        o.write("MM".toByteArray()); o.write(t.u16(42)); o.write(t.u32(8))
        // IFD with MPFVersion, NumberOfImages, MPEntry (pointer)
        val entries = 3
        val entryAt = 8 + 2 + entries * 12 + 4
        val n = pictures.size + 1
        o.write(t.u16(entries))
        o.write(t.u16(0xB000)); o.write(t.u16(7)); o.write(t.u32(4)); o.write("0100".toByteArray())
        o.write(t.u16(0xB001)); o.write(t.u16(4)); o.write(t.u32(1)); o.write(t.u32(n.toLong()))
        o.write(t.u16(0xB002)); o.write(t.u16(7)); o.write(t.u32(16L * n)); o.write(t.u32(entryAt.toLong()))
        o.write(t.u32(0))
        o.write(t.u32(0x030000L)); o.write(t.u32(primary)); o.write(t.u32(0)); o.write(t.u16(0)); o.write(t.u16(0))
        for (p in pictures) {
            o.write(t.u32(p.type.toLong())); o.write(t.u32(p.size)); o.write(t.u32(p.offset)); o.write(t.u16(0)); o.write(t.u16(0))
        }
        return segment(0xE2, o.toByteArray())
    }

    /** A picture of [size] bytes that is a JPEG as far as its first and last two bytes go (what follows the primary in an MPF file). */
    fun picture(size: Int): ByteArray = ByteArray(size).also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[size - 2] = 0xFF.toByte(); it[size - 1] = 0xD9.toByte() }

    /**
     * A camera JPEG followed by [pictures] (MP type, size) as an MPF index lists them, with the offsets really pointing
     * at them, optionally with [xmp] before the index. [gap] bytes of nothing follow the primary before the first picture
     * (a hole in the coverage).
     */
    fun withPictures(pictures: List<Pair<Int, Int>>, xmp: String? = null, gap: Int = 0, trailer: ByteArray = ByteArray(0)): ByteArray {
        fun build(offsets: List<Long>, primary: Long): ByteArray {
            val index = mpf(primary, pictures.mapIndexed { i, p -> MpfSpec(p.first, p.second.toLong(), offsets[i]) })
            val parts = listOfNotNull(exif(TiffBuilder(false).camera()), xmp?.let(::xmp), index, sof(), scan())
            return file(*parts.toTypedArray())
        }
        val probe = build(List(pictures.size) { 0L }, 0)
        val primary = probe.size.toLong()
        val base = indexOf(probe, "MPF\u0000".toByteArray(Charsets.ISO_8859_1)) + 4L
        var at = primary + gap
        val offsets = pictures.map { (_, size) -> (at - base).also { at += size } }
        val file = build(offsets, primary)
        val out = ByteArrayOutputStream()
        out.write(file); out.write(ByteArray(gap))
        for ((_, size) in pictures) out.write(picture(size))
        out.write(trailer)
        return out.toByteArray()
    }

    private fun indexOf(b: ByteArray, needle: ByteArray): Int {
        for (i in 0..b.size - needle.size) if (needle.indices.all { b[i + it] == needle[it] }) return i
        return -1
    }

    /** SOS header plus entropy bytes with a stuffed FF00, a restart marker and a fake FFD9 inside an APP payload never reached. */
    fun scan(entropy: Int = 64): ByteArray {
        val sos = segment(0xDA, byteArrayOf(3, 1, 0, 2, 0x11, 3, 0x11, 0, 63, 0))
        val data = ByteArrayOutputStream()
        repeat(entropy) { data.write((it * 37) and 0x7F) }
        data.write(0xFF); data.write(0x00) // stuffed
        data.write(0xFF); data.write(0xD3) // RST3
        repeat(8) { data.write(it + 1) }
        return sos + data.toByteArray()
    }

    val SOI = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
    val EOI = byteArrayOf(0xFF.toByte(), 0xD9.toByte())

    fun file(vararg parts: ByteArray, trailer: ByteArray = ByteArray(0)): ByteArray =
        parts.fold(SOI) { acc, p -> acc + p } + EOI + trailer

    /** A plain camera JPEG: EXIF, baseline SOF, one scan. */
    fun camera(tiff: ByteArray = TiffBuilder(false).camera(), w: Int = 4000, h: Int = 3000, trailer: ByteArray = ByteArray(0)) =
        file(exif(tiff), sof(w = w, h = h), scan(), trailer = trailer)

    /** A Samsung SEF trailer holding blocks named [names] (little-endian, as Samsung writes it). */
    fun samsungTrailer(names: List<String>, dataSize: Int = 16): ByteArray {
        val t = TiffBuilder(little = true)
        val blocks = ByteArrayOutputStream()
        val starts = ArrayList<Int>()
        names.forEachIndexed { i, n ->
            starts += blocks.size()
            blocks.write(t.u16(0)); blocks.write(t.u16(0x0A00 + i)); blocks.write(t.u32(n.length.toLong())); blocks.write(n.toByteArray(Charsets.ISO_8859_1))
            repeat(dataSize) { blocks.write(it) }
        }
        val dirStart = blocks.size()
        val dir = ByteArrayOutputStream()
        dir.write("SEFH".toByteArray()); dir.write(t.u32(107)); dir.write(t.u32(names.size.toLong()))
        names.forEachIndexed { i, n ->
            val len = 8 + n.length + dataSize
            dir.write(t.u16(0)); dir.write(t.u16(0x0A00 + i)); dir.write(t.u32((dirStart - starts[i]).toLong())); dir.write(t.u32(len.toLong()))
        }
        val d = dir.toByteArray()
        return blocks.toByteArray() + d + t.u32(d.size.toLong()) + "SEFT".toByteArray()
    }
}

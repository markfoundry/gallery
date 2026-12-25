package com.markfoundry.gallery.actions

import java.io.ByteArrayOutputStream

/**
 * Small HEIF files built byte by byte for the rotate tests: items with properties, thumbnails and auxiliary images,
 * `iloc` in any version and field width, the `meta` box before or after the data, data in `idat`, shared properties,
 * and an Exif item. [build] puts the bytes together; [Built] says where each thing ended up.
 */
class HeifBuilder {
    class Item(
        val id: Int,
        val type: String,
        val data: ByteArray,
        /** 1-based ipco indexes, in association order. */
        val props: List<Int>,
        val inIdat: Boolean = false,
        /** Items split in two extents (same bytes), to check that every extent moves. */
        val twoExtents: Boolean = false,
    )

    class Ref(val type: String, val from: Int, val to: List<Int>)

    val props = ArrayList<ByteArray>()
    val items = ArrayList<Item>()
    val refs = ArrayList<Ref>()
    var primary = 1
    var metaFirst = true
    var ilocVersion = 0
    var offsetSize = 4
    var lengthSize = 4
    var baseSize = 0
    var ipmaVersion = 0
    var ipmaWide = false
    var pitmVersion = 0
    var extraMetaChildren = ArrayList<ByteArray>()
    var extraTopBoxes = ArrayList<ByteArray>()
    var infeVersion = 2

    /** The boxes written with the 16-byte header (a 64-bit size), as some writers do. */
    var largeMeta = false
    var largeIprp = false
    var largeIpma = false

    /** The `ipma` entry of this item is written twice. */
    var duplicateIpmaFor: Int? = null

    /** The last `infe` has no item id (the box ends after its version and flags). */
    var truncatedInfe = false

    /** Written into every `iloc` entry instead of the real construction method / data reference index. */
    var methodOverride: Int? = null
    var dataRefOverride: Int = 0

    private fun box(type: String, vararg parts: ByteArray) = Isobmff.box(type, *parts)

    private fun full(type: String, version: Int, flags: Int, vararg parts: ByteArray) =
        box(type, byteArrayOf(version.toByte(), (flags shr 16).toByte(), (flags shr 8).toByte(), flags.toByte()), *parts)

    /** [b] (a box with an 8-byte header) rewritten with the 16-byte header: size 1, the type, the 64-bit size. */
    private fun large(b: ByteArray): ByteArray {
        val size = b.size.toLong() + 8
        return Isobmff.be32(1) + b.copyOfRange(4, 8) + Isobmff.be32(size ushr 32) + Isobmff.be32(size and 0xFFFFFFFFL) + b.copyOfRange(8, b.size)
    }

    private fun be(value: Long, width: Int): ByteArray = ByteArray(width) { (value ushr (8 * (width - 1 - it))).toByte() }

    fun prop(box: ByteArray): Int {
        props += box
        return props.size
    }

    fun ispe(w: Int, h: Int) = prop(full("ispe", 0, 0, be(w.toLong(), 4), be(h.toLong(), 4)))
    fun irot(angle: Int) = prop(box("irot", byteArrayOf(angle.toByte())))
    fun imir(axis: Int = 0) = prop(box("imir", byteArrayOf(axis.toByte())))
    fun clap() = prop(box("clap", ByteArray(32)))
    fun hvcC() = prop(box("hvcC", ByteArray(23) { it.toByte() }))
    fun colr() = prop(box("colr", "nclx".toByteArray(), ByteArray(7)))

    fun item(id: Int, type: String, data: ByteArray, props: List<Int> = emptyList(), inIdat: Boolean = false, twoExtents: Boolean = false) {
        items += Item(id, type, data, props, inIdat, twoExtents)
    }

    fun ref(type: String, from: Int, vararg to: Int) {
        refs += Ref(type, from, to.toList())
    }

    /** An Exif item's payload: the 4-byte header offset, "Exif\0\0", a TIFF block with [orientation] (null: no Orientation tag at all). */
    fun exifItem(id: Int, orientation: Int?, little: Boolean = false, inIdat: Boolean = false, damage: (ByteArray) -> Unit = {}) {
        val tiff = MetadataFixtures.tiff(little = little, orientation = orientation ?: 1, gps = false)
        if (orientation == null) {
            // The Orientation entry is the second of IFD0 (tag id at byte 22): it becomes the Software tag, so none is left.
            tiff[22] = if (little) 0x31 else 0x01
            tiff[23] = if (little) 0x01 else 0x31
        }
        damage(tiff)
        val data = MetadataFixtures.Out().u32(6).ascii("Exif\u0000\u0000").bytes(tiff).toByteArray()
        item(id, "Exif", data, inIdat = inIdat)
        ref("cdsc", id, primary)
    }

    /** What [build] made. [dataAt] is where each item's first extent starts in the file. */
    class Built(val bytes: ByteArray, val metaStart: Int, val metaEnd: Int, val dataAt: Map<Int, Int>, val propAt: Map<Int, Int>)

    fun build(): Built {
        val ftyp = box("ftyp", "heic".toByteArray(), ByteArray(4), "mif1heic".toByteArray())
        // Pass 1 with a zero mdat position gives the meta size; pass 2 knows where the data starts.
        val first = meta(0, emptyMap())
        val metaSize = first.first.size
        val mdatStart = if (metaFirst) ftyp.size + metaSize + 8 else ftyp.size + 8
        val mdatItems = items.filter { !it.inIdat }
        val offsets = HashMap<Int, Int>()
        var at = mdatStart
        for (i in mdatItems) {
            offsets[i.id] = at
            at += i.data.size
        }
        val (meta, propAtInMeta) = meta(mdatStart, offsets)
        check(meta.size == metaSize) { "meta changed size between passes" }
        val mdat = box("mdat", *mdatItems.map { it.data }.toTypedArray())
        val out = ByteArrayOutputStream()
        out.write(ftyp)
        val metaStart: Int
        if (metaFirst) {
            metaStart = out.size()
            out.write(meta)
            out.write(mdat)
        } else {
            out.write(mdat)
            metaStart = out.size()
            out.write(meta)
        }
        for (b in extraTopBoxes) out.write(b)
        val bytes = out.toByteArray()
        val dataAt = HashMap<Int, Int>()
        for ((id, o) in offsets) dataAt[id] = if (metaFirst) o else o
        // Items in idat sit inside meta: their position is where the idat body starts plus their place in it.
        var idatPos = 0
        val idatStart = metaStart + indexOf(meta, "idat") + 8
        for (i in items.filter { it.inIdat }) {
            dataAt[i.id] = idatStart + idatPos
            idatPos += i.data.size
        }
        return Built(bytes, metaStart, metaStart + meta.size, dataAt, propAtInMeta.mapValues { metaStart + it.value })
    }

    private fun indexOf(meta: ByteArray, type: String): Int {
        val t = type.toByteArray()
        for (i in 4 until meta.size - 4) if (meta[i] == t[0] && meta[i + 1] == t[1] && meta[i + 2] == t[2] && meta[i + 3] == t[3]) return i - 4
        return -1
    }

    /** The meta box, with item data of the mdat starting at [mdat] (offsets per item in [offsets]); and where each property box starts in it. */
    private fun meta(mdat: Int, offsets: Map<Int, Int>): Pair<ByteArray, Map<Int, Int>> {
        val hdlr = full("hdlr", 0, 0, ByteArray(4), "pict".toByteArray(), ByteArray(12), byteArrayOf(0))
        val pitm = full("pitm", pitmVersion, 0, be(primary.toLong(), if (pitmVersion == 0) 2 else 4))
        val infes = items.mapIndexed { n, i ->
            if (truncatedInfe && n == items.size - 1) {
                full("infe", 2, 0)
            } else if (infeVersion == 3) {
                full("infe", 3, 0, be(i.id.toLong(), 4), be(0, 2), i.type.toByteArray(), byteArrayOf(0))
            } else {
                full("infe", 2, 0, be(i.id.toLong(), 2), be(0, 2), i.type.toByteArray(), byteArrayOf(0))
            }
        }
        val iinf = full("iinf", 0, 0, be(items.size.toLong(), 2), *infes.toTypedArray())
        val iref = if (refs.isEmpty()) null else full("iref", 0, 0, *refs.map { r -> box(r.type, be(r.from.toLong(), 2), be(r.to.size.toLong(), 2), *r.to.map { be(it.toLong(), 2) }.toTypedArray()) }.toTypedArray())
        // ipco, and the position of each property inside the finished meta box (filled in below).
        val ipco = box("ipco", *props.toTypedArray())
        val width = if (ipmaWide) 2 else 1
        val entries = items.filter { it.props.isNotEmpty() }.map { i ->
            val idBytes = be(i.id.toLong(), if (ipmaVersion < 1) 2 else 4)
            val assoc = i.props.map { p ->
                val essential = props.getOrNull(p - 1)?.let { b -> String(b, 4, 4) in setOf("irot", "imir", "clap", "hvcC") } ?: false
                if (ipmaWide) be((if (essential) 0x8000L else 0) or p.toLong(), 2) else be((if (essential) 0x80L else 0) or p.toLong(), 1)
            }
            MetadataFixtures.Out().bytes(idBytes).u8(i.props.size).apply { assoc.forEach { bytes(it) } }.toByteArray()
        }
        val allEntries = duplicateIpmaFor?.let { id -> entries + entries[items.filter { it.props.isNotEmpty() }.indexOfFirst { it.id == id }] } ?: entries
        val ipmaPlain = full("ipma", ipmaVersion, if (ipmaWide) 1 else 0, be(allEntries.size.toLong(), 4), *allEntries.toTypedArray())
        val ipma = if (largeIpma) large(ipmaPlain) else ipmaPlain
        val iprpPlain = box("iprp", ipco, ipma)
        val iprp = if (largeIprp) large(iprpPlain) else iprpPlain
        val idatItems = items.filter { it.inIdat }
        val idat = if (idatItems.isEmpty()) null else box("idat", *idatItems.map { it.data }.toTypedArray())
        val ilocItems = items.map { i ->
            val extent = ByteArray(0)
            val ranges: List<Pair<Long, Long>>
            val method: Int
            var base = 0L
            if (i.inIdat) {
                method = 1
                var pos = 0L
                for (j in idatItems) {
                    if (j === i) break
                    pos += j.data.size
                }
                ranges = listOf(pos to i.data.size.toLong())
            } else {
                method = 0
                val start = (offsets[i.id] ?: mdat).toLong()
                if (baseSize > 0) {
                    base = start
                    ranges = if (i.twoExtents) listOf(0L to (i.data.size / 2).toLong(), (i.data.size / 2).toLong() to (i.data.size - i.data.size / 2).toLong()) else listOf(0L to i.data.size.toLong())
                } else {
                    ranges = if (i.twoExtents) listOf(start to (i.data.size / 2).toLong(), (start + i.data.size / 2) to (i.data.size - i.data.size / 2).toLong()) else listOf(start to i.data.size.toLong())
                }
            }
            val o = MetadataFixtures.Out().bytes(extent)
            o.bytes(be(i.id.toLong(), if (ilocVersion < 2) 2 else 4))
            if (ilocVersion >= 1) o.bytes(be((methodOverride ?: method).toLong(), 2))
            o.bytes(be(dataRefOverride.toLong(), 2)).bytes(be(base, baseSize)).bytes(be(ranges.size.toLong(), 2))
            for ((offset, length) in ranges) o.bytes(be(offset, offsetSize)).bytes(be(length, lengthSize))
            o.toByteArray()
        }
        val sizes = (offsetSize shl 12) or (lengthSize shl 8) or (baseSize shl 4)
        val iloc = full("iloc", ilocVersion, 0, be(sizes.toLong(), 2), be(items.size.toLong(), if (ilocVersion < 2) 2 else 4), *ilocItems.toTypedArray())
        val children = ArrayList<ByteArray>()
        children += hdlr
        children += pitm
        children += iinf
        iref?.let { children += it }
        children += iprp
        children += iloc
        idat?.let { children += it }
        children += extraMetaChildren
        val metaPlain = full("meta", 0, 0, *children.toTypedArray())
        val meta = if (largeMeta) large(metaPlain) else metaPlain
        // Where each ipco property starts (for tests that patch or read one byte).
        val propAt = HashMap<Int, Int>()
        val ipcoStart = indexOf(meta, "ipco")
        var p = ipcoStart + 8
        props.forEachIndexed { i, b ->
            propAt[i + 1] = p
            p += b.size
        }
        return meta to propAt
    }

    companion object {
        /**
         * A typical phone file: the primary [id] 1 turned [angle] with its thumbnail 2 turned the same (a shared irot; none
         * when [thumbnail] is false), and an Exif item (none when [exifOrientation] is null).
         */
        fun phone(angle: Int = 3, exifOrientation: Int? = 6, share: Boolean = true, thumbnail: Boolean = true): HeifBuilder = HeifBuilder().apply {
            val ispe = ispe(4000, 3000)
            val hvc = hvcC()
            val irot = irot(angle)
            val ispeT = ispe(320, 240)
            val irotT = if (share) irot else irot(angle)
            item(1, "hvc1", ByteArray(500) { (it * 7).toByte() }, listOf(hvc, ispe, irot))
            if (thumbnail) {
                item(2, "hvc1", ByteArray(120) { (it * 3).toByte() }, listOf(hvc, ispeT, irotT))
                ref("thmb", 2, 1)
            }
            if (exifOrientation != null) exifItem(3, exifOrientation)
        }
    }
}

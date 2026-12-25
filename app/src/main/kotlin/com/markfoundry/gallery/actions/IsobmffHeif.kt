package com.markfoundry.gallery.actions

import java.security.MessageDigest

internal class HeifItem(val id: Long, val type: String)

/** A `iref` reference: [from] points at every item in [to] ("thmb", "auxl", "dimg", "cdsc"). */
internal class HeifRef(val type: String, val from: Long, val to: List<Long>)

/** A property of `ipco`, [box] in the meta box's own frame. Property indices in `ipma` count from 1. */
internal class HeifProp(val type: String, val box: IsoBox)

internal class IpmaAssoc(val essential: Boolean, val index: Int)

internal class IpmaEntry(val itemId: Long, val assoc: List<IpmaAssoc>)

internal class Ipma(val box: IsoBox, val version: Int, val flags: Int, val entries: List<IpmaEntry>) {
    val wideIndex: Boolean get() = flags and 1 != 0
    val maxIndex: Int get() = if (wideIndex) 0x7FFF else 0x7F
}

/** [offsetAt]: where this extent's offset field sits in the meta frame (-1 when the field has zero width). */
internal class IlocExtent(val offset: Long, val length: Long, val offsetAt: Int)

internal class IlocItem(val id: Long, val method: Int, val dataRef: Int, val base: Long, val baseAt: Int, val extents: List<IlocExtent>)

internal class IlocBox(val box: IsoBox, val version: Int, val offsetSize: Int, val baseSize: Int, val items: List<IlocItem>)

/** A byte range of the file. */
internal class FileRange(val start: Long, val length: Long) {
    val end: Long get() = start + length
}

/**
 * What the HEIF rotate needs to know about a HEIC or HEIF still: the `meta` box read whole (it holds the item list,
 * the properties and where each item's bytes are), with every position kept so the file can be patched in place or
 * the box rebuilt. Read with [read]; anything not understood throws [HeifUnsupported] (see [HeifRotate.plan]).
 *
 * Positions inside [meta] are in the box's own frame (0 = its first byte); [metaStart] converts to the file.
 */
internal class HeifLayout(
    val fileSize: Long,
    val metaStart: Long,
    val meta: ByteArray,
    /** Where the children start in [meta]: after the box header and its version and flags. */
    val childrenStart: Int,
    val children: List<IsoBox>,
    val primary: Long,
    val items: Map<Long, HeifItem>,
    val refs: List<HeifRef>,
    val iprp: IsoBox,
    val ipco: IsoBox,
    val props: List<HeifProp>,
    val ipma: Ipma,
    val iloc: IlocBox,
    val idat: IsoBox?,
) {
    val metaEnd: Long get() = metaStart + meta.size

    /** The properties item [id] has, in association order (index 0 entries, "no property", are left out). */
    fun propsOf(id: Long): List<Pair<IpmaAssoc, HeifProp>> =
        ipma.entries.firstOrNull { it.itemId == id }?.assoc.orEmpty().filter { it.index != 0 }.map { a ->
            a to (props.getOrNull(a.index - 1) ?: unsupported("item $id has property ${a.index} of ${props.size}"))
        }

    /** Where each extent of item [id] sits in the file, or null when the item has no `iloc` entry. */
    fun dataRanges(id: Long): List<FileRange>? {
        val item = iloc.items.firstOrNull { it.id == id } ?: return null
        if (item.dataRef != 0) unsupported("item $id has its data in another file")
        return item.extents.map { e ->
            if (e.length <= 0) unsupported("item $id has an extent of unknown length")
            val offset = item.base + e.offset
            val start = when (item.method) {
                0 -> offset
                1 -> {
                    val idat = idat ?: unsupported("item $id is in idat, which is missing")
                    if (offset < 0 || offset + e.length > idat.end - idat.body) unsupported("item $id leaves idat")
                    metaStart + idat.body + offset
                }
                else -> unsupported("item $id uses construction method ${item.method}")
            }
            if (start < 0 || start + e.length > fileSize || start + e.length < start) unsupported("item $id leaves the file")
            FileRange(start, e.length)
        }
    }

    /** SHA-256 of one item's bytes (its extents in order), or null when the item has none. */
    fun digest(src: ByteSource, id: Long, block: Int = 1 shl 20): String? {
        val ranges = dataRanges(id) ?: return null
        val sha = MessageDigest.getInstance("SHA-256")
        for (r in ranges) {
            var pos = r.start
            while (pos < r.end) {
                val chunk = src.read(pos, minOf(block.toLong(), r.end - pos).toInt())
                if (chunk.isEmpty()) unsupported("item $id is cut short")
                sha.update(chunk)
                pos += chunk.size
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val MAX_META_BYTES = 8 shl 20

        /** Why a file with a movie box is refused: it holds an image sequence or a video, not one still. */
        const val SEQUENCE = "image sequence or video"
        private const val MAX_ITEMS = 100_000
        private const val MAX_EXTENTS = 1_000_000

        /** Reads the layout of [src], or throws [HeifUnsupported]. */
        fun read(src: ByteSource): HeifLayout {
            try {
                return readOrThrow(src)
            } catch (e: HeifUnsupported) {
                throw e
            } catch (e: RuntimeException) {
                // Index maths on a hostile file: the same answer as any other file that is not understood.
                throw HeifUnsupported("unexpected ${e.javaClass.simpleName}: ${e.message}")
            }
        }

        private fun readOrThrow(src: ByteSource): HeifLayout {
            // Lenient: some files end in data of their own after the last box; only meta and ftyp are needed from the top level.
            val top = Isobmff.boxes(src, 0, src.size, lenient = true)
            if (top.none { it.type == "ftyp" }) unsupported("no ftyp")
            if (top.any { it.type == "moov" || it.type == "moof" }) unsupported(SEQUENCE)
            val metas = top.filter { it.type == "meta" }
            if (metas.size != 1) unsupported("${metas.size} meta boxes")
            val metaBox = metas[0]
            if (metaBox.size > MAX_META_BYTES) unsupported("meta box of ${metaBox.size} bytes")
            val meta = src.read(metaBox.start, metaBox.size.toInt())
            if (meta.size.toLong() != metaBox.size) unsupported("meta box is cut short")
            val frame = ArraySource(meta)
            // FullBox: version and flags. Only version 0 exists for HEIF.
            val head = metaBox.headerLen + 4
            if (meta.size < head || meta[metaBox.headerLen].toInt() != 0) unsupported("meta is not a version 0 full box")
            val children = Isobmff.boxes(frame, head.toLong(), meta.size.toLong())

            fun one(type: String): IsoBox? {
                val all = children.filter { it.type == type }
                if (all.size > 1) unsupported("${all.size} $type boxes")
                return all.firstOrNull()
            }
            val pitm = one("pitm") ?: unsupported("no pitm")
            val iinf = one("iinf") ?: unsupported("no iinf")
            val iprp = one("iprp") ?: unsupported("no iprp")
            val iloc = one("iloc") ?: unsupported("no iloc")
            val iref = one("iref")
            val idat = one("idat")

            val items = readItems(meta, iinf)
            val primary = readPrimary(meta, pitm)
            if (primary !in items) unsupported("primary item $primary is not listed")
            val refs = iref?.let { readRefs(meta, it) }.orEmpty()
            val inner = Isobmff.boxes(frame, iprp.body, iprp.end)
            val ipcos = inner.filter { it.type == "ipco" }
            val ipmas = inner.filter { it.type == "ipma" }
            if (ipcos.size != 1) unsupported("${ipcos.size} ipco boxes")
            if (ipmas.size != 1) unsupported("${ipmas.size} ipma boxes")
            val props = Isobmff.boxes(frame, ipcos[0].body, ipcos[0].end).map { HeifProp(it.type, it) }
            val layout = HeifLayout(
                fileSize = src.size, metaStart = metaBox.start, meta = meta, childrenStart = head, children = children, primary = primary,
                items = items, refs = refs, iprp = iprp, ipco = ipcos[0], props = props,
                ipma = readIpma(meta, ipmas[0]), iloc = readIloc(meta, iloc), idat = idat,
            )
            // Every item's bytes must be in the file: a cut file is refused here, not half-way through a rotate.
            for (id in items.keys) layout.dataRanges(id)
            return layout
        }

        private fun fullBox(meta: ByteArray, box: IsoBox): Pair<Int, Int> {
            if (box.size < 12) unsupported("${box.type} is too short for a full box")
            val version = meta[box.body.toInt()].toInt() and 0xFF
            val flags = (Isobmff.u32(meta, box.body.toInt()) and 0xFFFFFF).toInt()
            return version to flags
        }

        private fun readPrimary(meta: ByteArray, pitm: IsoBox): Long {
            val (version, _) = fullBox(meta, pitm)
            val at = pitm.body.toInt() + 4
            val width = when (version) {
                0 -> 2
                1 -> 4
                else -> unsupported("pitm version $version")
            }
            if (at + width > pitm.end) unsupported("pitm is cut short")
            return Isobmff.uint(meta, at, width)
        }

        private fun readItems(meta: ByteArray, iinf: IsoBox): Map<Long, HeifItem> {
            val (version, _) = fullBox(meta, iinf)
            if (version > 1) unsupported("iinf version $version")
            val countAt = iinf.body.toInt() + 4
            val first = countAt + if (version == 0) 2 else 4
            val declared = if (version == 0) Isobmff.u16(meta, countAt).toLong() else Isobmff.u32(meta, countAt)
            val infes = Isobmff.boxes(ArraySource(meta), first.toLong(), iinf.end).filter { it.type == "infe" }
            if (declared != infes.size.toLong() || infes.size > MAX_ITEMS) unsupported("iinf lists ${infes.size} items, says $declared")
            val out = LinkedHashMap<Long, HeifItem>()
            for (infe in infes) {
                val (v, _) = fullBox(meta, infe)
                val at = infe.body.toInt() + 4
                // The id must lie inside this box: reading on would take the next box's bytes for it.
                val idWidth = when (v) {
                    0, 1, 2 -> 2
                    3 -> 4
                    else -> unsupported("infe version $v")
                }
                if (at + idWidth > infe.end) unsupported("infe is cut short before its item id")
                val item = when (v) {
                    0, 1 -> HeifItem(Isobmff.u16(meta, at).toLong(), "")
                    2 -> HeifItem(Isobmff.u16(meta, at).toLong(), fourcc(meta, at + 4, infe))
                    else -> HeifItem(Isobmff.u32(meta, at), fourcc(meta, at + 6, infe))
                }
                if (out.put(item.id, item) != null) unsupported("item ${item.id} is listed twice")
            }
            return out
        }

        private fun fourcc(meta: ByteArray, at: Int, within: IsoBox): String {
            if (at + 4 > within.end) unsupported("${within.type} is cut short")
            return String(meta, at, 4, Charsets.ISO_8859_1)
        }

        private fun readRefs(meta: ByteArray, iref: IsoBox): List<HeifRef> {
            val (version, _) = fullBox(meta, iref)
            if (version > 1) unsupported("iref version $version")
            val width = if (version == 0) 2 else 4
            val out = ArrayList<HeifRef>()
            for (r in Isobmff.boxes(ArraySource(meta), iref.body + 4, iref.end)) {
                var at = r.body.toInt()
                if (at + width + 2 > r.end) unsupported("${r.type} reference is cut short")
                val from = Isobmff.uint(meta, at, width)
                at += width
                val count = Isobmff.u16(meta, at)
                at += 2
                if (at + count.toLong() * width > r.end) unsupported("${r.type} reference lists $count items past its end")
                out += HeifRef(r.type, from, List(count) { Isobmff.uint(meta, at + it * width, width) })
            }
            return out
        }

        private fun readIpma(meta: ByteArray, box: IsoBox): Ipma {
            val (version, flags) = fullBox(meta, box)
            if (version > 1) unsupported("ipma version $version")
            var at = box.body.toInt() + 4
            val count = Isobmff.u32(meta, at)
            at += 4
            if (count > (box.end - at) / 3) unsupported("ipma claims $count entries")
            val wide = flags and 1 != 0
            val idWidth = if (version < 1) 2 else 4
            val entries = ArrayList<IpmaEntry>()
            val seen = HashSet<Long>()
            repeat(count.toInt()) {
                val id = Isobmff.uint(meta, at, idWidth)
                at += idWidth
                val n = Isobmff.uint(meta, at, 1).toInt()
                at += 1
                val width = if (wide) 2 else 1
                if (at + n.toLong() * width > box.end) unsupported("ipma entry for item $id is cut short")
                val assoc = List(n) { k ->
                    val v = Isobmff.uint(meta, at + k * width, width).toInt()
                    if (wide) IpmaAssoc(v and 0x8000 != 0, v and 0x7FFF) else IpmaAssoc(v and 0x80 != 0, v and 0x7F)
                }
                at += n * width
                if (!seen.add(id)) unsupported("ipma lists item $id twice")
                entries += IpmaEntry(id, assoc)
            }
            if (at != box.end.toInt()) unsupported("ipma has ${box.end - at} bytes it does not describe")
            return Ipma(box, version, flags, entries)
        }

        private fun readIloc(meta: ByteArray, box: IsoBox): IlocBox {
            val (version, _) = fullBox(meta, box)
            if (version > 2) unsupported("iloc version $version")
            var at = box.body.toInt() + 4
            val sizes = Isobmff.u16(meta, at)
            at += 2
            val offsetSize = sizes shr 12
            val lengthSize = (sizes shr 8) and 0xF
            val baseSize = (sizes shr 4) and 0xF
            val indexSize = if (version >= 1) sizes and 0xF else 0
            for (w in intArrayOf(offsetSize, lengthSize, baseSize, indexSize)) if (w != 0 && w != 4 && w != 8) unsupported("iloc field width $w")
            // Without a length field every extent is "to the end": not something a rotate can check or move, and every entry
            // could then be zero bytes wide, so a hostile count would allocate millions of empty extents.
            if (lengthSize == 0) unsupported("iloc has no length field")
            val entryBytes = indexSize + offsetSize + lengthSize
            val itemWidth = if (version < 2) 2 else 4
            val declared = Isobmff.uint(meta, at, itemWidth)
            at += itemWidth
            if (declared > (box.end - at) / 6) unsupported("iloc claims $declared items")
            val items = ArrayList<IlocItem>()
            var extentsSeen = 0
            repeat(declared.toInt()) {
                val id = Isobmff.uint(meta, at, itemWidth)
                at += itemWidth
                var method = 0
                if (version >= 1) {
                    method = Isobmff.u16(meta, at) and 0xF
                    at += 2
                }
                val dataRef = Isobmff.u16(meta, at)
                at += 2
                val baseAt = if (baseSize > 0) at else -1
                val base = Isobmff.uint(meta, at, baseSize)
                at += baseSize
                val extentCount = Isobmff.u16(meta, at)
                at += 2
                if (extentCount.toLong() * entryBytes > box.end - at) unsupported("iloc item $id claims $extentCount extents past the end of its box")
                val extents = ArrayList<IlocExtent>(extentCount)
                repeat(extentCount) {
                    if (++extentsSeen > MAX_EXTENTS) unsupported("iloc lists more than $MAX_EXTENTS extents")
                    at += indexSize
                    val offsetAt = if (offsetSize > 0) at else -1
                    val offset = Isobmff.uint(meta, at, offsetSize)
                    at += offsetSize
                    val length = Isobmff.uint(meta, at, lengthSize)
                    at += lengthSize
                    if (at > box.end) unsupported("iloc is cut short")
                    extents += IlocExtent(offset, length, offsetAt)
                }
                items += IlocItem(id, method, dataRef, base, baseAt, extents)
            }
            if (at != box.end.toInt()) unsupported("iloc has ${box.end - at} bytes it does not describe")
            return IlocBox(box, version, offsetSize, baseSize, items)
        }
    }
}

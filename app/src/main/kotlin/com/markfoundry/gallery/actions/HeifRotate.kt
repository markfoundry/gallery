package com.markfoundry.gallery.actions

import java.io.OutputStream

/**
 * The lossless rotate of a HEIC or HEIF still (docs/ROTATE.md): the picture is never decoded or encoded. A quarter turn
 * changes the container's `irot` property (rotation, anticlockwise, in units of 90 degrees) on the primary image and on
 * the items that must look the same as it (its thumbnails and its auxiliary images: gain map, depth, alpha).
 *
 * - [Plan.InPlace] (case A): every one of those items already has an `irot`, and each `irot` property is used by no
 *   other item. The byte of each changes (like the JPEG 2-byte orientation patch); nothing moves.
 * - [Plan.Copy] (case B): an item has no `irot` yet, or one shared with an item that must not turn. The `meta` box is
 *   rebuilt (a property added, `ipma` entries pointed at it) and the bytes after it shift, so the `iloc` offsets of
 *   items stored after `meta` are moved by the growth. Every item's own bytes are copied as they are.
 * - [Plan.Refused]: anything not fully understood (mirror, grid of unknown shape, data in another file, sequences,
 *   damaged or cut boxes). The file is left alone and the caller falls to the next rule.
 *
 * If the file has an Exif item with an Orientation (1, 3, 6 or 8), the value is set to match the new rotation (the way
 * phones write them), so a reader that looks only at Exif and one that looks only at `irot` agree. This matters: Android's
 * full-size decoder follows `irot` and ignores the Exif value, but the system thumbnail of a file that carries an embedded
 * thumbnail (`thmb`) follows the Exif value and ignores `irot` (both measured on the emulator, docs/ROTATE.md), but only
 * when the Exif item has an Orientation tag: with no tag (or no Exif item) the thumbnail follows `irot`, so there is
 * nothing to set and the `irot` change alone turns it.
 */
object HeifRotate {
    /** [bytes] written over [old] at [offset] of the original file. */
    class Patch(val offset: Long, val old: ByteArray, val bytes: ByteArray)

    /** What the rotated file must show: the rotation of each item, and the Exif Orientation when it was changed. */
    class Expect(val angles: Map<Long, Int>, val exifOrientation: Int?, val exifItem: Long?)

    sealed interface Plan {
        class Refused(val reason: String) : Plan

        sealed interface Ok : Plan {
            val expect: Expect
            val primary: Long
        }

        /** [patches] go over the file in order (the primary's last). */
        class InPlace(val patches: List<Patch>, override val expect: Expect, override val primary: Long) : Ok

        /**
         * A new file: the original up to `meta`, [newMeta], then the original after it. [headPatches], [metaPatches] and
         * [tailPatches] are in the original's positions (before `meta`, inside it, after it); [newMeta] already holds the
         * second kind, and the tail's land [shift] bytes later.
         */
        class Copy(
            val metaStart: Long,
            val metaEnd: Long,
            val newMeta: ByteArray,
            val headPatches: List<Patch>,
            val metaPatches: List<Patch>,
            val tailPatches: List<Patch>,
            override val expect: Expect,
            override val primary: Long,
        ) : Ok {
            val shift: Long get() = newMeta.size - (metaEnd - metaStart)

            /** Streams the new file into [out]. */
            fun write(src: ByteSource, out: OutputStream) {
                copy(src, 0, metaStart, headPatches, out)
                out.write(newMeta)
                copy(src, metaEnd, src.size, tailPatches, out)
            }

            /** The length of the new file for an original of [originalSize] bytes. */
            fun size(originalSize: Long): Long = originalSize + shift
        }
    }

    /** The EXIF Orientation phones write for each `irot` angle. */
    private val EXIF_FOR_ANGLE = intArrayOf(1, 8, 3, 6)

    /** How much `irot` angle (anticlockwise quarter turns) a turn of [degrees] clockwise adds; 0 when it is a whole turn. */
    fun anticlockwiseSteps(degrees: Int): Int = if (degrees % 90 != 0) 0 else Math.floorMod(-(degrees / 90), 4)

    /** The plan for turning [src] by [degrees] clockwise (a quarter turn or a multiple). Never throws. */
    fun plan(src: ByteSource, degrees: Int): Plan = try {
        planOrThrow(src, degrees)
    } catch (e: HeifUnsupported) {
        Plan.Refused(e.message ?: "not understood")
    } catch (e: RuntimeException) {
        Plan.Refused("unexpected ${e.javaClass.simpleName}: ${e.message}")
    } catch (_: OutOfMemoryError) {
        Plan.Refused("not enough memory to read it")
    }

    /** True when [src] reads as a HEIF still this code understands (the rotation of its primary is then [angleOf]). */
    fun readable(src: ByteSource): Boolean = try {
        HeifLayout.read(src)
        true
    } catch (_: HeifUnsupported) {
        false
    } catch (_: OutOfMemoryError) {
        false
    }

    /** The `irot` angle of [id] (0 when it has none). */
    internal fun angleOf(h: HeifLayout, id: Long): Int {
        val irot = h.propsOf(id).filter { it.second.type == "irot" }
        if (irot.size > 1) unsupported("item $id has ${irot.size} irot properties")
        return irot.firstOrNull()?.let { h.meta[it.second.box.body.toInt()].toInt() and 3 } ?: 0
    }

    /** The primary image and every item that has to turn with it. */
    internal fun family(h: HeifLayout): Set<Long> {
        val out = linkedSetOf(h.primary)
        var grew = true
        var rounds = 0
        while (grew) {
            if (++rounds > 16) unsupported("references nest too deep")
            grew = false
            for (r in h.refs) {
                if ((r.type == "thmb" || r.type == "auxl") && r.from !in out && r.to.any { it in out }) {
                    if (r.from !in h.items) unsupported("${r.type} from unknown item ${r.from}")
                    out += r.from
                    grew = true
                }
            }
        }
        return out
    }

    private fun planOrThrow(src: ByteSource, degrees: Int): Plan {
        val steps = anticlockwiseSteps(degrees)
        if (steps == 0) unsupported("$degrees degrees is not a quarter turn")
        val h = HeifLayout.read(src)
        val family = family(h)
        // Pictures tied together by a group box, or derived from the ones that turn, would be left half-turned.
        if (h.children.any { it.type == "grpl" }) unsupported("the file has a group (grpl) box that ties pictures together")
        h.items.values.firstOrNull { it.type == "tmap" }?.let { unsupported("item ${it.id} is a tone-mapped (tmap) image, derived from other pictures") }
        h.refs.firstOrNull { it.type == "dimg" && it.to.any { t -> t in family } }
            ?.let { unsupported("item ${it.from} is derived (dimg) from a picture that turns") }
        val old = HashMap<Long, Int>()
        val irotIndex = HashMap<Long, Int>()
        for (id in family) {
            val props = h.propsOf(id)
            if (props.isEmpty()) unsupported("item $id has no properties")
            if (props.any { it.second.type == "imir" }) unsupported("item $id is mirrored")
            val irots = props.filter { it.second.type == "irot" }
            if (irots.size > 1) unsupported("item $id has ${irots.size} irot properties")
            val clap = props.indexOfFirst { it.second.type == "clap" }
            val irot = props.indexOfFirst { it.second.type == "irot" }
            if (clap >= 0 && irot >= 0 && clap > irot) unsupported("item $id crops after it turns")
            irots.firstOrNull()?.let { (assoc, prop) ->
                if (prop.box.size != 9L) unsupported("irot of ${prop.box.size} bytes")
                irotIndex[id] = assoc.index
            }
            old[id] = angleOf(h, id)
        }
        // One angle for the whole family: an item that already turns differently is not given an irot of ours to make it match.
        old.entries.firstOrNull { it.value != old.getValue(h.primary) }
            ?.let { unsupported("item ${it.key} is turned differently from the primary (${it.value} against ${old.getValue(h.primary)})") }
        val next = old.mapValues { (it.value + steps) and 3 }
        val hasThumbnail = h.refs.any { it.type == "thmb" && h.primary in it.to }
        val exif = exifPatch(h, src, next.getValue(h.primary), hasThumbnail)
        val expect = Expect(next, exif?.second, exif?.third)
        val exifPatch = exif?.first

        // Case A: every family item has its own irot, shared with nothing outside the family.
        val inPlace = family.all { it in irotIndex } && irotIndex.values.toSet().all { index ->
            h.ipma.entries.all { e -> e.itemId in family || e.assoc.none { it.index == index } }
        }
        if (inPlace) {
            val byProp = irotIndex.values.toSet().map { index ->
                val prop = h.props[index - 1]
                val at = h.metaStart + prop.box.body
                val was = h.meta[prop.box.body.toInt()]
                val users = irotIndex.filterValues { it == index }.keys
                val turned = (((was.toInt() and 3) + steps) and 3)
                Triple(users, at, Patch(at, byteArrayOf(was), byteArrayOf(((was.toInt() and 0xFC) or turned).toByte())))
            }
            // Written in this order: the thumbnails and auxiliary images, then the primary, then the Exif value. PatchWrite undoes
            // all of it when a write fails. If the app is killed between two of these 1 or 2 byte writes nothing undoes them
            // (there is no journal): the order only makes a thumbnail, not the picture, the likelier part to be left behind.
            val ordered = byProp.sortedBy { h.primary in it.first }.map { it.third }
            return Plan.InPlace(ordered + listOfNotNull(exifPatch), expect, h.primary)
        }
        return buildCopy(h, src, family, next, irotIndex, exifPatch, expect)
    }

    /**
     * The Exif Orientation change (patch, new value, item) for a primary that ends up turned [primaryAngle], or null when
     * there is nothing to change. With no Orientation tag (no Exif item, or a readable one without the tag) there is
     * nothing to set: the system thumbnail then follows `irot` (measured, docs/ROTATE.md). An Orientation that exists but
     * cannot be read (a LONG, a count other than 1, a damaged block) is not "none": with a [thumbnail], whose grid image
     * follows the Exif value alone, it refuses the file. So does a value outside 1..8, which nobody measured.
     */
    private fun exifPatch(h: HeifLayout, src: ByteSource, primaryAngle: Int, thumbnail: Boolean): Triple<Patch, Int, Long>? {
        val exifItems = h.items.values.filter { it.type == "Exif" }
        if (exifItems.size > 1) unsupported("${exifItems.size} Exif items")
        val item = exifItems.firstOrNull() ?: return null
        val unreadable = "the Exif Orientation of this file cannot be read"
        val ranges = h.dataRanges(item.id) ?: return if (thumbnail) unsupported(unreadable) else null
        if (ranges.size != 1) unsupported("Exif item in ${ranges.size} pieces")
        val r = ranges[0]
        val head = src.read(r.start, 4)
        if (head.size < 4) return if (thumbnail) unsupported(unreadable) else null
        val tiff = r.start + 4 + Isobmff.u32(head, 0)
        if (tiff + 8 > r.end) return if (thumbnail) unsupported(unreadable) else null
        val found = when (val read = JpegOrientation.readTiff(src, tiff, r.end)) {
            JpegOrientation.TiffOrientation.Absent -> return null
            JpegOrientation.TiffOrientation.Unreadable -> return if (thumbnail) unsupported(unreadable) else null
            is JpegOrientation.TiffOrientation.Read -> read.found
        }
        val value = found.value
        if (value !in 1..8) {
            if (thumbnail) unsupported("Exif Orientation $value is not one the system thumbnail is known to follow")
            return null
        }
        if (value !in intArrayOf(1, 3, 6, 8)) unsupported("Exif Orientation $value is a mirror")
        val to = EXIF_FOR_ANGLE[primaryAngle]
        if (to == value) return null
        return Triple(Patch(found.offset, JpegOrientation.encode(value, found.little), JpegOrientation.encode(to, found.little)), to, item.id)
    }

    private fun buildCopy(
        h: HeifLayout,
        src: ByteSource,
        family: Set<Long>,
        next: Map<Long, Int>,
        irotIndex: Map<Long, Int>,
        exifPatch: Patch?,
        expect: Expect,
    ): Plan.Copy {
        // One property per new angle: an irot already in ipco with exactly that value, else a new one at the end.
        val existing = HashMap<Int, Int>()
        h.props.forEachIndexed { i, p ->
            if (p.type == "irot" && p.box.size == 9L) existing.putIfAbsent(h.meta[p.box.body.toInt()].toInt() and 0xFF, i + 1)
        }
        val added = ArrayList<Int>()
        val indexFor = HashMap<Int, Int>()
        for (angle in next.values.toSortedSet()) {
            indexFor[angle] = existing[angle] ?: run {
                added += angle
                h.props.size + added.size
            }
        }
        val biggest = indexFor.values.max()
        if (biggest > h.ipma.maxIndex) unsupported("property $biggest does not fit the ipma index")

        val meta = h.meta.copyOf()
        // Exif data inside the meta box (idat) is patched before the box is rebuilt; elsewhere it is patched on the way through.
        val head = ArrayList<Patch>()
        val inside = ArrayList<Patch>()
        val tail = ArrayList<Patch>()
        if (exifPatch != null) {
            when {
                exifPatch.offset >= h.metaStart && exifPatch.offset < h.metaEnd -> {
                    exifPatch.bytes.copyInto(meta, (exifPatch.offset - h.metaStart).toInt())
                    inside += exifPatch
                }
                exifPatch.offset < h.metaStart -> head += exifPatch
                else -> tail += exifPatch
            }
        }

        // The data of items kept after meta moves by the growth of meta.
        val grow = Isobmff.box("irot", byteArrayOf(0)).size.toLong() * added.size + ipmaGrowth(h, family, irotIndex)
        shiftOffsets(h, meta, grow)

        val ipma = writeIpma(h, family, irotIndex, next, indexFor)
        val newIrots = added.map { Isobmff.box("irot", byteArrayOf(it.toByte())) }
        // Rebuilt boxes keep the header length (8, or 16 for a 64-bit size) of the box they replace: the planned growth stays exact.
        val ipco = Isobmff.boxWith(h.ipco.headerLen, "ipco", h.meta.copyOfRange(h.ipco.body.toInt(), h.ipco.end.toInt()), *newIrots.toTypedArray())
        val iprp = Isobmff.boxWith(
            h.iprp.headerLen,
            "iprp",
            *Isobmff.boxes(ArraySource(h.meta), h.iprp.body, h.iprp.end).map { b ->
                when (b.type) {
                    "ipco" -> ipco
                    "ipma" -> ipma
                    else -> meta.copyOfRange(b.start.toInt(), b.end.toInt())
                }
            }.toTypedArray(),
        )
        val versionFlags = h.meta.copyOfRange(h.childrenStart - 4, h.childrenStart)
        val children = h.children.map { c -> if (c.start == h.iprp.start) iprp else meta.copyOfRange(c.start.toInt(), c.end.toInt()) }
        val newMeta = Isobmff.boxWith(h.childrenStart - 4, "meta", versionFlags, *children.toTypedArray())
        val shift = newMeta.size - h.meta.size.toLong()
        if (shift != grow) unsupported("meta grew by $shift, planned $grow")
        return Plan.Copy(h.metaStart, h.metaEnd, newMeta, head, inside, tail, expect, h.primary)
    }

    private fun ipmaGrowth(h: HeifLayout, family: Set<Long>, irotIndex: Map<Long, Int>): Long {
        val width = if (h.ipma.wideIndex) 2 else 1
        return family.count { it !in irotIndex }.toLong() * width
    }

    private fun writeIpma(h: HeifLayout, family: Set<Long>, irotIndex: Map<Long, Int>, next: Map<Long, Int>, indexFor: Map<Int, Int>): ByteArray {
        val ipma = h.ipma
        val out = java.io.ByteArrayOutputStream()
        out.write(h.meta, ipma.box.body.toInt(), 4)
        out.write(Isobmff.be32(ipma.entries.size.toLong()))
        for (e in ipma.entries) {
            var assoc = e.assoc
            if (e.itemId in family) {
                val index = indexFor.getValue(next.getValue(e.itemId))
                val was = irotIndex[e.itemId]
                val at = if (was == null) -1 else e.assoc.indexOfFirst { it.index == was }
                assoc = if (at >= 0) {
                    e.assoc.toMutableList().also { it[at] = IpmaAssoc(it[at].essential, index) }
                } else {
                    e.assoc + IpmaAssoc(true, index)
                }
            }
            if (assoc.size > 255) unsupported("item ${e.itemId} would have ${assoc.size} properties")
            val id = if (ipma.version < 1) 2 else 4
            val idBytes = ByteArray(id).also { Isobmff.putUint(it, 0, id, e.itemId) }
            out.write(idBytes)
            out.write(assoc.size)
            for (a in assoc) {
                if (ipma.wideIndex) {
                    val v = (if (a.essential) 0x8000 else 0) or a.index
                    out.write(v shr 8)
                    out.write(v and 0xFF)
                } else {
                    out.write((if (a.essential) 0x80 else 0) or a.index)
                }
            }
        }
        return Isobmff.boxWith(ipma.box.headerLen, "ipma", out.toByteArray())
    }

    /** Moves every `iloc` offset that points after the meta box by [grow]; offsets before it stay. */
    private fun shiftOffsets(h: HeifLayout, meta: ByteArray, grow: Long) {
        if (grow == 0L) return
        val iloc = h.iloc
        for (item in iloc.items) {
            if (item.method == 1) continue
            if (item.method != 0) unsupported("item ${item.id} uses construction method ${item.method}")
            if (item.dataRef != 0) unsupported("item ${item.id} has its data in another file")
            val starts = item.extents.map { item.base + it.offset }
            val after = starts.map { it >= h.metaEnd }
            if (after.any { it } && !after.all { it }) unsupported("item ${item.id} has data on both sides of meta")
            if (starts.any { it >= h.metaStart && it < h.metaEnd }) unsupported("item ${item.id} has data inside meta")
            if (after.isEmpty() || !after.all { it }) continue
            if (iloc.baseSize > 0) {
                Isobmff.putUint(meta, item.baseAt, iloc.baseSize, item.base + grow)
            } else {
                if (iloc.offsetSize == 0) unsupported("item ${item.id} has no offset field to move")
                for (e in item.extents) Isobmff.putUint(meta, e.offsetAt, iloc.offsetSize, e.offset + grow)
            }
        }
    }

    /** Streams [from] to [to] of [src] into [out], with [patches] (in [src]'s positions) written over what they replace. */
    private fun copy(src: ByteSource, from: Long, to: Long, patches: List<Patch>, out: OutputStream) {
        var pos = from
        while (pos < to) {
            val chunk = src.read(pos, minOf(1L shl 20, to - pos).toInt())
            if (chunk.isEmpty()) throw java.io.IOException("HeifRotate.copy: the file ended at $pos of $to")
            for (p in patches) {
                val start = maxOf(p.offset, pos)
                val end = minOf(p.offset + p.bytes.size, pos + chunk.size)
                if (start < end) p.bytes.copyInto(chunk, (start - pos).toInt(), (start - p.offset).toInt(), (end - p.offset).toInt())
            }
            out.write(chunk)
            pos += chunk.size
        }
    }

    /**
     * Checks [after] (the patched temp copy, or the rotated copy) against [before] and the [plan]: it reads, every item's
     * rotation is what was planned and no other item's changed, every item's bytes are the same (the Exif item only at
     * the changed orientation), and nothing else in the file moved or changed. Null when all of it holds, else why not.
     */
    fun verify(before: ByteSource, after: ByteSource, plan: Plan.Ok): String? {
        try {
            val a = HeifLayout.read(before)
            val b = HeifLayout.read(after)
            if (b.primary != a.primary || b.items.keys != a.items.keys) return "the items changed"
            if (b.items.any { (id, item) -> a.items.getValue(id).type != item.type }) return "an item changed type"
            if (b.refs.size != a.refs.size || b.refs.indices.any { b.refs[it].type != a.refs[it].type || b.refs[it].from != a.refs[it].from || b.refs[it].to != a.refs[it].to }) {
                return "the references changed"
            }
            for ((id, angle) in plan.expect.angles) if (angleOf(b, id) != angle) return "item $id is turned ${angleOf(b, id)}, not $angle"
            for (id in a.items.keys - plan.expect.angles.keys) {
                if (describe(a, id) != describe(b, id)) return "item $id changed its properties"
            }
            // A turned item changes its irot and nothing else: the other properties, their essential bits and their order stay.
            for (id in plan.expect.angles.keys) {
                if (describe(a, id, skipIrot = true) != describe(b, id, skipIrot = true)) return "item $id changed its properties besides irot"
            }
            for (id in a.items.keys) {
                if (a.iloc.items.none { it.id == id } != b.iloc.items.none { it.id == id }) return "item $id lost its data"
                if (id == plan.expect.exifItem) continue
                if (a.digest(before, id) != b.digest(after, id)) return "the bytes of item $id changed"
            }
            plan.expect.exifItem?.let { if (!sameExceptPatches(a, before, b, after, it, plan)) return "the Exif item changed more than its orientation" }
            return when (plan) {
                is Plan.InPlace -> if (differsOnlyAt(before, after, plan.patches)) null else "the file changed outside the patched bytes"
                is Plan.Copy -> copyMatches(before, after, plan)
            }
        } catch (e: HeifUnsupported) {
            return "the result does not read: ${e.message}"
        } catch (e: RuntimeException) {
            return "the result does not read: ${e.javaClass.simpleName}"
        }
    }

    /** Each property of [id], by type and bytes, for "did this item change". */
    private fun describe(h: HeifLayout, id: Long, skipIrot: Boolean = false): List<String> = h.propsOf(id).filter { !skipIrot || it.second.type != "irot" }.map { (a, p) ->
        "${a.essential}:${p.type}:" + h.meta.copyOfRange(p.box.start.toInt(), p.box.end.toInt()).joinToString("") { "%02x".format(it) }
    }

    private fun sameExceptPatches(a: HeifLayout, before: ByteSource, b: HeifLayout, after: ByteSource, id: Long, plan: Plan.Ok): Boolean {
        val ra = a.dataRanges(id) ?: return false
        val rb = b.dataRanges(id) ?: return false
        if (ra.size != rb.size) return false
        val patches = when (plan) {
            is Plan.InPlace -> plan.patches
            is Plan.Copy -> plan.headPatches + plan.metaPatches + plan.tailPatches
        }
        for (i in ra.indices) {
            if (ra[i].length != rb[i].length) return false
            val x = before.read(ra[i].start, ra[i].length.toInt())
            val y = after.read(rb[i].start, rb[i].length.toInt())
            if (x.size != y.size) return false
            val patched = x.copyOf()
            for (p in patches) {
                val s = maxOf(p.offset, ra[i].start)
                val e = minOf(p.offset + p.bytes.size, ra[i].end)
                if (s < e) p.bytes.copyInto(patched, (s - ra[i].start).toInt(), (s - p.offset).toInt(), (e - p.offset).toInt())
            }
            if (!patched.contentEquals(y)) return false
        }
        return true
    }

    /** True when [a] and [b] are as long as each other and equal except at the [patches], which hold the new bytes in [b]. */
    internal fun differsOnlyAt(a: ByteSource, b: ByteSource, patches: List<Patch>, block: Int = 1 shl 20): Boolean {
        if (a.size != b.size) return false
        var pos = 0L
        while (pos < a.size) {
            val x = a.read(pos, block)
            val y = b.read(pos, block)
            if (x.size != y.size || x.isEmpty()) return false
            for (p in patches) {
                val s = maxOf(p.offset, pos)
                val e = minOf(p.offset + p.bytes.size, pos + x.size)
                if (s < e) p.bytes.copyInto(x, (s - pos).toInt(), (s - p.offset).toInt(), (e - p.offset).toInt())
            }
            if (!x.contentEquals(y)) return false
            pos += x.size
        }
        return true
    }

    /** The rotated copy is the original with meta swapped for the new one, and the planned patches on the way. */
    private fun copyMatches(before: ByteSource, after: ByteSource, plan: Plan.Copy): String? {
        if (after.size != plan.size(before.size)) return "the copy is ${after.size} bytes, expected ${plan.size(before.size)}"
        val head = plan.metaStart
        val tailFrom = plan.metaEnd
        var pos = 0L
        while (pos < head) {
            val n = minOf(1L shl 20, head - pos).toInt()
            val p = before.read(pos, n)
            plan.headPatches.forEach { patch -> overlay(p, pos, patch) }
            if (!p.contentEquals(after.read(pos, n))) return "the copy differs before meta"
            pos += n
        }
        pos = tailFrom
        while (pos < before.size) {
            val n = minOf(1L shl 20, before.size - pos).toInt()
            val p = before.read(pos, n)
            plan.tailPatches.forEach { patch -> overlay(p, pos, patch) }
            val q = after.read(pos + plan.shift, n)
            if (!p.contentEquals(q)) return "the copy differs after meta"
            pos += n
        }
        return null
    }

    private fun overlay(chunk: ByteArray, pos: Long, p: Patch) {
        val s = maxOf(p.offset, pos)
        val e = minOf(p.offset + p.bytes.size, pos + chunk.size)
        if (s < e) p.bytes.copyInto(chunk, (s - pos).toInt(), (s - p.offset).toInt(), (e - p.offset).toInt())
    }
}

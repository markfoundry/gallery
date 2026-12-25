package com.markfoundry.gallery.convert

/** A run of bytes of a file: [start] up to, not including, [end]. */
data class ByteRange(val start: Long, val end: Long) {
    val length: Long get() = (end - start).coerceAtLeast(0)
}

/**
 * The pictures a JPEG's multi-picture (MPF) index lists after the primary, and what each is: the one rule behind
 * "extra images inside" for the bulk screen and the single-photo path, and behind which bytes after the primary image
 * are explained at run time.
 *
 *  - a large thumbnail (MP type [JpegStructure.MPF_THUMBNAIL_1] or [JpegStructure.MPF_THUMBNAIL_2]) is a preview the
 *    HEIC simply makes again: dropped without asking;
 *  - the gain map of an Ultra HDR photo is the picture the XMP declares (`Item:Semantic="GainMap"` with its
 *    `Item:Length`), else the biggest of the rest when the photo is known to be Ultra HDR: the Ultra HDR choice;
 *  - every other picture (a depth or disparity map, a second shot, a gain map nobody declared, a small picture of
 *    undefined type) is an extra image: the extra images choice. Size does not make one silent: only the type does.
 */
object MpfImages {
    enum class Kind { THUMBNAIL, GAIN_MAP, OTHER }

    data class Picture(val entry: JpegStructure.MpfEntry, val kind: Kind)

    class Classified(val pictures: List<Picture>) {
        val gainMap: Picture? get() = pictures.firstOrNull { it.kind == Kind.GAIN_MAP }
        val extra: List<Picture> get() = pictures.filter { it.kind == Kind.OTHER }

        /** Pictures beyond the gain map and the thumbnails: they need the extra images choice. */
        val hasExtraImages: Boolean get() = pictures.any { it.kind == Kind.OTHER }
    }

    private val thumbnailTypes = setOf(JpegStructure.MPF_THUMBNAIL_1, JpegStructure.MPF_THUMBNAIL_2)

    private val itemTag = Regex("""<\w+:Item\b[^>]*>""")
    private val semantic = Regex("""Semantic\s*=\s*["']GainMap["']""")
    private val length = Regex("""Length\s*=\s*["'](\d+)["']""")

    /** The byte length the XMP declares for its gain map item, or null when it declares none (or no gain map item). */
    fun declaredGainMapLength(xmp: String?): Long? = xmp?.let { text ->
        itemTag.findAll(text).map { it.value }.firstOrNull { semantic.containsMatchIn(it) }?.let { tag -> length.find(tag)?.groupValues?.get(1)?.toLongOrNull() }
    }

    private fun declaresGainMap(xmp: String?) = xmp?.let { text -> itemTag.findAll(text).any { semantic.containsMatchIn(it.value) } } == true

    /** [info]'s pictures by kind. [ultraHdr]: the photo is known to be Ultra HDR (its gain map XMP was found). */
    fun classify(info: JpegStructure.Info, ultraHdr: Boolean): Classified {
        val candidates = info.mpfEntries.filter { it.type !in thumbnailTypes }
        val declared = declaredGainMapLength(info.xmp)
        val gain = if (ultraHdr || declaresGainMap(info.xmp)) {
            declared?.let { l -> candidates.firstOrNull { it.size == l } } ?: candidates.maxByOrNull { it.size }
        } else {
            null
        }
        return Classified(info.mpfEntries.map { e -> Picture(e, if (e.type in thumbnailTypes) Kind.THUMBNAIL else if (e == gain) Kind.GAIN_MAP else Kind.OTHER) })
    }

    /** The photo holds pictures that need the extra images choice (for the bulk screen's flag and the single-photo path). */
    fun hasExtraImages(info: JpegStructure.Info, ultraHdr: Boolean): Boolean = classify(info, ultraHdr).hasExtraImages

    /** Where the pictures that may go are in the file: thumbnails always, the gain map with [allowGainMap], the others with [allowExtra]. */
    fun ranges(c: Classified, allowGainMap: Boolean, allowExtra: Boolean): List<ByteRange> = c.pictures
        .filter { p ->
            when (p.kind) {
                Kind.THUMBNAIL -> true
                Kind.GAIN_MAP -> allowGainMap
                Kind.OTHER -> allowExtra
            }
        }
        .map { ByteRange(it.entry.start, it.entry.start + it.entry.size) }

    /** How many bytes of [from] until [to] those pictures really cover (overlaps counted once). */
    fun explainedBytes(c: Classified, allowGainMap: Boolean, allowExtra: Boolean, from: Long, to: Long): Long =
        covered(ranges(c, allowGainMap, allowExtra), from, to)

    /** The bytes of [from] until [to] inside any of [ranges], each byte once. */
    fun covered(ranges: List<ByteRange>, from: Long, to: Long): Long {
        var total = 0L
        var at = from
        for (r in ranges.sortedBy { it.start }) {
            val s = maxOf(r.start, at)
            val e = minOf(r.end, to)
            if (e > s) {
                total += e - s
                at = e
            }
        }
        return total
    }
}

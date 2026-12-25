package com.markfoundry.gallery.convert

import com.markfoundry.gallery.actions.ByteSource

/**
 * The JPEG's EXIF as HeifWriter takes it: the APP1 payload **with** its `Exif\0\0` prefix (measured: a bare TIFF block
 * is accepted and every tag is lost). [facts] reads what the converter decides on; [forUpright] patches a copy for a
 * photo that was decoded upright: Orientation 1, PixelX/YDimension to the upright size, and the IFD1 thumbnail dropped
 * when the photo was turned (it would show sideways). Every other byte (dates, offsets, GPS, MakerNote) stays.
 * A block whose TIFF cannot be read is "damaged": null, and the photo keeps its JPG.
 */
object ExifBlock {
    data class Facts(val orientation: Int?, val hasGps: Boolean, val hasThumbnail: Boolean, val pixelWidth: Int?, val pixelHeight: Int?)

    private const val PREFIX = 6
    private const val ORIENTATION = 0x0112
    private const val EXIF_IFD = 0x8769
    private const val GPS_IFD = 0x8825
    private const val PIXEL_X = 0xA002
    private const val PIXEL_Y = 0xA003
    private const val GPS_LATITUDE = 0x0002
    private const val GPS_LONGITUDE = 0x0004
    private const val MAX_ENTRIES = 512

    fun extract(src: ByteSource, info: JpegStructure.Info): ByteArray? {
        val s = info.exif ?: return null
        val b = src.read(s.offset, s.length)
        return b.takeIf { it.size == s.length && it.size > PREFIX }
    }

    /** One IFD entry: where it is in the TIFF, its tag, type and count, and where its value sits. */
    private class Entry(val at: Int, val tag: Int, val type: Int, val count: Long)

    private fun entries(t: Tiff, ifd: Int): List<Entry>? {
        val n = t.u16(ifd) ?: return null
        if (n > MAX_ENTRIES || ifd + 2 + 12L * n + 4 > t.bytes.size) return null
        return (0 until n).map { k ->
            val e = ifd + 2 + 12 * k
            Entry(e, t.u16(e)!!, t.u16(e + 2)!!, t.u32(e + 4)!!)
        }
    }

    private fun Tiff.offset(at: Int): Int? = u32(at)?.takeIf { it in 8 until bytes.size }?.toInt()

    private fun Tiff.small(e: Entry): Int? = when {
        e.count != 1L -> null
        e.type == 3 -> u16(e.at + 8)
        e.type == 4 -> u32(e.at + 8)?.toInt()
        else -> null
    }

    private class Parsed(val tiff: Tiff, val ifd0: Int, val ifd0Entries: List<Entry>, val exif: List<Entry>?, val gps: List<Entry>?, val nextAt: Int)

    private fun parse(block: ByteArray): Parsed? {
        if (block.size < PREFIX + 8) return null
        if (String(block, 0, PREFIX, Charsets.ISO_8859_1) != "Exif\u0000\u0000") return null
        val tiff = Tiff.of(block.copyOfRange(PREFIX, block.size)) ?: return null
        val ifd0 = tiff.offset(4) ?: return null
        val list = entries(tiff, ifd0) ?: return null
        val exif = list.firstOrNull { it.tag == EXIF_IFD }?.let { e -> tiff.offset(e.at + 8)?.let { entries(tiff, it) ?: return null } }
        val gps = list.firstOrNull { it.tag == GPS_IFD }?.let { e -> tiff.offset(e.at + 8)?.let { entries(tiff, it) ?: return null } }
        return Parsed(tiff, ifd0, list, exif, gps, ifd0 + 2 + 12 * list.size)
    }

    fun facts(block: ByteArray): Facts? {
        val p = parse(block) ?: return null
        val t = p.tiff
        val orientation = p.ifd0Entries.firstOrNull { it.tag == ORIENTATION }?.let { t.small(it) }
        val gps = p.gps.orEmpty().any { it.tag == GPS_LATITUDE || it.tag == GPS_LONGITUDE }
        val thumbnail = (t.u32(p.nextAt) ?: 0L) != 0L
        val w = p.exif?.firstOrNull { it.tag == PIXEL_X }?.let { t.small(it) }
        val h = p.exif?.firstOrNull { it.tag == PIXEL_Y }?.let { t.small(it) }
        return Facts(orientation, gps, thumbnail, w, h)
    }

    /**
     * The block for a photo encoded upright at [width] x [height]. Turned (orientation other than 1): Orientation 1,
     * the pixel size, no thumbnail. [resized] (the photo lost an odd row or column, see `OddSize`): the pixel size too,
     * while its thumbnail stays (one pixel does not turn it). Otherwise the block comes back byte for byte.
     */
    fun forUpright(block: ByteArray, width: Int, height: Int, resized: Boolean = false): ByteArray? {
        val p = parse(block) ?: return null
        val t = p.tiff
        val orientationEntry = p.ifd0Entries.firstOrNull { it.tag == ORIENTATION }
        val turned = orientationEntry?.let { t.small(it) }?.let { it != 1 } == true
        if (!turned && !resized) return block.copyOf()
        if (turned) {
            val e = orientationEntry!!
            if (e.type == 3) t.put16(e.at + 8, 1) else t.put32(e.at + 8, 1)
        }
        for ((tag, value) in listOf(PIXEL_X to width, PIXEL_Y to height)) {
            val px = p.exif?.firstOrNull { it.tag == tag && it.count == 1L } ?: continue
            when {
                px.type == 4 -> t.put32(px.at + 8, value.toLong())
                px.type == 3 && value <= 0xFFFF -> t.put16(px.at + 8, value)
            }
        }
        // The thumbnail is stored as the sensor saw it: without the orientation it would show sideways.
        if (turned) t.put32(p.nextAt, 0)
        return block.copyOfRange(0, PREFIX) + t.bytes
    }
}

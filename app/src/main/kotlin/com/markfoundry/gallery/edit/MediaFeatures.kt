package com.markfoundry.gallery.edit

/** Parts of a photo that a plain JPEG copy cannot carry. */
data class MediaFeatures(val ultraHdr: Boolean = false, val motionPhoto: Boolean = false)

/**
 * Finds an Ultra HDR gain map and a Motion Photo video from the first and last bytes of a file, without
 * decoding it. JPEG: walks the marker segments up to the first SOS and reads the XMP packets (APP1).
 * Ultra HDR = the `hdrgm` namespace (Adobe gain map) or a GContainer item whose semantic is GainMap.
 * Motion Photo = `GCamera:MotionPhoto="1"` / `Camera:MotionPhoto`, the older `GCamera:MicroVideo="1"`, a
 * container item with semantic MotionPhoto, or Samsung's `MotionPhoto_Data` trailer near the end.
 * Other formats (HEIC): the same XMP patterns searched in the raw head bytes.
 */
object FeatureDetector {
    /** How much of the file to read from the start and from the end. */
    const val HEAD_BYTES = 256 * 1024
    const val TAIL_BYTES = 64 * 1024

    private val XMP_ID = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1)
    private val XMP_EXT_ID = "http://ns.adobe.com/xmp/extension/\u0000".toByteArray(Charsets.ISO_8859_1)
    private val SAMSUNG_TRAILER = "MotionPhoto_Data".toByteArray(Charsets.ISO_8859_1)

    private val hdr = listOf(
        Regex("""http://ns\.adobe\.com/hdr-gain-map/1\.0/"""),
        Regex("""hdrgm:Version"""),
        Regex("""Semantic\s*=\s*"GainMap""""),
    )
    private val motionOn = listOf(
        Regex("""(?:GCamera|Camera):MotionPhoto\s*=\s*"1""""),
        Regex("""<(?:GCamera|Camera):MotionPhoto>\s*1\s*<"""),
        Regex("""GCamera:MicroVideo\s*=\s*"1""""),
        Regex("""<GCamera:MicroVideo>\s*1\s*<"""),
        Regex("""Semantic\s*=\s*"MotionPhoto""""),
    )

    fun detect(head: ByteArray, tail: ByteArray = ByteArray(0)): MediaFeatures {
        val isJpeg = head.size >= 2 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte()
        val xmp = if (isJpeg) jpegXmp(head) else String(head, Charsets.ISO_8859_1)
        val ultraHdr = hdr.any { it.containsMatchIn(xmp) }
        val motion = motionOn.any { it.containsMatchIn(xmp) } || indexOf(tail, SAMSUNG_TRAILER) >= 0 ||
            (isJpeg && indexOf(head, SAMSUNG_TRAILER) >= 0)
        return MediaFeatures(ultraHdr = ultraHdr, motionPhoto = motion)
    }

    /** All XMP packets of the primary image, joined. Stops at SOS or at the first broken segment. */
    internal fun jpegXmp(bytes: ByteArray): String {
        val out = StringBuilder()
        var i = 2
        while (i + 4 <= bytes.size) {
            if (bytes[i] != 0xFF.toByte()) break
            val marker = bytes[i + 1].toInt() and 0xFF
            if (marker == 0xFF) { // fill byte
                i++
                continue
            }
            if (marker == 0xDA || marker == 0xD9) break
            if (marker == 0x01 || marker in 0xD0..0xD7) {
                i += 2
                continue
            }
            val len = ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
            if (len < 2) break
            val start = i + 4
            val end = minOf(bytes.size, i + 2 + len)
            if (marker == 0xE1) {
                val id = when {
                    startsWith(bytes, start, XMP_ID) -> XMP_ID.size
                    startsWith(bytes, start, XMP_EXT_ID) -> XMP_EXT_ID.size
                    else -> -1
                }
                if (id > 0 && start + id < end) out.append(String(bytes, start + id, end - start - id, Charsets.ISO_8859_1))
            }
            i += 2 + len
        }
        return out.toString()
    }

    private fun startsWith(b: ByteArray, at: Int, prefix: ByteArray): Boolean {
        if (at + prefix.size > b.size) return false
        for (k in prefix.indices) if (b[at + k] != prefix[k]) return false
        return true
    }

    internal fun indexOf(b: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || b.size < needle.size) return -1
        outer@ for (i in 0..b.size - needle.size) {
            for (k in needle.indices) if (b[i + k] != needle[k]) continue@outer
            return i
        }
        return -1
    }
}

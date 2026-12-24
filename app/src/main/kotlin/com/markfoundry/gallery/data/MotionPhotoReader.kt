package com.markfoundry.gallery.data

/**
 * Finds the video inside a Motion Photo (design 5.9) without Android classes, so it can be tested on bytes.
 *
 * Formats read, all JPEG with the video appended after the image:
 * - Google Motion Photo v1 (also written by recent Samsung phones): XMP `Camera:MotionPhoto="1"` and a
 *   `Container:Directory` whose `MotionPhoto` item gives the video's `Length` from the end of the file.
 * - The older Google "MicroVideo": XMP `GCamera:MicroVideo="1"` and `MicroVideoOffset` (bytes from the end).
 * - When the XMP flags a motion photo but gives no usable offset: the Samsung `MotionPhoto_Data` marker, else the
 *   first MP4 `ftyp` box after the image.
 * A photo that is not flagged is never treated as one, so a normal JPEG shows no Motion chip.
 */
object MotionPhotoReader {
    /** The video's byte range in the file and, when known, the frame that matches the still. */
    data class Embedded(val offset: Long, val length: Long, val presentationUs: Long? = null)

    /** How much of the file start to read for the XMP (it sits in the first APP1 segments). */
    const val HEAD_BYTES = 256 * 1024

    private const val XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000"
    private val SAMSUNG_MARKER = "MotionPhoto_Data".toByteArray(Charsets.US_ASCII)
    private val FTYP = "ftyp".toByteArray(Charsets.US_ASCII)

    private val flag = Regex("""\b[\w-]+:(?:MotionPhoto|MicroVideo)\s*=\s*["']1["']""")
    private val flagElement = Regex("""<[\w-]+:(?:MotionPhoto|MicroVideo)>\s*1\s*</""")
    private val microOffset = Regex("""\b[\w-]+:MicroVideoOffset\s*=\s*["'](\d+)["']""")
    private val timestamp = Regex("""\b[\w-]+:(?:MotionPhoto|MicroVideo)PresentationTimestampUs\s*=\s*["'](-?\d+)["']""")
    private val item = Regex("""<[\w-]+:Item\b([^>]*)>""")
    private val semantic = Regex("""\b[\w-]+:Semantic\s*=\s*["']([^"']*)["']""")
    private val itemLength = Regex("""\b[\w-]+:Length\s*=\s*["'](\d+)["']""")

    /** The XMP packet from the JPEG's APP1 segments, or null (not a JPEG, or no XMP before the image data). */
    fun xmp(head: ByteArray): String? {
        if (head.size < 4 || head[0] != 0xFF.toByte() || head[1] != 0xD8.toByte()) return null
        var i = 2
        while (i + 4 <= head.size) {
            if (head[i] != 0xFF.toByte()) return null
            val marker = head[i + 1].toInt() and 0xFF
            // Fill bytes, and markers without a length.
            if (marker == 0xFF) {
                i++
                continue
            }
            if (marker == 0xD8 || marker in 0xD0..0xD7 || marker == 0x01) {
                i += 2
                continue
            }
            // Start of scan or end of image: no more metadata segments.
            if (marker == 0xDA || marker == 0xD9) return null
            val length = ((head[i + 2].toInt() and 0xFF) shl 8) or (head[i + 3].toInt() and 0xFF)
            if (length < 2) return null
            val start = i + 4
            val end = (i + 2 + length).coerceAtMost(head.size)
            if (marker == 0xE1 && startsWith(head, start, XMP_HEADER)) {
                return String(head, start + XMP_HEADER.length, end - start - XMP_HEADER.length, Charsets.UTF_8)
            }
            i += 2 + length
        }
        return null
    }

    fun isFlagged(xmp: String): Boolean = flag.containsMatchIn(xmp) || flagElement.containsMatchIn(xmp)

    /** The video's place from the XMP alone, or null when it is not flagged or gives no usable length. */
    fun fromXmp(xmp: String, fileLength: Long): Embedded? {
        if (!isFlagged(xmp) || fileLength <= 0) return null
        val pts = timestamp.find(xmp)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it >= 0 }
        val length = item.findAll(xmp)
            .map { it.groupValues[1] }
            .firstOrNull { attrs -> semantic.find(attrs)?.groupValues?.get(1).equals("MotionPhoto", ignoreCase = true) }
            ?.let { itemLength.find(it)?.groupValues?.get(1)?.toLongOrNull() }
            ?: microOffset.find(xmp)?.groupValues?.get(1)?.toLongOrNull()
        if (length == null || length <= 0 || length >= fileLength) return null
        return Embedded(fileLength - length, length, pts)
    }

    /**
     * The video in a file whose head is [head] and whose size is [fileLength]. [readAt] reads up to `count` bytes at
     * `position` (null on failure); it is used to check the MP4 header and, as a fallback, to look for the video.
     */
    fun locate(head: ByteArray, fileLength: Long, readAt: (position: Long, count: Int) -> ByteArray?): Embedded? {
        val xmp = xmp(head) ?: return null
        if (!isFlagged(xmp)) return null
        fromXmp(xmp, fileLength)?.let { e -> if (isMp4At(e.offset, readAt)) return e }
        val pts = timestamp.find(xmp)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it >= 0 }
        return scan(fileLength, readAt)?.let { Embedded(it, fileLength - it, pts) }
    }

    /** An MP4 starts with an `ftyp` box: a small size, "ftyp", then a four-letter brand such as "mp42" or "isom". */
    private fun isMp4At(offset: Long, readAt: (Long, Int) -> ByteArray?): Boolean {
        if (offset < 0) return false
        val b = readAt(offset, 12) ?: return false
        if (b.size < 12 || !startsWith(b, 4, FTYP)) return false
        val size = ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
        val brand = (8 until 12).all { k -> b[k].toInt().toChar().let { it.isLetterOrDigit() || it == ' ' } }
        return size in 16..512 && brand
    }

    /** Looks through the file in chunks for the Samsung marker or an MP4 header after the image. */
    private fun scan(fileLength: Long, readAt: (Long, Int) -> ByteArray?): Long? {
        val chunk = 1 shl 20
        val overlap = 32
        var pos = 0L
        while (pos < fileLength) {
            val bytes = readAt(pos, chunk) ?: return null
            if (bytes.isEmpty()) return null
            val marker = indexOf(bytes, SAMSUNG_MARKER)
            if (marker >= 0) {
                val after = pos + marker + SAMSUNG_MARKER.size
                if (after < fileLength && isMp4At(after, readAt)) return after
            }
            // "ftyp" 4 bytes after a box size; the image itself never contains one at a box boundary we would accept.
            var from = 0
            while (true) {
                val f = indexOf(bytes, FTYP, from)
                if (f < 0) break
                val start = pos + f - 4
                if (start > 0 && isMp4At(start, readAt)) return start
                from = f + 1
            }
            if (bytes.size < chunk) return null
            pos += chunk - overlap
        }
        return null
    }

    private fun startsWith(b: ByteArray, at: Int, text: String): Boolean {
        if (at < 0 || at + text.length > b.size) return false
        for (k in text.indices) if (b[at + k] != text[k].code.toByte()) return false
        return true
    }

    private fun startsWith(b: ByteArray, at: Int, p: ByteArray): Boolean {
        if (at < 0 || at + p.size > b.size) return false
        for (k in p.indices) if (b[at + k] != p[k]) return false
        return true
    }

    internal fun indexOf(b: ByteArray, p: ByteArray, from: Int = 0): Int {
        if (p.isEmpty()) return -1
        var i = from.coerceAtLeast(0)
        while (i <= b.size - p.size) {
            if (startsWith(b, i, p)) return i
            i++
        }
        return -1
    }
}

package com.markfoundry.gallery.actions

/**
 * The EXIF block of a JPEG as HeifWriter takes it: the APP1 payload with its `Exif\0\0` prefix (a bare TIFF block is
 * accepted by HeifWriter and every tag is lost, measured on the emulator by the JPG to HEIC work). The rotate writes the
 * tags it carries into a one-pixel JPEG with ExifInterface and takes the block from there.
 */
object ExifPayload {
    private val PREFIX = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)

    /** The first Exif APP1 block of [jpeg], or null when there is none (or the file is not a JPEG). */
    fun fromJpeg(jpeg: ByteArray): ByteArray? {
        if (jpeg.size < 4 || jpeg[0] != 0xFF.toByte() || jpeg[1] != 0xD8.toByte()) return null
        var pos = 2
        while (pos + 4 <= jpeg.size) {
            if (jpeg[pos] != 0xFF.toByte()) return null
            val marker = jpeg[pos + 1].toInt() and 0xFF
            if (marker == 0xFF) {
                pos++
                continue
            }
            if (marker == 0xDA || marker == 0xD9) return null
            if (marker == 0x01 || marker in 0xD0..0xD7) {
                pos += 2
                continue
            }
            val len = ((jpeg[pos + 2].toInt() and 0xFF) shl 8) or (jpeg[pos + 3].toInt() and 0xFF)
            if (len < 2 || pos + 2 + len > jpeg.size) return null
            if (marker == 0xE1 && len - 2 >= PREFIX.size) {
                val body = jpeg.copyOfRange(pos + 4, pos + 2 + len)
                if (body.copyOfRange(0, PREFIX.size).contentEquals(PREFIX)) return body
            }
            pos += 2 + len
        }
        return null
    }
}

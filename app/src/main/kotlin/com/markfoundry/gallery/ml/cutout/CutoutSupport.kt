package com.markfoundry.gallery.ml.cutout

import com.markfoundry.gallery.domain.FormatSupport

/** Which items "Cut out subject" is offered for, and what its files are called. */
object CutoutSupport {
    /** Still photo formats the phone decodes into a bitmap. GIF, vectors, icons, RAW files and videos are left out. */
    private val formats = setOf(
        FormatSupport.JPEG, FormatSupport.PNG, FormatSupport.WEBP, FormatSupport.HEIC, FormatSupport.HEIF, FormatSupport.AVIF, FormatSupport.BMP,
    )

    fun canCutOut(mime: String?, name: String?, isVideo: Boolean, inTrash: Boolean, sdk: Int): Boolean {
        if (isVideo || inTrash) return false
        val format = FormatSupport.of(mime, name) ?: return false
        return format in formats && FormatSupport.canDecode(mime, name, sdk)
    }

    /** "IMG_001.jpg" becomes "IMG_001_cutout.png" (or "_sticker"): a new file next to nothing the original is called. */
    fun savedName(original: String, sticker: Boolean): String {
        val suffix = if (sticker) "sticker" else "cutout"
        val base = original.substringBeforeLast('.', original).replace(PATH_CHARS, "_")
        return if (base.isEmpty()) "$suffix.png" else "${base}_$suffix.png"
    }

    private val PATH_CHARS = Regex("""[/\\\u0000]""")
}

package com.markfoundry.gallery.actions

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.FormatSniffer
import com.markfoundry.gallery.domain.FormatSupport
import com.markfoundry.gallery.edit.DecodeBudget
import com.markfoundry.gallery.edit.ReplaceRules

/** What the rotate does with a file, by its format (docs/ROTATE.md). The rule: the format and the size class stay. */
sealed interface RotateStrategy {
    /** A JPEG: the EXIF orientation changes in place ([RotateEngine]), else a lossless copy. */
    data object Jpeg : RotateStrategy

    /** A HEIC or HEIF still: the container's `irot` changes ([HeifRotate]), else a HEIC re-encode near the old size. */
    data object Heif : RotateStrategy

    /** A PNG: decoded, turned and written as a PNG copy (lossless, transparency kept). */
    data object Png : RotateStrategy

    /** A WebP still: decoded, turned and written as a WebP copy in the same mode. */
    data class Webp(val lossless: Boolean) : RotateStrategy

    /** Rotating is not offered; [reason] is the one line the screen shows. */
    data class Blocked(val reason: String) : RotateStrategy

    /**
     * The phone cannot write [format] again: the only way is a JPEG copy, which is never made unless the user asks
     * for it by name. [why] is the one line that says why.
     */
    data class JpegOnRequest(val format: String, val why: String) : RotateStrategy
}

object RotateRules {
    /** A re-encoded copy may be at most this many times the bytes of the file it came from. */
    const val MAX_SIZE_RATIO = 1.3

    fun withinCap(bytes: Long, source: Long): Boolean = source > 0 && bytes <= source * MAX_SIZE_RATIO

    /**
     * The decode sample size for the JPEG copy the user asked for: the long edge at most [maxEdge], and the decoded
     * picture plus the turned one (two pixel buffers) within [budget] pixels. Unlike PNG, WebP and HEIC, which are never
     * down-sampled and so get no copy when the photo is too big, a JPEG copy is allowed to be smaller than its source:
     * it is the way on that was offered by name.
     */
    fun jpegSampleSize(width: Int, height: Int, budget: Long, maxEdge: Int = 8192): Int {
        if (width <= 0 || height <= 0) return 1
        val long = maxOf(width, height)
        var sample = if (long > maxEdge) (long + maxEdge - 1) / maxEdge else 1
        while (sample < 256 && 2L * (width / sample) * (height / sample) > budget) sample++
        return sample
    }

    /** How the encoder's decode goes ([decodePlan]): [Sample] by a sample size (1 is whole), or [Refuse] with the reason. */
    sealed interface DecodePlan {
        data class Sample(val size: Int) : DecodePlan

        data class Refuse(val why: String) : DecodePlan
    }

    /**
     * The decode of a [width] x [height] photo for an encoder of [format] on a phone with a decode [budget] (pixels) and
     * room for [heapPixels] pixels of HeifWriter frames. PNG, WebP and HEIC are never down-sampled: the decoded picture
     * and the turned one are alive together, so a photo above half the budget is refused (the screen then offers the JPEG
     * copy). The JPEG copy was asked for by name and is decoded down-sampled to fit ([jpegSampleSize]). A HEIC encode also
     * needs even sides and a frame that fits the heap.
     */
    fun decodePlan(format: ReencodeFormat, width: Int, height: Int, budget: Long, heapPixels: Long = Long.MAX_VALUE): DecodePlan {
        if (format == ReencodeFormat.JPEG) return DecodePlan.Sample(jpegSampleSize(width, height, budget))
        if (!DecodeBudget.allows(width, height, budget / 2)) return DecodePlan.Refuse("$width x $height does not fit the decode budget of $budget")
        if (format == ReencodeFormat.HEIC) {
            if (width.toLong() * height > minOf(heapPixels, budget)) return DecodePlan.Refuse("$width x $height does not fit a HEIC encode")
            if (width % 2 != 0 || height % 2 != 0) return DecodePlan.Refuse("$width x $height is odd")
        }
        return DecodePlan.Sample(1)
    }

    /**
     * The strategy for a file whose first bytes are [head] and whose library type is [mime]. The header decides (a HEIC
     * named .jpg is a HEIC); the type only when the header says nothing.
     */
    fun strategy(head: ByteArray, mime: String): RotateStrategy {
        val sniffed = FormatSniffer.sniff(head)
        val format = sniffed.format ?: FormatSupport.byMime(mime) ?: return Blocked.unknown()
        val animated = sniffed.animated == true
        return when (format.name) {
            "JPEG" -> RotateStrategy.Jpeg
            "PNG" -> if (animated) Blocked.animated("PNG") else RotateStrategy.Png
            "WebP" -> if (animated) Blocked.animated("WebP") else RotateStrategy.Webp(ReplaceRules.isLosslessWebp(head))
            "GIF" -> RotateStrategy.Blocked("GIFs can't be rotated here: only the first frame would be kept.")
            // A sequence is told by its moov box, which the HEIF reader sees; the brands alone do not decide.
            "HEIC", "HEIF" -> RotateStrategy.Heif
            "AVIF" -> if (animated) {
                Blocked.animated("AVIF")
            } else {
                RotateStrategy.JpegOnRequest("AVIF", "${AppInfo.NAME} can't write AVIF files on this phone, so it can't turn this one and keep it an AVIF.")
            }
            else -> when {
                format.raw -> RotateStrategy.Blocked("${AppInfo.NAME} can't rotate camera RAW files.")
                format.kind.name == "IMAGE" && format.decodeSince != null ->
                    RotateStrategy.JpegOnRequest(format.name, "${AppInfo.NAME} can't write ${format.name} files, so it can't turn this one and keep it a ${format.name}.")
                else -> RotateStrategy.Blocked("${AppInfo.NAME} can't rotate ${format.name} files.")
            }
        }
    }

    /**
     * The extension and type of a rotated copy of the HEIF file [name]: a .heif or .hif original gives a .heif / .hif copy
     * (image/heif), a .heic one a .heic copy (image/heic); a HEIF named anything else is saved as .heic. The type follows
     * the extension that was chosen, whatever the library listed: a pair that disagrees makes
     * MediaStore append the type's own extension (`x_rotated.heif.heic`).
     */
    fun heifCopyKind(name: String): Pair<String, String> {
        val ext = name.substringAfterLast('.', "").lowercase().takeIf { it in HEIF_EXTENSIONS } ?: "heic"
        return ext to if (ext == "heic") "image/heic" else "image/heif"
    }

    /**
     * The date Photos must keep for [item] after a rotate that ended [result]: a turn in place changes the file's last
     * change, which dates a photo that has no other date, and it would jump to "today" ([ReplaceRules.keepDate], as the
     * editor's Replace does). Null for a copy (a new photo with its own date) and for anything that wrote nothing.
     */
    fun dateToKeep(result: WriteResult, item: MediaItem): Long? = if (result == WriteResult.DONE) ReplaceRules.keepDate(item) else null

    private val HEIF_EXTENSIONS = setOf("heic", "heif", "hif")

    fun extensionOf(strategy: RotateStrategy): String = when (strategy) {
        RotateStrategy.Heif -> "heic"
        RotateStrategy.Png -> "png"
        is RotateStrategy.Webp -> "webp"
        else -> "jpg"
    }

    fun mimeOf(strategy: RotateStrategy): String = when (strategy) {
        RotateStrategy.Heif -> "image/heic"
        RotateStrategy.Png -> "image/png"
        is RotateStrategy.Webp -> "image/webp"
        else -> "image/jpeg"
    }

    /** The format's plain name as the screen says it ("HEIC", "PNG", "WebP", "JPEG"). */
    fun nameOf(strategy: RotateStrategy): String = when (strategy) {
        RotateStrategy.Heif -> "HEIC"
        RotateStrategy.Png -> "PNG"
        is RotateStrategy.Webp -> "WebP"
        else -> "JPEG"
    }

    private object Blocked {
        fun animated(name: String) = RotateStrategy.Blocked("Animated $name photos can't be rotated here: only the first frame would be kept.")

        fun unknown() = RotateStrategy.Blocked("${AppInfo.NAME} can't rotate this kind of file.")
    }
}

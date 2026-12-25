package com.markfoundry.gallery.convert

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.edit.ExifCarry
import com.markfoundry.gallery.edit.ReplaceBlock
import com.markfoundry.gallery.settings.SaveEditMode
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/** The three sizes of "Compress...". The qualities are guesses of what looks right until the owner's phone says otherwise. */
enum class CompressPreset(val label: String, val quality: Int) { MEDIUM("Medium", 80), SMALL("Small", 65), TINY("Tiny", 50) }

/** An optional smaller picture size, by its long side. */
enum class ResizeTo(val label: String, val longSide: Int?) {
    KEEP("Keep size", null), PX2048("2048 px", 2048), PX1600("1600 px", 1600), PX1080("1080 px", 1080),
}

/** How a file can get smaller: by quality (JPEG, lossy WebP), or only by its pixel size (PNG, lossless WebP). */
enum class CompressKind { JPEG, WEBP_LOSSY, RESIZE_ONLY }

enum class CompressSave { COPY, REPLACE }

/** Pure choices of "Compress..." (owner request 12-25); the encoding itself is [SingleCompressor]. */
object CompressPlan {
    const val HDR_DROPPED = "The extra HDR brightness is dropped from the smaller file."
    const val MOTION_DROPPED = "The moving part is dropped: only the still picture is kept."
    const val SAMSUNG_DROPPED = "Samsung Gallery's edit history and camera data are not in the smaller file."
    const val ANIMATED_STAYS = "Animated pictures can't be compressed here: only the first frame would be kept."

    data class Dims(val width: Int, val height: Int)

    /** The size of [width] x [height] under [to]: the long side becomes the choice, the shape stays, nothing is enlarged. */
    fun target(width: Int, height: Int, to: ResizeTo): Dims {
        val side = to.longSide ?: return Dims(width, height)
        val long = max(width, height)
        if (long <= side) return Dims(width, height)
        val scale = side.toDouble() / long
        return if (width >= height) Dims(side, (height * scale).roundToInt().coerceAtLeast(1)) else Dims((width * scale).roundToInt().coerceAtLeast(1), side)
    }

    /** "Keep size" and every choice that really makes the picture smaller. */
    fun resizeChoices(width: Int, height: Int): List<ResizeTo> {
        val long = max(width, height)
        return ResizeTo.entries.filter { it == ResizeTo.KEEP || (it.longSide ?: Int.MAX_VALUE) < long }
    }

    /** How [mime] gets smaller, or null when it is not offered Compress (HEIC, AVIF, GIF, videos and the rest). */
    fun kind(mime: String, lossless: Boolean): CompressKind? = when (mime.lowercase(Locale.ROOT)) {
        "image/jpeg", "image/jpg" -> CompressKind.JPEG
        "image/webp" -> if (lossless) CompressKind.RESIZE_ONLY else CompressKind.WEBP_LOSSY
        "image/png" -> CompressKind.RESIZE_ONLY
        else -> null
    }

    /** Whether [mime] is a type Compress works on at all (a photo of another type in a selection stays as it is). */
    fun offered(mime: String): Boolean = kind(mime, lossless = false) != null

    fun hasQuality(kind: CompressKind): Boolean = kind != CompressKind.RESIZE_ONLY

    fun quality(kind: CompressKind, preset: CompressPreset): Int? = if (hasQuality(kind)) preset.quality else null

    /** A file with no quality and no smaller size to go to has nothing to give. */
    fun canShrink(kind: CompressKind, width: Int, height: Int): Boolean = hasQuality(kind) || resizeChoices(width, height).size > 1

    /** What a smaller file loses from the original, for the photo's own tap to accept. */
    fun warnings(ultraHdr: Boolean, motion: Boolean): List<String> = listOfNotNull(HDR_DROPPED.takeIf { ultraHdr }, MOTION_DROPPED.takeIf { motion })

    /** What a smaller copy loses that is only worth saying (a copy goes on without a tick; a replace is blocked, see [SingleCompressor.replaceBlock]). */
    fun notes(samsungData: Boolean): List<String> = listOfNotNull(SAMSUNG_DROPPED.takeIf { samsungData })

    /** Samsung trailer blocks a smaller file cannot carry: edit history, camera data this app cannot read, a portrait's blur data. */
    fun losesSamsungData(kind: SamsungTrailer.Kind?): Boolean =
        kind == SamsungTrailer.Kind.EDIT_HISTORY || kind == SamsungTrailer.Kind.OTHER || kind == SamsungTrailer.Kind.PORTRAIT

    /** The copy's line under "Save a copy": the date goes into the file, the location only when it is read, and not when the owner removes it. */
    fun copyLine(name: String, stripLocation: Boolean, canReadLocation: Boolean): String = "$name next to the original. " + when {
        stripLocation -> "The date is kept and the location is removed."
        !canReadLocation -> "The date is kept. The location is not: ${AppInfo.NAME} is not allowed to read photo locations."
        else -> "Date and location are kept."
    }

    /** The line under "Replace the original". */
    fun replaceLine(stripLocation: Boolean): String = "Undo works for an hour." + if (stripLocation) " The location is removed." else ""

    /**
     * The EXIF a smaller file carries: what the original had, without the location when the owner removes it (for a replaced original
     * too: the switch is honoured whatever is saved) and, for a copy, the original's date so it sorts beside it (a replaced original keeps what it had).
     */
    fun exifTags(source: Map<String, String>, stripLocation: Boolean, forReplace: Boolean, fileDateMs: Long, zone: java.time.ZoneId, width: Int, height: Int, cameraDateMs: Long): Map<String, String> =
        ExifCarry.plan(source, stripLocation, if (forReplace) 0L else fileDateMs, zone, width, height, cameraDateMs)

    /** Photos may keep a location it can read, and one it is told to remove does not need to be read. */
    fun locationReadable(canReadLocation: Boolean, stripLocation: Boolean): Boolean = canReadLocation || stripLocation

    /** A WebP with more than one frame: the VP8X animation flag, or an ANIM chunk, in the first bytes of the file. */
    fun isAnimatedWebp(head: ByteArray): Boolean {
        if (head.size < 16 || String(head, 0, 4, Charsets.ISO_8859_1) != "RIFF" || String(head, 8, 4, Charsets.ISO_8859_1) != "WEBP") return false
        var pos = 12
        while (pos + 8 <= head.size) {
            val type = String(head, pos, 4, Charsets.ISO_8859_1)
            val len = le32(head, pos + 4)
            if (type == "ANIM" || type == "ANMF") return true
            if (type == "VP8X" && pos + 9 <= head.size && (head[pos + 8].toInt() and ANIMATION_FLAG) != 0) return true
            if (type == "VP8 " || type == "VP8L") return false
            if (len < 0) return false
            pos += 8 + len + (len and 1)
        }
        return false
    }

    /** An APNG: an acTL chunk before the first IDAT. */
    fun isAnimatedPng(head: ByteArray): Boolean {
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        if (head.size < 16 || !head.copyOfRange(0, 8).contentEquals(sig)) return false
        var pos = 8
        while (pos + 8 <= head.size) {
            val len = be32(head, pos)
            when (String(head, pos + 4, 4, Charsets.ISO_8859_1)) {
                "acTL" -> return true
                "IDAT" -> return false
            }
            if (len < 0) return false
            pos += 12 + len
        }
        return false
    }

    private const val ANIMATION_FLAG = 0x02

    private fun le32(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)

    private fun be32(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)

    /** How the result is saved: what to start on, whether replacing is offered, and why not. */
    data class SaveChoice(val start: CompressSave, val replaceAllowed: Boolean, val replaceReason: String?)

    /** The editor's "When saving an edit" setting decides: Copy never offers replacing; Ask starts on a copy; Replace starts on replacing when the photo allows it. */
    fun saveChoice(mode: SaveEditMode, block: ReplaceBlock?): SaveChoice = when {
        mode == SaveEditMode.COPY -> SaveChoice(CompressSave.COPY, replaceAllowed = false, replaceReason = null)
        block != null -> SaveChoice(CompressSave.COPY, replaceAllowed = false, replaceReason = block.text)
        mode == SaveEditMode.REPLACE -> SaveChoice(CompressSave.REPLACE, replaceAllowed = true, replaceReason = null)
        else -> SaveChoice(CompressSave.COPY, replaceAllowed = true, replaceReason = null)
    }
}

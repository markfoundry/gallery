package com.markfoundry.gallery.edit

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import java.util.Locale

/** Why "Replace original" is not offered for a photo; [text] is the one line the save choice shows under it. */
enum class ReplaceBlock(val text: String) {
    HEIC("HEIC photos are saved as a copy. ${AppInfo.NAME} cannot write HEIC files."),
    AVIF("AVIF photos are saved as a copy. ${AppInfo.NAME} cannot write AVIF files."),
    GIF("GIFs are saved as a copy. Only the first frame would be kept."),
    OTHER_FORMAT("Photos in this format are saved as a copy. ${AppInfo.NAME} cannot write it back."),
    MOTION_PHOTO("Motion Photos are saved as a copy. Replacing would lose the moving part."),
    ULTRA_HDR("Ultra HDR photos are saved as a copy. Replacing would lose the HDR."),
    TRANSPARENCY("Photos with see-through areas are saved as a copy. They would turn white."),
    LOCATION_HIDDEN("To replace, allow ${AppInfo.NAME} to read photo locations. Without it the location would be lost."),
}

/** The encoding a replaced original is written in: always its own format, so its name and type stay true. */
enum class ReplaceFormat { JPEG, PNG, WEBP_LOSSY, WEBP_LOSSLESS }

/**
 * Pure decisions for "Replace original" (owner request 12-25). The edited pixels are written over the original only
 * when the file can carry them faithfully in its own format: JPEG (the editor's own encoder, EXIF carried), PNG and
 * WebP (encoded whole, lossless WebP stays lossless). HEIC and AVIF (no encoder here), GIF (one frame), Motion Photos
 * and Ultra HDR (the video or the gain map would go), see-through PNG and WebP (the editor works on white) and any
 * photo whose location the app may not read (its bytes come without the GPS) are saved as a copy.
 */
object ReplaceRules {
    /** JPEG quality for a replaced original: higher than a copy's, so a replace costs as little detail as it can. */
    const val QUALITY = 95

    fun format(mime: String, head: ByteArray = ByteArray(0)): ReplaceFormat? = when (mime.lowercase(Locale.ROOT)) {
        "image/jpeg", "image/jpg" -> ReplaceFormat.JPEG
        "image/png" -> ReplaceFormat.PNG
        "image/webp" -> if (isLosslessWebp(head)) ReplaceFormat.WEBP_LOSSLESS else ReplaceFormat.WEBP_LOSSY
        else -> null
    }

    /** What keeps [mime] from being replaced, or null when it can be. */
    fun block(mime: String, features: MediaFeatures, hasAlpha: Boolean, canReadLocation: Boolean): ReplaceBlock? {
        val m = mime.lowercase(Locale.ROOT)
        return when {
            m == "image/heic" || m == "image/heif" -> ReplaceBlock.HEIC
            m == "image/avif" -> ReplaceBlock.AVIF
            m == "image/gif" -> ReplaceBlock.GIF
            format(m) == null -> ReplaceBlock.OTHER_FORMAT
            features.motionPhoto -> ReplaceBlock.MOTION_PHOTO
            features.ultraHdr -> ReplaceBlock.ULTRA_HDR
            hasAlpha -> ReplaceBlock.TRANSPARENCY
            !canReadLocation -> ReplaceBlock.LOCATION_HIDDEN
            else -> null
        }
    }

    /** A WebP whose picture is a VP8L chunk (lossless), from the first bytes of the file. */
    fun isLosslessWebp(head: ByteArray): Boolean {
        if (head.size < 16 || String(head, 0, 4, Charsets.ISO_8859_1) != "RIFF" || String(head, 8, 4, Charsets.ISO_8859_1) != "WEBP") return false
        var pos = 12
        while (pos + 8 <= head.size) {
            val type = String(head, pos, 4, Charsets.ISO_8859_1)
            if (type == "VP8L") return true
            if (type == "VP8 ") return false
            val len = (head[pos + 4].toInt() and 0xFF) or ((head[pos + 5].toInt() and 0xFF) shl 8) or
                ((head[pos + 6].toInt() and 0xFF) shl 16) or ((head[pos + 7].toInt() and 0xFF) shl 24)
            if (len < 0) return false
            pos += 8 + len + (len and 1)
        }
        return false
    }

    /**
     * The date to keep in Photos for a replaced photo whose date came only from the file's last change: writing it
     * makes that "today", and the photo would jump to the top of the timeline. Null for every other date (the camera's,
     * the file name's, one the user set, the day it was added: a replace changes none of them).
     */
    fun keepDate(item: MediaItem): Long? = item.takenMs.takeIf { item.dateSource == DateSource.MODIFIED && it > 0 }
}

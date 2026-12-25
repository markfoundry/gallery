package com.markfoundry.gallery.convert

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

    fun hasQuality(kind: CompressKind): Boolean = kind != CompressKind.RESIZE_ONLY

    fun quality(kind: CompressKind, preset: CompressPreset): Int? = if (hasQuality(kind)) preset.quality else null

    /** A file with no quality and no smaller size to go to has nothing to give. */
    fun canShrink(kind: CompressKind, width: Int, height: Int): Boolean = hasQuality(kind) || resizeChoices(width, height).size > 1

    /** What a smaller file loses from the original, for the photo's own tap to accept. */
    fun warnings(ultraHdr: Boolean, motion: Boolean): List<String> = listOfNotNull(HDR_DROPPED.takeIf { ultraHdr }, MOTION_DROPPED.takeIf { motion })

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

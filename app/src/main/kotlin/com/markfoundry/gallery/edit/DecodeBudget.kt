package com.markfoundry.gallery.edit

/** The photo is bigger than this phone can decode whole (see [DecodeBudget]). Thrown before any pixel is allocated. */
class ImageTooLargeException(val width: Int, val height: Int, val budget: Long) :
    Exception("EditSource: $width x $height is above the whole-decode budget of $budget pixels")

/**
 * How many pixels the editor may decode in one piece. JPEG, PNG and WebP are read band by band and have no limit;
 * HEIC, AVIF, GIF (and any file the band decoder refuses) are decoded whole, 4 bytes a pixel, once for the export.
 * The budget is a sixty-fourth of the phone's memory in pixels (a sixteenth in bytes), between 16 and 64 MP: a
 * 50 MP HEIC (200 MB) fits on a phone with 4 GB or more, a 200 MP one is refused with a message instead of
 * crashing. An [OutOfMemoryError] below the budget is still caught and reported the same way.
 */
object DecodeBudget {
    const val MIN_PIXELS = 16_000_000L
    const val MAX_PIXELS = 64_000_000L

    /** For tests and when the memory size is unknown. */
    const val DEFAULT_PIXELS = 48_000_000L

    private val banded = setOf("image/jpeg", "image/jpg", "image/png", "image/webp")

    /** True when [mime] is decoded whole (no band decoder). */
    fun decodedWhole(mime: String): Boolean = mime.lowercase() !in banded

    fun forTotalMemory(totalBytes: Long): Long =
        if (totalBytes <= 0) DEFAULT_PIXELS else (totalBytes / 64).coerceIn(MIN_PIXELS, MAX_PIXELS)

    fun allows(width: Int, height: Int, budget: Long): Boolean =
        width <= 0 || height <= 0 || width.toLong() * height <= budget

    /** Refuses a whole decode above [budget]. Unknown sizes (0) pass: the decoder's header check catches them. */
    fun check(width: Int, height: Int, budget: Long) {
        if (!allows(width, height, budget)) throw ImageTooLargeException(width, height, budget)
    }

    /** Before decoding: the library's size for a file that is decoded whole. */
    fun checkBefore(mime: String, width: Int, height: Int, budget: Long) {
        if (decodedWhole(mime)) check(width, height, budget)
    }
}

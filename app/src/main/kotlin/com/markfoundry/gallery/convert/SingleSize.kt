package com.markfoundry.gallery.convert

import com.markfoundry.gallery.domain.MediaFormat
import kotlin.math.roundToInt

/** The sizes a single conversion or compression shows and the rules that keep it from making a file bigger. */
object SingleSize {
    const val NOT_SMALLER_CONVERT = "This photo would not get smaller, so it stays a JPG."
    const val NOT_SMALLER_COMPRESS = "This photo would not get smaller, so nothing was saved."

    /** Room to leave free besides the new file itself (a single photo needs far less than the bulk run's margin). */
    const val FREE_MARGIN = 50_000_000L

    sealed interface Verdict {
        data class Smaller(val before: Long, val after: Long) : Verdict {
            val saved: Long get() = before - after
            val percent: Int get() = if (before <= 0) 0 else (saved * 100.0 / before).roundToInt()
        }

        data class NotSmaller(val before: Long, val after: Long) : Verdict
    }

    /** "about 3.1 MB to 1.4 MB". */
    fun estimate(before: Long, after: Long): String = "about ${MediaFormat.fileSize(before)} to ${MediaFormat.fileSize(after)}"

    /** A HEIC replaces a JPG's role only when it is at least 10 % smaller (the bulk tool's rule, [QualityLadder.MAX_RATIO]). */
    fun convertVerdict(jpgBytes: Long, heicBytes: Long): Verdict =
        if (heicBytes <= jpgBytes * QualityLadder.MAX_RATIO) Verdict.Smaller(jpgBytes, heicBytes) else Verdict.NotSmaller(jpgBytes, heicBytes)

    /** A compressed file is saved only when it is smaller than the original, by any amount. */
    fun compressVerdict(originalBytes: Long, resultBytes: Long): Verdict =
        if (resultBytes < originalBytes) Verdict.Smaller(originalBytes, resultBytes) else Verdict.NotSmaller(originalBytes, resultBytes)

    /** "3.1 MB to 1.4 MB, saved as IMG_1.heic". */
    fun result(before: Long, after: Long, savedAs: String?): String =
        "${MediaFormat.fileSize(before)} to ${MediaFormat.fileSize(after)}" + (savedAs?.let { ", saved as $it" } ?: "")

    /** "5 photos, 12.4 MB to 5.0 MB". */
    fun total(count: Int, before: Long, after: Long): String =
        "$count ${if (count == 1) "photo" else "photos"}, ${MediaFormat.fileSize(before)} to ${MediaFormat.fileSize(after)}"

    fun hasRoom(freeBytes: Long, needBytes: Long): Boolean = freeBytes >= needBytes + FREE_MARGIN

    const val NO_ROOM = "Not enough free space for the new file. Free some space and try again."

    /**
     * The free bytes [ConvertRun] is told about: it keeps [runMargin] (the bulk tool's 500 MB, [SpaceEstimate.FREE_MARGIN]) free
     * besides each photo, which a single photo does not need. Telling it the free space plus the difference makes its check the
     * same as [hasRoom], so the sheet and the run agree.
     */
    fun runFree(freeBytes: Long, runMargin: Long = SpaceEstimate.FREE_MARGIN): Long = freeBytes + runMargin - FREE_MARGIN
}

package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.ocr.OcrLine
import com.markfoundry.gallery.ml.ocr.Quad

/** What a tap on the Live Text overlay means, and what the actions copy. Pure, so it runs on the JVM. */
internal object LiveTextPick {
    /** Photos of the library only: not video, not the trash, and not a file another app handed over (it has no MediaStore row to decode). */
    fun readable(item: MediaItem): Boolean = !item.isVideo && item.expiresSec <= 0 && item.source == null && !item.untyped

    /**
     * The line a tap at (x, y) is for, or null. [quads] and the point are in the same unit (the overlay's pixels). A tap
     * inside a line is that line; a tap within [slop] of one is the nearest. Of overlapping boxes the one centred nearer
     * the tap wins. Small print would otherwise need a fingertip finer than the finger.
     */
    fun hit(quads: List<Quad>, x: Float, y: Float, slop: Float): Int? {
        var best: Int? = null
        var bestGap = Float.MAX_VALUE
        var bestCentre = Float.MAX_VALUE
        for (i in quads.indices) {
            val q = quads[i]
            val gap = q.distanceTo(x, y)
            if (gap > slop) continue
            val c = q.centre
            val centre = kotlin.math.hypot(c.x - x, c.y - y)
            if (gap < bestGap || (gap == bestGap && centre < bestCentre)) {
                best = i
                bestGap = gap
                bestCentre = centre
            }
        }
        return best
    }

    fun toggle(selected: Set<Int>, index: Int): Set<Int> = if (index in selected) selected - index else selected + index

    /** The selected lines, one to a row, in reading order whatever order they were picked in. */
    fun text(lines: List<OcrLine>, selected: Set<Int>): String =
        lines.filterIndexed { i, _ -> i in selected }.joinToString("\n") { it.text }

    fun allText(lines: List<OcrLine>): String = lines.joinToString("\n") { it.text }

    /** Share text: what is selected, or the whole photo's text when nothing is. */
    fun shareText(lines: List<OcrLine>, selected: Set<Int>): String = text(lines, selected).ifEmpty { allText(lines) }

    fun hint(selected: Int): String = when (selected) {
        0 -> "Tap a line"
        else -> "$selected selected"
    }
}

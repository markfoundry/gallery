package com.markfoundry.gallery.domain

import com.markfoundry.gallery.settings.Granularity

/** A pinch in progress: the column count to lay out and the visual scale left over on top of it. */
data class PinchStep(val columns: Int, val scale: Float)

/**
 * The pinch ladder of design 5.5 and 7.4. Upright phones step through 2, 3, 4, 5, 6, 8 columns; landscape and wide
 * windows through 4, 5, 7, 8, 10, 12. While the fingers move the grid layer scales 1:1 between [MIN_SCALE] and
 * [MAX_SCALE]; passing either bound commits the next step, and the leftover scale is corrected by the column ratio so
 * the tiles keep their size on screen. Pure Kotlin, so the stepping is unit tested.
 */
object ZoomLadder {
    val PORTRAIT: List<Int> = listOf(2, 3, 4, 5, 6, 8)
    val LANDSCAPE: List<Int> = listOf(4, 5, 7, 8, 10, 12)
    const val MAX_SCALE = 1.25f
    const val MIN_SCALE = 0.80f

    fun of(landscape: Boolean): List<Int> = if (landscape) LANDSCAPE else PORTRAIT

    /** The step with fewer (bigger) tiles than [columns], or null at that end. A count between steps moves to its neighbour. */
    fun fewer(ladder: List<Int>, columns: Int): Int? = ladder.lastOrNull { it < columns }

    /** The step with more (smaller) tiles than [columns], or null at that end. */
    fun more(ladder: List<Int>, columns: Int): Int? = ladder.firstOrNull { it > columns }

    /**
     * Applies a cumulative pinch [scale] (above 1 = fingers apart = bigger tiles) to [columns]. Each bound crossed
     * commits one step and multiplies the scale by new / old columns (4 columns at 1.25 become 3 at 0.94), so a fast
     * pinch can cross several steps in one event. At the ends of the ladder the scale stops at the bound.
     */
    fun pinch(ladder: List<Int>, columns: Int, scale: Float): PinchStep {
        var c = columns
        var s = scale
        repeat(ladder.size * 2) {
            val next = when {
                s >= MAX_SCALE -> fewer(ladder, c)
                s <= MIN_SCALE -> more(ladder, c)
                else -> null
            } ?: return PinchStep(c, s.coerceIn(MIN_SCALE, MAX_SCALE))
            s = s * next / c
            c = next
        }
        return PinchStep(c, s.coerceIn(MIN_SCALE, MAX_SCALE))
    }

    /** One step in or out without a gesture (the "Zoom in" / "Zoom out" accessibility actions); null at the end. */
    fun step(ladder: List<Int>, columns: Int, zoomIn: Boolean): Int? = if (zoomIn) fewer(ladder, columns) else more(ladder, columns)

    /**
     * Headers coarsen as the grid zooms out (`autoGroupingOnZoom`, design 5.5): the fifth step of the ladder (6 columns
     * upright) reads by month, the sixth (8) by year. Never finer than what the user [chosen]; never written back.
     */
    fun grouping(chosen: Granularity, columns: Int, ladder: List<Int>, auto: Boolean): Granularity {
        if (!auto) return chosen
        val zoom = when {
            columns >= ladder[5] -> Granularity.YEAR
            columns >= ladder[4] -> Granularity.MONTH
            else -> Granularity.DAY
        }
        return if (zoom.ordinal > chosen.ordinal) zoom else chosen
    }
}

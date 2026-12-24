package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.settings.AppSettings
import kotlin.math.max
import kotlin.math.min

/** A pinch in progress: the column count to lay out and the visual scale left over on top of it. */
data class PinchStep(val columns: Int, val scale: Float)

/** Small pure helpers behind the grid's gestures. No Compose here, so they are unit tested on the JVM. */
object GridMath {
    /**
     * Applies a cumulative pinch [scale] (above 1 = fingers apart = bigger tiles) to [columns].
     * Tiles keep their on-screen size across a change: 4 columns at 1.2x become 3 columns at 0.9x.
     * [hysteresis] keeps a finger resting on a boundary from flipping back and forth.
     * At the limits the scale only gives a little, like a rubber band.
     */
    fun pinch(
        columns: Int,
        scale: Float,
        min: Int = AppSettings.MIN_COLUMNS,
        max: Int = AppSettings.MAX_COLUMNS,
        hysteresis: Float = 0.15f,
    ): PinchStep {
        var c = columns.coerceIn(min, max)
        var s = scale.coerceIn(0.5f, 2f)
        while (true) {
            val wanted = c / s
            if (wanted < c - 0.5f - hysteresis && c > min) {
                s = s * (c - 1) / c
                c--
            } else if (wanted > c + 0.5f + hysteresis && c < max) {
                s = s * (c + 1) / c
                c++
            } else {
                break
            }
        }
        if (c == min) s = min(s, 1.12f)
        if (c == max) s = max(s, 0.9f)
        return PinchStep(c, s.coerceIn(0.75f, 1.35f))
    }

    /** Thumbnail request sizes. Few buckets, so changing columns reuses already-decoded thumbnails. */
    val THUMB_BUCKETS = intArrayOf(192, 320, 512, 768, 1024)

    /** The smallest bucket that is at least 85% of [tilePx] (a slight upscale is invisible, a reload is not). */
    fun thumbBucket(tilePx: Int): Int {
        val need = tilePx * 0.85f
        for (b in THUMB_BUCKETS) if (b >= need) return b
        return THUMB_BUCKETS.last()
    }

    /**
     * Auto-scroll speed while drag-selecting, in pixels per frame: negative near the top edge,
     * positive near the bottom, growing quadratically to [maxSpeed] at the edge itself.
     */
    fun autoScrollSpeed(y: Float, top: Float, bottom: Float, edge: Float, maxSpeed: Float): Float {
        if (edge <= 0f || bottom <= top) return 0f
        val zone = min(edge, (bottom - top) / 3f)
        return when {
            y < top + zone -> {
                val t = ((top + zone - y) / zone).coerceIn(0f, 1f)
                -maxSpeed * t * t
            }
            y > bottom - zone -> {
                val t = ((y - (bottom - zone)) / zone).coerceIn(0f, 1f)
                maxSpeed * t * t
            }
            else -> 0f
        }
    }

    /**
     * Drag-select: the items from [anchor] to [current] (either direction) are added to, or removed from,
     * the selection as it was when the drag started ([base]). Recomputing from [base] each time means
     * dragging back un-does the part of the range the finger left.
     */
    fun selectRange(base: Set<Long>, idAt: (Int) -> Long, anchor: Int, current: Int, select: Boolean): Set<Long> {
        val lo = min(anchor, current)
        val hi = max(anchor, current)
        val out = HashSet<Long>(base.size + (hi - lo + 1))
        out.addAll(base)
        for (i in lo..hi) {
            if (select) out.add(idAt(i)) else out.remove(idAt(i))
        }
        return out
    }
}

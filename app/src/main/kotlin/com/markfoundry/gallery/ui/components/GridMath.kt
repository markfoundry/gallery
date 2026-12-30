package com.markfoundry.gallery.ui.components

import kotlin.math.max
import kotlin.math.min

/** Small pure helpers behind the grid's gestures. No Compose here, so they are unit tested on the JVM. */
object GridMath {
    /** Thumbnail request sizes. Few buckets, so changing columns reuses already-decoded thumbnails. */
    val THUMB_BUCKETS = intArrayOf(192, 320, 512, 768, 1024)

    /** The smallest bucket that is at least 85% of [tilePx] (a slight upscale is invisible, a reload is not). */
    fun thumbBucket(tilePx: Int): Int {
        val need = tilePx * 0.85f
        for (b in THUMB_BUCKETS) if (b >= need) return b
        return THUMB_BUCKETS.last()
    }

    /**
     * Auto-scroll speed while drag-selecting (design 7.5), in pixels per second: negative within [zone] of the
     * [top] edge, positive within [zone] of the [bottom] edge, rising linearly from 0 at the zone's inner edge to
     * [maxSpeed] at the edge itself (and beyond it, over the bars).
     */
    fun autoScrollSpeed(y: Float, top: Float, bottom: Float, zone: Float, maxSpeed: Float): Float {
        if (zone <= 0f || bottom <= top) return 0f
        val z = min(zone, (bottom - top) / 3f)
        return when {
            y < top + z -> -maxSpeed * ((top + z - y) / z).coerceIn(0f, 1f)
            y > bottom - z -> maxSpeed * ((y - (bottom - z)) / z).coerceIn(0f, 1f)
            else -> 0f
        }
    }

    /** True once a finger has moved ([dx], [dy]) further than [slop] from where it pressed: a drag, not a waver. */
    fun pastSlop(dx: Float, dy: Float, slop: Float): Boolean = dx * dx + dy * dy > slop * slop

    /**
     * One drag-select auto-scroll step of [delta] pixels from [scrollPx]: forward never past [endPx]
     * ([GridOrder.autoScrollEnd]), so a finger held at the bottom edge never runs the grid on into what follows the
     * photos (the Photos tab's Albums). Backward stops at the grid's own top.
     */
    fun autoScrollStep(delta: Float, scrollPx: Int, endPx: Int): Float =
        if (delta > 0f) min(delta, (endPx - scrollPx).coerceAtLeast(0).toFloat()) else delta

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

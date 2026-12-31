package com.markfoundry.gallery.domain

import kotlin.math.max
import kotlin.math.min

/** A rectangle in plain floats (left, top, right, bottom), so the maths stays free of Android and Compose. */
data class FRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val isEmpty: Boolean get() = width <= 0f || height <= 0f
}

/**
 * Zoom and pan for the viewer. The picture is fitted into the container at scale 1 and centred;
 * [offset] values move its centre away from the container's centre, in screen pixels.
 */
object ZoomMath {
    /** The size of a [w] x [h] picture fitted inside the container, keeping its aspect ratio. */
    fun fit(w: Float, h: Float, containerW: Float, containerH: Float): Pair<Float, Float> {
        if (w <= 0f || h <= 0f || containerW <= 0f || containerH <= 0f) return containerW to containerH
        val s = min(containerW / w, containerH / h)
        return w * s to h * s
    }

    /** How far the centre may move on one axis: 0 while the picture is smaller than the container. */
    fun maxOffset(content: Float, scale: Float, container: Float): Float = max(0f, (content * scale - container) / 2f)

    fun clamp(offset: Float, content: Float, scale: Float, container: Float): Float {
        val m = maxOffset(content, scale, container)
        return offset.coerceIn(-m, m)
    }

    /**
     * New offset on one axis after zooming from [oldScale] to [newScale] around [focal] (relative to the
     * container centre), so the point under the fingers stays under the fingers.
     */
    fun zoomAround(focal: Float, offset: Float, oldScale: Float, newScale: Float): Float =
        focal - (focal - offset) * (newScale / oldScale)

    /** Double tap: zoom in to [zoomed] around the tap, or back to fit when already zoomed in. */
    fun doubleTapTarget(scale: Float, zoomed: Float): Float = if (scale > 1.05f) 1f else zoomed

    /**
     * The part of the picture that is on screen, as fractions (0..1) of the picture's width and height.
     * Empty when nothing is visible.
     */
    fun visibleFraction(
        contentW: Float, contentH: Float, scale: Float,
        offsetX: Float, offsetY: Float, containerW: Float, containerH: Float,
    ): FRect {
        val w = contentW * scale
        val h = contentH * scale
        if (w <= 0f || h <= 0f) return FRect(0f, 0f, 0f, 0f)
        val left = containerW / 2f + offsetX - w / 2f
        val top = containerH / 2f + offsetY - h / 2f
        return FRect(
            ((0f - left) / w).coerceIn(0f, 1f),
            ((0f - top) / h).coerceIn(0f, 1f),
            ((containerW - left) / w).coerceIn(0f, 1f),
            ((containerH - top) / h).coerceIn(0f, 1f),
        )
    }

    /** True when a drag by [dx] would push the picture past its left or right edge (the pager should take it). */
    fun atHorizontalEdge(offsetX: Float, dx: Float, contentW: Float, scale: Float, containerW: Float): Boolean {
        val m = maxOffset(contentW, scale, containerW)
        return when {
            dx > 0f -> offsetX >= m - 0.5f
            dx < 0f -> offsetX <= -m + 0.5f
            else -> false
        }
    }
}

/**
 * Plans the sharp detail decode for a zoomed photo: which part of the original file to read, and how
 * much to subsample it, so only about a screen's worth of pixels is ever decoded, whatever the photo's size.
 */
object DetailPlan {
    data class Plan(
        /** The region in the file's own (unrotated) pixels. */
        val left: Int, val top: Int, val right: Int, val bottom: Int,
        /** Power of two, as BitmapRegionDecoder wants it. */
        val sampleSize: Int,
    )

    /**
     * [visible] is in fractions of the picture as displayed (after EXIF rotation). [rawW] x [rawH] are the
     * file's pixel dimensions before rotation, [rotation] is 0, 90, 180 or 270 (clockwise, to display).
     * [screenPxW] is how many screen pixels the visible part spans horizontally.
     */
    fun plan(visible: FRect, rawW: Int, rawH: Int, rotation: Int, screenPxW: Float): Plan? {
        if (visible.isEmpty || rawW <= 0 || rawH <= 0 || screenPxW <= 0f) return null
        val turned = rotation == 90 || rotation == 270
        val dispW = if (turned) rawH else rawW
        val dispH = if (turned) rawW else rawH
        val dl = visible.left * dispW
        val dt = visible.top * dispH
        val dr = visible.right * dispW
        val db = visible.bottom * dispH
        val raw = when (rotation) {
            90 -> FRect(dt, rawH - dr, db, rawH - dl)
            180 -> FRect(rawW - dr, rawH - db, rawW - dl, rawH - dt)
            270 -> FRect(rawW - db, dl, rawW - dt, dr)
            else -> FRect(dl, dt, dr, db)
        }
        val l = raw.left.toInt().coerceIn(0, rawW)
        val t = raw.top.toInt().coerceIn(0, rawH)
        val r = kotlin.math.ceil(raw.right).toInt().coerceIn(0, rawW)
        val b = kotlin.math.ceil(raw.bottom).toInt().coerceIn(0, rawH)
        if (r - l < 1 || b - t < 1) return null
        return Plan(l, t, r, b, sampleSize((dr - dl) / screenPxW))
    }

    /** Largest power of two not above [filePxPerScreenPx], so the decode is never softer than the screen. */
    fun sampleSize(filePxPerScreenPx: Float): Int {
        var s = 1
        while (s * 2 <= filePxPerScreenPx) s *= 2
        return s
    }

    /** The plan's region back in display fractions, where the decoded tile is drawn. */
    fun displayFraction(plan: Plan, rawW: Int, rawH: Int, rotation: Int): FRect {
        val l = plan.left.toFloat()
        val t = plan.top.toFloat()
        val r = plan.right.toFloat()
        val b = plan.bottom.toFloat()
        val w = rawW.toFloat()
        val h = rawH.toFloat()
        return when (rotation) {
            // Inverse of the mapping in [plan].
            90 -> FRect((h - b) / h, l / w, (h - t) / h, r / w)
            180 -> FRect((w - r) / w, (h - b) / h, (w - l) / w, (h - t) / h)
            270 -> FRect(t / h, (w - r) / w, b / h, (w - l) / w)
            else -> FRect(l / w, t / h, r / w, b / h)
        }
    }
}

/** Keeps the viewer on the right photo when its list changes under it (trashed here or elsewhere). */
object ViewerPaging {
    /**
     * Page to show after the list changed from [oldIds] to [newIds] while [currentIndex] was on screen.
     * The same photo if it is still there; otherwise the one that took its place (the next one), or the
     * last one when the end of the list went away. -1 when the list is empty.
     */
    fun reconcile(oldIds: List<Long>, currentIndex: Int, newIds: List<Long>): Int {
        if (newIds.isEmpty()) return -1
        val current = oldIds.getOrNull(currentIndex)
        if (current != null) {
            val same = newIds.indexOf(current)
            if (same >= 0) return same
            // The next photo that survived, so the viewer moves on like after a delete.
            val survivors = newIds.toHashSet()
            for (i in currentIndex + 1 until oldIds.size) {
                if (oldIds[i] in survivors) return newIds.indexOf(oldIds[i])
            }
            for (i in currentIndex - 1 downTo 0) {
                if (oldIds[i] in survivors) return newIds.indexOf(oldIds[i])
            }
        }
        return currentIndex.coerceIn(0, newIds.lastIndex)
    }

    /**
     * The page a viewer starts on in [ids]. A pager's saved page number is only right for the list it was saved over, and after
     * the process was killed the list is built again (the whole Photos grid, whatever the viewer was opened from), so the page
     * is found by the photo: [shownId], the one on screen when the state was saved, then [startId], the one the session opens
     * on, else the first.
     */
    fun startPage(ids: List<Long>, shownId: Long?, startId: Long?): Int {
        val shown = if (shownId != null) ids.indexOf(shownId) else -1
        return (if (shown >= 0) shown else ids.indexOf(startId)).coerceAtLeast(0)
    }

    /** [list] with [item] put back at [index] (an undone delete), unless it is already there. */
    fun <T> reinsert(list: List<T>, item: T, index: Int, same: (T, T) -> Boolean): List<T> {
        if (list.any { same(it, item) }) return list
        return list.toMutableList().apply { add(index.coerceIn(0, size), item) }
    }
}

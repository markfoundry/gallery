package com.markfoundry.gallery.ui.viewer.lift

import kotlin.math.max
import kotlin.math.min

/** A point in the unit its function says (a fraction of the photo, or pixels of a layer or of the screen). */
internal data class LiftPoint(val x: Float, val y: Float)

/** A rectangle on the screen: [left], [top], [right], [bottom] in pixels. */
internal data class LiftBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val centerX: Float get() = (left + right) / 2
}

/**
 * Where things are on the photo under zoom and pan. The photo's layer is the fitted box ([content]) scaled by [scale] about its
 * centre and moved by the pan offset; the box is centred in the [container]. So a screen point is
 * `container / 2 + offset + scale * (local - content / 2)` for a point `local` of the layer in the layer's own pixels.
 * A press is read in the layer's own pixels (Compose maps the finger there), so it is already through zoom and pan; the action row
 * is placed on the screen, so the subject's box goes the other way ([toScreen]). [toPhoto] is the inverse, for the tests to tie the two.
 */
internal object LiftGeometry {
    /** A press at ([x], [y]) in the layer's pixels, as fractions of the photo; null outside the photo. */
    fun press(x: Float, y: Float, boxW: Float, boxH: Float): LiftPoint? {
        if (boxW <= 0f || boxH <= 0f || x < 0f || y < 0f || x > boxW || y > boxH) return null
        return LiftPoint(x / boxW, y / boxH)
    }

    /** A finger's slop ([slopScreenPx] on the screen) as a share of the photo's long side: the layer is zoomed, so the same distance is [scale] times smaller in it. */
    fun slopOfLong(slopScreenPx: Float, scale: Float, boxW: Float, boxH: Float): Float = slopScreenPx / max(scale, 1f) / max(boxW, boxH)

    /** The screen position of the photo's point ([u], [v]) (fractions). */
    fun toScreen(u: Float, v: Float, containerW: Float, containerH: Float, contentW: Float, contentH: Float, scale: Float, offsetX: Float, offsetY: Float): LiftPoint =
        LiftPoint(
            containerW / 2 + offsetX + scale * (u - 0.5f) * contentW,
            containerH / 2 + offsetY + scale * (v - 0.5f) * contentH,
        )

    /** The photo's point (fractions) under the screen position ([sx], [sy]); null when it is off the photo. */
    fun toPhoto(sx: Float, sy: Float, containerW: Float, containerH: Float, contentW: Float, contentH: Float, scale: Float, offsetX: Float, offsetY: Float): LiftPoint? {
        if (scale <= 0f || contentW <= 0f || contentH <= 0f) return null
        val u = (sx - containerW / 2 - offsetX) / (scale * contentW) + 0.5f
        val v = (sy - containerH / 2 - offsetY) / (scale * contentH) + 0.5f
        return if (u < 0f || v < 0f || u > 1f || v > 1f) null else LiftPoint(u, v)
    }

    /**
     * The top left corner for the action row: centred under the subject's [box] and kept [margin] inside the container's sides; [gap]
     * below the subject when it fits above [bottomInset], else [gap] above it when it fits under [topInset], else over the subject's
     * lower part (a subject that fills the screen).
     */
    fun rowOrigin(box: LiftBox, rowW: Float, rowH: Float, containerW: Float, containerH: Float, margin: Float, gap: Float, topInset: Float, bottomInset: Float): LiftPoint {
        val x = (box.centerX - rowW / 2).coerceIn(margin, max(margin, containerW - rowW - margin))
        val below = box.bottom + gap
        val above = box.top - gap - rowH
        val y = when {
            below + rowH <= containerH - bottomInset -> below
            above >= topInset -> above
            else -> (box.bottom - rowH - gap).coerceIn(topInset, max(topInset, containerH - bottomInset - rowH))
        }
        return LiftPoint(x, min(y, max(topInset, containerH - rowH)))
    }
}

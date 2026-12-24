package com.markfoundry.gallery.ui.viewer

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Swipe to dismiss (design 7.2) as pure functions of the drag, so the gesture, the predictive-back preview and the
 * tests all agree. [dy] is the downward drag in px (negative = up), [height] the viewer's height in px.
 */
internal object DismissMath {
    /** The drag must be steeper than this, in degrees from horizontal, to be a dismiss and not a page swipe. */
    const val MIN_ANGLE_DEG = 60.0
    const val DISMISS_DP = 120f
    const val FLING_DP_PER_S = 1000f
    const val CHROME_FADE_DP = 48f
    const val MIN_SCALE = 0.6f

    /** tan(60 degrees): |dy| must exceed |dx| times this. */
    private val steepness = kotlin.math.tan(Math.toRadians(MIN_ANGLE_DEG)).toFloat()

    fun isSteep(dx: Float, dy: Float): Boolean = abs(dy) > abs(dx) * steepness

    /** 1 at rest, falling to [MIN_SCALE] at half the screen height. Up drags do not shrink. */
    fun scale(dy: Float, height: Float): Float =
        (1f - 0.4f * min(1f, max(0f, dy) / (0.5f * height.coerceAtLeast(1f)))).coerceAtLeast(MIN_SCALE)

    /** The background fades out over 35% of the screen height, so the screen behind shows through. */
    fun backgroundAlpha(dy: Float, height: Float): Float = 1f - min(1f, max(0f, dy) / (0.35f * height.coerceAtLeast(1f)))

    /** 0 to 1: how far the corner has grown from 0 towards the tile corner (it follows the scale). */
    fun cornerFraction(dy: Float, height: Float): Float = min(1f, max(0f, dy) / (0.5f * height.coerceAtLeast(1f)))

    /** Bars and scrims are gone after 48 dp of drag. */
    fun chromeAlpha(dy: Float, chromeFadePx: Float): Float = 1f - min(1f, max(0f, dy) / chromeFadePx.coerceAtLeast(1f))

    /** Past the distance threshold (the haptic tick fires the first time this turns true in a drag). */
    fun pastThreshold(dy: Float, dismissPx: Float): Boolean = dy > dismissPx

    /**
     * On release: close when dragged past [dismissPx], or flung down faster than [flingPx] per second. A drag that
     * went far and was then flicked back up is a change of mind and returns.
     */
    fun shouldDismiss(dy: Float, velocityY: Float, dismissPx: Float, flingPx: Float): Boolean = when {
        dy <= 0f -> false
        velocityY > flingPx -> true
        velocityY < -flingPx -> false
        else -> dy > dismissPx
    }

    /** The predictive-back preview uses the same transform: full progress looks like a drag of 30% of the height. */
    fun backPreviewDy(progress: Float, height: Float): Float = progress.coerceIn(0f, 1f) * 0.3f * height
}

/** Pinch and double-tap limits of design 5.7: 1x to 8x, rubber band outside, double tap to the setting. */
internal object ZoomLimits {
    const val MAX = 8f
    /** A pinch can go this far past either limit before it stops, and springs back on release. */
    const val UNDER = 0.7f
    const val OVER = 1.25f

    /** The double-tap level ([doubleTapPercent], 150 to 500) always fits under the ceiling. */
    fun maxScale(doubleTapPercent: Int): Float = max(MAX, doubleTapPercent / 100f)

    fun doubleTapScale(doubleTapPercent: Int): Float = (doubleTapPercent / 100f).coerceIn(1f, maxScale(doubleTapPercent))

    /** Where a pinch may go while the fingers are down. */
    fun pinchRange(maxScale: Float): ClosedFloatingPointRange<Float> = UNDER..(maxScale * OVER)

    /** Paging is locked while zoomed past this. */
    fun isZoomed(scale: Float): Boolean = scale > 1.01f
}

/**
 * The info sheet's detents (design 5.10 and 7.6): closed, half (56% of the viewer height, or the whole content when
 * shorter) and full (the content, capped below the top bar). Offsets are the sheet's visible height in px.
 */
internal object SheetMath {
    const val HALF_FRACTION = 0.56f
    /** px per second; a faster flick moves one detent in its direction whatever the distance. */
    const val FLING_PX_PER_S = 1200f

    enum class Detent { CLOSED, HALF, FULL }

    data class Anchors(val half: Float, val full: Float) {
        fun of(d: Detent): Float = when (d) {
            Detent.CLOSED -> 0f
            Detent.HALF -> half
            Detent.FULL -> full
        }
    }

    fun anchors(height: Float, contentHeight: Float, maxHeight: Float): Anchors {
        val full = min(contentHeight, maxHeight).coerceAtLeast(0f)
        val half = min(height * HALF_FRACTION, full)
        return Anchors(half, full)
    }

    /** [velocityUp] is positive when the finger moves up (the sheet grows). */
    fun settle(visible: Float, velocityUp: Float, a: Anchors): Detent {
        val order = listOf(Detent.CLOSED, Detent.HALF, Detent.FULL).distinctBy { a.of(it) }
        if (velocityUp > FLING_PX_PER_S) return order.firstOrNull { a.of(it) > visible + 1f } ?: order.last()
        if (velocityUp < -FLING_PX_PER_S) return order.lastOrNull { a.of(it) < visible - 1f } ?: Detent.CLOSED
        return order.minBy { abs(a.of(it) - visible) }
    }

    /** Scale and vertical shift of the photo so it stays whole above a sheet [visible] px tall (a pure function). */
    data class PhotoFit(val scale: Float, val translationY: Float)

    /**
     * [imageHeight] is the fitted photo's height at scale 1; [topChrome] is the status bar plus the top bar, which
     * stay on screen with the sheet. Identity when the sheet is closed.
     */
    fun photoFit(visible: Float, height: Float, imageHeight: Float, halfAnchor: Float, topChrome: Float): PhotoFit {
        if (visible <= 0f || height <= 0f) return PhotoFit(1f, 0f)
        val f = if (halfAnchor > 0f) min(1f, visible / halfAnchor) else 1f
        val available = (height - visible - topChrome * f).coerceAtLeast(height * 0.12f)
        val scale = if (imageHeight > 0f) min(1f, available / imageHeight) else 1f
        return PhotoFit(scale, topChrome * f / 2f - visible / 2f)
    }
}

package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.vault.sampleSizeFor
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

/** Small motion decisions (design 7.8), kept pure so they can be tested. */
internal object ViewerMotion {
    /** +1 when paging forward (the new title comes up from below), -1 back, 0 when the page did not move. */
    fun rollDirection(fromPage: Int, toPage: Int): Int = toPage.compareTo(fromPage).coerceIn(-1, 1)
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

    /** Where Details comes back to after a page opened over the viewer: the detent saved as its ordinal, null when it was closed. */
    fun comeBackTo(saved: Int): Detent? = Detent.entries.getOrNull(saved)?.takeIf { it != Detent.CLOSED }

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

    /*
     * The photo's pose above a sheet [visible] px tall, as two pure functions (no allocation: they run every frame of a
     * sheet drag). [imageHeight] is the fitted photo's height at scale 1; [topChrome] is the status bar plus the top bar,
     * which stay on screen with the sheet. Both are identity when the sheet is closed.
     */

    /** Shrinks the photo only as much as it needs to fit between the top bar and the sheet. */
    fun photoScale(visible: Float, height: Float, imageHeight: Float, halfAnchor: Float, topChrome: Float): Float {
        if (visible <= 0f || height <= 0f || imageHeight <= 0f) return 1f
        val available = (height - visible - topChrome * reach(visible, halfAnchor)).coerceAtLeast(height * 0.12f)
        return min(1f, available / imageHeight)
    }

    /** Moves the photo's centre to the middle of the space above the sheet. */
    fun photoShift(visible: Float, height: Float, halfAnchor: Float, topChrome: Float): Float {
        if (visible <= 0f || height <= 0f) return 0f
        return topChrome * reach(visible, halfAnchor) / 2f - visible / 2f
    }

    /** 0 to 1 as the sheet rises to its half detent, so the top bar's share comes in smoothly. */
    private fun reach(visible: Float, halfAnchor: Float): Float = if (halfAnchor > 0f) min(1f, visible / halfAnchor) else 1f
}

/**
 * The size the viewer asks the decoder for, from the page's measured box. Null until the page has a size: the request used to go out
 * as 1 x 1 first, which Coil turns into a 0 px side for any photo wider than 2:1 or taller (every phone screenshot), the decoder
 * throws, and the page showed "This PNG file looks damaged or incomplete" over a good photo, whenever the request beat the layout.
 * Every request for the full-size picture is made through [request], so none can go out before the page is measured.
 */
internal object ViewerDecodeSize {
    /** The first layout pass hands over 0, and a clamped 1: a side this small is not a measured page (a real one is hundreds of px). */
    const val MIN_SIDE_PX = 16

    fun of(boxWidth: Int, boxHeight: Int): Pair<Int, Int>? =
        if (boxWidth >= MIN_SIDE_PX && boxHeight >= MIN_SIDE_PX) boxWidth to boxHeight else null

    /** What [build] makes at the measured size, or null (and [build] is not called) while the page has none. */
    fun <R : Any> request(boxWidth: Int, boxHeight: Int, build: (width: Int, height: Int) -> R): R? =
        of(boxWidth, boxHeight)?.let { (w, h) -> build(w, h) }

    /**
     * Whether a page holds its screen-sized photo (10 to 18 MB each): the page on screen always, the pages next to it only
     * while the app is in front. They are decoded ahead for the next swipe, and nobody swipes an app that was left; the
     * page on screen keeps its photo so coming back shows it at once.
     */
    fun keepsFull(isCurrent: Boolean, appInFront: Boolean): Boolean = isCurrent || appInFront

    /**
     * The most pixels one decoded photo may hold: 64 MB as ARGB_8888. Android refuses to draw a bitmap over 100 MB, and that refusal is thrown
     * while the page is drawn, where nothing can catch it.
     */
    const val MAX_PIXELS = 16_000_000

    /**
     * The sample size a [width] x [height] photo is decoded at by a page that has no sharp tiles to zoom into (the Cloud viewer: its photo is
     * not a file of the phone a region can be read from). Halved while the shorter side stays at or above [screenPx], so a zoom has detail;
     * and halved on while that still holds more than [MAX_PIXELS] (a 13000 x 3000 panorama was 156 MB, a 108 MP photo 108 MB). A sample
     * size and not an exact size at the cap: for an exact size the decoder first holds the sampled picture whole, which is the memory this
     * rule is there to save.
     */
    fun sample(width: Int, height: Int, screenPx: Int): Int {
        var sample = sampleSizeFor(width, height, screenPx)
        while ((width / sample).toLong() * (height / sample) > MAX_PIXELS) sample *= 2
        return sample
    }
}

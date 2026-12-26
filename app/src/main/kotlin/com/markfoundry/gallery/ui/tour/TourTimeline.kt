package com.markfoundry.gallery.ui.tour

/**
 * The two tour demos as pure functions of time, so what they show is a unit test and their loops are plain numbers: the
 * composables only draw the frame for the time they are at. With reduced motion nothing loops: the lift shows its end
 * state and the zoom shows two labels (design onboarding-v2, Motion and Accessibility).
 */
object LiftTimeline {
    /** One loop, in seconds. */
    const val LOOP = 7f

    /** The press ring grows for about the long-press time, then the subject lifts. */
    const val PRESS_START = 0.6f
    const val PRESS_END = 1.6f

    /** The dim, the lift and the actions each move in 300 ms. */
    const val MOVE = 0.3f
    const val LIFT_AT = PRESS_END
    const val ACTIONS_AT = 2.3f

    /** The sheen crosses the subject twice, 1.3 s each. */
    const val SHEEN = 1.3f
    const val SHEEN_FIRST = LIFT_AT + MOVE
    const val SHEEN_SECOND = SHEEN_FIRST + SHEEN

    /** Everything lets go again here, in 300 ms, and the loop rests until [LOOP]. */
    const val RELEASE_AT = 6.4f

    /** A moment inside the loop where the picture is held lifted with its actions: the same as [END] (a frozen clock rests here). */
    const val REST_AT = 6f

    /** The background goes to this much black while the subject is lifted. */
    const val DIM = 0.6f

    /** What to draw at one moment. [sheen] is 0 to 1 across the subject, or null when no band is crossing. */
    data class Frame(val ring: Float, val dim: Float, val lift: Float, val sheen: Float?, val actions: Float) {
        val lifted: Boolean get() = lift >= 1f
    }

    /** The end state: dimmed photo, outlined subject, the four actions; no ring, no sheen. What reduced motion shows. */
    val END = Frame(ring = 0f, dim = DIM, lift = 1f, sheen = null, actions = 1f)

    private fun ramp(t: Float, from: Float, length: Float): Float = ((t - from) / length).coerceIn(0f, 1f)

    fun at(seconds: Float): Frame {
        val t = seconds.mod(LOOP)
        val up = ramp(t, LIFT_AT, MOVE)
        val down = ramp(t, RELEASE_AT, MOVE)
        val held = up * (1f - down)
        val ring = if (t < PRESS_START || t >= PRESS_END) 0f else ramp(t, PRESS_START, PRESS_END - PRESS_START)
        val sheen = when {
            t >= SHEEN_FIRST && t < SHEEN_SECOND -> (t - SHEEN_FIRST) / SHEEN
            t >= SHEEN_SECOND && t < SHEEN_SECOND + SHEEN -> (t - SHEEN_SECOND) / SHEEN
            else -> null
        }
        val actions = ramp(t, ACTIONS_AT, MOVE) * (1f - down)
        return Frame(ring = ring, dim = DIM * held, lift = held, sheen = sheen, actions = actions)
    }
}

object ZoomTimeline {
    const val LOOP = 6.4f

    /** Double-tap in, hold, double-tap out. */
    const val TAP_IN = 0.5f
    const val TAP_OUT = 2.4f
    const val TAP = 0.3f
    const val ZOOM_MOVE = 0.4f
    const val ZOOMED = 2.2f

    /** A finger drags the photo down and away: the swipe that closes it. */
    const val DRAG_AT = 3.8f
    const val DRAG = 0.8f
    const val RESET_AT = 5.4f
    const val RESET = 0.4f

    /** [zoom] is the photo's scale (1 = fitted), [tap] a ring where a double-tap lands (0 to 1), [drag] how far the photo has left (0 to 1). */
    data class Frame(val zoom: Float, val tap: Float, val drag: Float)

    /** What reduced motion shows in place of the moving photo (with the two labels). */
    val STILL = Frame(zoom = 1f, tap = 0f, drag = 0f)

    private fun ramp(t: Float, from: Float, length: Float): Float = ((t - from) / length).coerceIn(0f, 1f)

    fun at(seconds: Float, includeSwipe: Boolean = true): Frame {
        val t = seconds.mod(LOOP)
        val zoomIn = ramp(t, TAP_IN + 0.1f, ZOOM_MOVE)
        val zoomOut = ramp(t, TAP_OUT + 0.1f, ZOOM_MOVE)
        val zoom = 1f + (ZOOMED - 1f) * zoomIn * (1f - zoomOut)
        val tap = when {
            t >= TAP_IN && t < TAP_IN + TAP -> ramp(t, TAP_IN, TAP)
            t >= TAP_OUT && t < TAP_OUT + TAP -> ramp(t, TAP_OUT, TAP)
            else -> 0f
        }
        val drag = if (!includeSwipe) 0f else ramp(t, DRAG_AT, DRAG) * (1f - ramp(t, RESET_AT, RESET))
        return Frame(zoom = zoom, tap = tap, drag = drag)
    }
}

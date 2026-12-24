package com.markfoundry.gallery.ui.components

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * Keeps frequent ticks from buzzing on every frame (design 7.3 and 7.5): at most one TextHandleMove per 40 ms and
 * one SegmentFrequentTick per 50 ms. Other types always pass.
 */
class HapticThrottle(private val minIntervalMs: Map<HapticFeedbackType, Long> = DEFAULT_INTERVALS) {
    private val last = HashMap<HapticFeedbackType, Long>()

    fun allow(type: HapticFeedbackType, nowMs: Long): Boolean {
        val gap = minIntervalMs[type] ?: return true
        val previous = last[type]
        if (previous != null && nowMs - previous < gap) return false
        last[type] = nowMs
        return true
    }

    companion object {
        val DEFAULT_INTERVALS: Map<HapticFeedbackType, Long> = mapOf(
            HapticFeedbackType.TextHandleMove to 40L,
            HapticFeedbackType.SegmentFrequentTick to 50L,
        )
    }
}

/**
 * The one way to vibrate (design 7.9): `LocalHaptics.current.perform(HapticFeedbackType.LongPress)`. Does nothing
 * when `settings.haptics` is off. Which type to use where is the design's haptic map: LongPress to enter selection,
 * TextHandleMove while drag-selecting, GestureEnd when it ends, SegmentFrequentTick for scroller months and ruler
 * ticks, GestureThresholdActivate for pinch steps and swipe-to-dismiss, ToggleOn / ToggleOff, VirtualKey for the
 * keypad, Confirm and Reject. Plain taps, navigation and scrolling get none.
 */
@Stable
class Haptics(
    val enabled: Boolean,
    private val feedback: HapticFeedback?,
    private val throttle: HapticThrottle = HapticThrottle(),
    private val clock: () -> Long = SystemClock::uptimeMillis,
) {
    fun perform(type: HapticFeedbackType) {
        if (!enabled || feedback == null) return
        if (throttle.allow(type, clock())) feedback.performHapticFeedback(type)
    }

    companion object {
        /** Silent, for previews and anything outside the app shell. */
        val Off = Haptics(enabled = false, feedback = null)
    }
}

val LocalHaptics = staticCompositionLocalOf { Haptics.Off }

/** The app's [Haptics], provided once by the shell from `settings.haptics`. */
@Composable
fun rememberHaptics(enabled: Boolean): Haptics {
    val feedback = LocalHapticFeedback.current
    return remember(enabled, feedback) { Haptics(enabled, feedback) }
}

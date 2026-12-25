package com.markfoundry.gallery.ui.map

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.Velocity
import kotlin.math.abs

/**
 * The map's one touch detector: a drag pans, two fingers pinch and pan together, a quick tap is [onTap] (it says
 * whether it hit a dot, so a double tap does not also zoom into a cluster that opened), a second tap near the first on
 * empty map is [onDoubleTap], and lifting after a drag hands the finger's speed to [onFling]. Nothing waits for a
 * double tap to time out: a tap on a dot opens it at once. [onDown] runs when a finger lands, to stop any glide.
 *
 * Events are consumed only once the movement is past the touch slop, so a tap never competes with a scroll parent.
 */
internal suspend fun PointerInputScope.detectMapGestures(
    onDown: () -> Unit,
    onTap: (Offset) -> Boolean,
    onDoubleTap: (Offset) -> Unit,
    onTransform: (centroid: Offset, pan: Offset, zoom: Float) -> Unit,
    onFling: (Velocity) -> Unit,
) {
    var lastTapMs = 0L
    var lastTap = Offset.Zero
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        onDown()
        val slop = viewConfiguration.touchSlop
        val second = down.uptimeMillis - lastTapMs <= viewConfiguration.doubleTapTimeoutMillis &&
            (down.position - lastTap).getDistance() <= slop * DOUBLE_TAP_SLOP
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var moved = false
        var fingers = 1
        var pan = Offset.Zero
        var zoom = 1f
        var upMs = down.uptimeMillis
        var cancelled = false
        do {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed }) {
                cancelled = true
                break
            }
            fingers = maxOf(fingers, event.changes.count { it.pressed })
            val zoomChange = event.calculateZoom()
            val panChange = event.calculatePan()
            val centroid = event.calculateCentroid(useCurrent = true)
            if (!moved) {
                zoom *= zoomChange
                pan += panChange
                val spread = event.calculateCentroidSize(useCurrent = false)
                if (abs(1f - zoom) * spread > slop || pan.getDistance() > slop) moved = true
            }
            if (moved) {
                onTransform(centroid, panChange, zoomChange)
                event.changes.firstOrNull()?.let { tracker.addPosition(it.uptimeMillis, centroid) }
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
            event.changes.firstOrNull()?.let { upMs = it.uptimeMillis }
        } while (event.changes.any { it.pressed })
        when {
            cancelled -> Unit
            moved -> if (fingers == 1) onFling(tracker.calculateVelocity())
            fingers == 1 && upMs - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis -> {
                val hit = onTap(down.position)
                if (second && !hit) {
                    onDoubleTap(down.position)
                    lastTapMs = 0L
                } else {
                    lastTapMs = if (hit) 0L else upMs
                    lastTap = down.position
                }
            }
        }
    }
}

/** A second tap within this many touch slops of the first is a double tap. */
private const val DOUBLE_TAP_SLOP = 4

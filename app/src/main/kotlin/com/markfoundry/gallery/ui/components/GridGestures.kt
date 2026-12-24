package com.markfoundry.gallery.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Live pinch state of one grid. [columns] is what the grid lays out; [scale] and [origin] are drawn on
 * top of it (a graphics layer) while the fingers are down, then settle back to 1.
 */
@Stable
internal class GridZoom(columns: Int) {
    var columns by mutableIntStateOf(columns)
    var scale by mutableFloatStateOf(1f)
    var origin by mutableStateOf(Offset.Zero)
    var pinching by mutableStateOf(false)

    /** Set when the column count changes mid-pinch: the grid scrolls so this row stays under the fingers. */
    var anchor: PinchAnchor? = null
}

/** [fraction] is where in the row's height the fingers were; [y] is their distance below the content top. */
internal data class PinchAnchor(val row: Int, val fraction: Float, val y: Float, val columns: Int)

/** Callbacks for [pinchToColumns]. */
internal interface PinchTarget {
    fun onPinchStart()

    /** The column count changed mid-pinch ([centroid] in grid coordinates). */
    fun onPinchColumns(from: Int, to: Int, centroid: Offset)
    fun onPinchEnd()
}

/**
 * Two-finger pinch changes [GridZoom.columns]. Runs in the Initial pass and consumes only while two or
 * more fingers are down, so one-finger scrolling and taps pass through untouched.
 */
internal fun Modifier.pinchToColumns(enabled: Boolean, zoom: GridZoom, target: PinchTarget): Modifier =
    if (!enabled) this else pointerInput(zoom, target) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var pinching = false
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (!pinching && event.changes.count { it.pressed } >= 2) {
                    pinching = true
                    target.onPinchStart()
                    zoom.pinching = true
                    zoom.origin = event.calculateCentroid(useCurrent = true)
                }
                if (pinching) {
                    val centroid = event.calculateCentroid(useCurrent = true)
                    if (centroid != Offset.Unspecified) zoom.origin = centroid
                    val change = event.calculateZoom()
                    if (change != 1f && !change.isNaN()) {
                        val step = GridMath.pinch(zoom.columns, zoom.scale * change)
                        if (step.columns != zoom.columns) target.onPinchColumns(zoom.columns, step.columns, zoom.origin)
                        zoom.columns = step.columns
                        zoom.scale = step.scale
                    }
                    event.changes.forEach { it.consume() }
                }
            } while (event.changes.any { it.pressed })
            if (pinching) {
                zoom.pinching = false
                target.onPinchEnd()
            }
        }
    }

/** What the selection gestures need from the grid, read fresh on every event. */
internal interface GridTouchTarget {
    /** Row under [position] (grid coordinates), or -1 for a gap or nothing. */
    fun rowAt(position: Offset): Int
    val pinching: Boolean

    /** The row being pressed (for feedback), or -1 when the press ends. */
    fun onPress(row: Int)
    fun onTap(row: Int)

    /** A long press on a tile: returns false when this row cannot start a drag (header, gap). */
    fun onDragStart(row: Int): Boolean
    fun onDragTo(row: Int)
    fun onDragEnd()

    /** Content-area edges in grid coordinates, for auto-scroll. */
    val topEdge: Float
    val bottomEdge: Float
}

/**
 * One gesture handler for the whole grid: tap (open or toggle), long press (start selecting) and
 * long press then drag (select a range, auto-scrolling at the edges). Tiles have no pointer input of
 * their own, so a long press can never also count as a tap when the finger lifts.
 *
 * A touch that stops a fling, or that turns into a scroll, is neither a tap nor a long press.
 */
internal fun Modifier.selectionGestures(
    state: LazyGridState,
    target: GridTouchTarget,
    scope: CoroutineScope,
    edgePx: Float,
    maxSpeedPx: Float,
): Modifier = pointerInput(state, target) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.isConsumed || state.isScrollInProgress || target.pinching) return@awaitEachGesture
        val row = target.rowAt(down.position)

        // Returns when the touch lifts (a tap), becomes a scroll, or gets a second finger.
        var tapped = false
        suspend fun AwaitPointerEventScope.watch() {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: return
                if (event.changes.count { it.pressed } > 1 || change.isConsumed) return
                if (!change.pressed) {
                    tapped = true
                    return
                }
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) return
            }
        }
        // Press feedback waits a moment, so a finger that starts a scroll never flashes a tile.
        val pressDelay = minOf(PRESS_DELAY_MS, viewConfiguration.longPressTimeoutMillis / 2)
        var ended = withTimeoutOrNull(pressDelay) { watch() }
        if (ended == null) {
            target.onPress(row)
            ended = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis - pressDelay) { watch() }
            target.onPress(-1)
        }
        if (ended != null) {
            if (tapped && row >= 0) {
                currentEvent.changes.forEach { it.consume() }
                target.onTap(row)
            }
            return@awaitEachGesture
        }
        if (row < 0 || !target.onDragStart(row)) return@awaitEachGesture

        // Selecting by drag: take the pointer from the grid so it does not scroll under the finger.
        var pointer = down.position
        var autoScroll: Job? = null
        fun speed() = GridMath.autoScrollSpeed(pointer.y, target.topEdge, target.bottomEdge, edgePx, maxSpeedPx)
        fun autoScrollIfAtEdge() {
            if (autoScroll?.isActive == true || speed() == 0f) return
            // Runs only while the finger is in an edge zone; a finger resting there keeps extending the range.
            autoScroll = scope.launch {
                while (isActive) {
                    val v = speed()
                    if (v == 0f) break
                    state.scrollBy(v)
                    val r = target.rowAt(pointer)
                    if (r >= 0) target.onDragTo(r)
                    withFrameNanos { }
                }
            }
        }
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                event.changes.forEach { it.consume() }
                if (!change.pressed) break
                pointer = change.position
                val r = target.rowAt(pointer)
                if (r >= 0) target.onDragTo(r)
                autoScrollIfAtEdge()
            }
        } finally {
            autoScroll?.cancel()
            target.onDragEnd()
        }
    }
}

private const val PRESS_DELAY_MS = 90L

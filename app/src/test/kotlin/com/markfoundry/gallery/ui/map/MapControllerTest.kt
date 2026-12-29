package com.markfoundry.gallery.ui.map

import androidx.compose.ui.unit.Density
import com.markfoundry.gallery.domain.GeoBounds
import com.markfoundry.gallery.ui.theme.MotionTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapControllerTest {
    private val w = 1080f
    private val h = 2000f
    private val metrics = MapMetrics(Density(2.5f))

    @Test
    fun aPointCanBeBroughtToAShareOfTheScreenHeight() {
        val v = MapView(lat = 0.0, lon = 0.0, scale = 40.0)
        val moved = MapController.centred(v, lat = 28.6, lon = 77.2, yFraction = 0.26f, height = h)
        assertEquals(0.26 * h, moved.y(28.6, h), 1e-3)
        assertEquals(w / 2.0, moved.x(77.2, w), 1e-3)
        assertEquals(40.0, moved.scale, 1e-12)
        // Half way down is the middle: the centre is the point itself.
        assertEquals(28.6, MapController.centred(v, 28.6, 77.2, 0.5f, h).lat, 1e-9)
    }

    @Test
    fun aBoxIsFramedAboveASheetThatCoversTheBottom() {
        val box = GeoBounds(west = 68.0, south = 8.0, east = 97.0, north = 35.0)
        val v = MapController.framing(box, w, h, coveredBottom = 0.45f, m = metrics, maxScale = 6000.0)
        val usable = h * 0.55
        // The box's middle sits in the middle of the free part, and the whole box is inside it.
        assertEquals(usable / 2, v.y((8.0 + 35.0) / 2, h), 1e-3)
        assertEquals(w / 2.0, v.x((68.0 + 97.0) / 2, w), 1e-3)
        assertTrue(v.y(35.0, h) >= 0.0)
        assertTrue(v.y(8.0, h) <= usable)
        // With nothing covered it is the plain fit.
        val plain = MapController.framing(box, w, h, 0f, metrics, 6000.0)
        assertEquals(h / 2.0, plain.y((8.0 + 35.0) / 2, h), 1e-3)
    }

    @Test
    fun metricsFollowTheDensity() {
        assertEquals(4f * 2.5f, metrics.landPitch, 1e-4f)
        assertEquals(24f * 2.5f, metrics.dotMax, 1e-4f)
        assertEquals(2048.0 * 2.5, metrics.maxScale, 1e-9)
        assertTrue(metrics.dotReach > metrics.dotMax)
    }

    @Test
    fun zoomingInNeverZoomsOut() {
        // A cluster of two photos 300 m apart, seen at 500 px per degree (far past the 120 px the plain fit stops at).
        val tight = GeoBounds(west = 77.0, south = 28.0, east = 77.003, north = 28.003)
        val atFive = MapController.framing(tight, w, h, 0f, metrics, 6000.0, currentScale = 500.0)
        assertEquals(1000.0, atFive.scale, 1e-9)
        // Seen from far out it goes straight to the fitted view, as before.
        val far = MapController.framing(tight, w, h, 0f, metrics, 6000.0, currentScale = 3.0)
        assertEquals(metrics.fitMaxScale, far.scale, 1e-9)
        // And never past the deepest zoom.
        assertEquals(5120.0, MapController.framing(tight, w, h, 0f, metrics, 5120.0, currentScale = 4000.0).scale, 1e-9)
        // A wide box is fitted, whatever the current zoom.
        val wide = GeoBounds(west = 68.0, south = 8.0, east = 97.0, north = 35.0)
        assertEquals(MapView.fit(wide, w, h, metrics.fitPadding, 6000.0, metrics.fitMaxScale).scale, MapController.framing(wide, w, h, 0f, metrics, 6000.0, currentScale = 3.0).scale, 1e-9)
    }

    @Test
    fun aBoxWithNoSizeIsFramedAtItsPointAndNeverNaN() {
        val point = GeoBounds(west = 77.21, south = 28.61, east = 77.21, north = 28.61)
        for (current in listOf(0.0, 3.0, 500.0)) {
            val v = MapController.framing(point, w, h, 0.45f, metrics, 6000.0, currentScale = current)
            assertTrue("scale ${v.scale}", v.scale.isFinite() && v.scale >= maxOf(metrics.fitMaxScale, current * 2) - 1e-9)
            assertEquals(h * 0.55 / 2, v.y(28.61, h), 1e-3)
            assertEquals(w / 2.0, v.x(77.21, w), 1e-3)
        }
    }

    @Test
    fun onlyAClusterThatCanSeparateOffersToZoomIn() {
        val deepest = metrics.maxScale
        // Every photo at one point (or within a pixel of it at the deepest zoom): no zoom will ever split them.
        assertFalse(MapController.canSplit(GeoBounds(77.21, 28.61, 77.21, 28.61), deepest))
        assertFalse(MapController.canSplit(GeoBounds(77.21, 28.61, 77.21 + 0.5 / deepest, 28.61), deepest))
        assertTrue(MapController.canSplit(GeoBounds(77.21, 28.61, 77.21 + 3.0 / deepest, 28.61), deepest))
        assertTrue(MapController.canSplit(GeoBounds(77.0, 28.0, 77.0, 29.0), deepest))
    }

    private val place = MapFocus.of(28.6139, 77.2090)!!

    @Test
    fun theFirstViewIsTheFocusWhenThereIsOneAndTheFitOtherwise() {
        // No view yet: the place of the photo the map was opened from, else every photo (data or none).
        for (hasData in listOf(false, true)) {
            assertEquals(Opening.FOCUS, MapController.opening(hasView = false, focus = place, hasData = hasData, touched = false))
            assertEquals(Opening.FIT, MapController.opening(hasView = false, focus = null, hasData = hasData, touched = false))
        }
    }

    @Test
    fun aViewThePersonHasNotMovedFollowsThePhotosAndOtherwiseStays() {
        // A view is there (restored, or from the first fit): places read later bring in more photos, so it follows them.
        assertEquals(Opening.SHOW_ALL, MapController.opening(hasView = true, focus = null, hasData = true, touched = false))
        // Opening on a place counts as the person's own move, so it is left where it is.
        assertEquals(Opening.STAY, MapController.opening(hasView = true, focus = place, hasData = true, touched = true))
        assertEquals(Opening.STAY, MapController.opening(hasView = true, focus = null, hasData = true, touched = true))
        assertEquals(Opening.STAY, MapController.opening(hasView = true, focus = null, hasData = false, touched = false))
        assertEquals(Opening.STAY, MapController.opening(hasView = true, focus = place, hasData = false, touched = false))
    }

    private fun controllerOn(state: MapViewState, box: GeoBounds?) =
        MapController(state, CoroutineScope(Dispatchers.Unconfined), MotionTokens(reduced = true), metrics) { box }

    @Test
    fun arrivingWithAPlaceOpensOnItAndCountsAsMovedByHand() {
        val state = MapViewState(null).apply { maxScale = metrics.maxScale; resize(w, h) }
        controllerOn(state, GeoBounds(west = -120.0, south = -30.0, east = 150.0, north = 60.0)).arrive(place, hasData = true)
        assertEquals(MapController.focused(place, w, h, metrics.focusScale, metrics.maxScale), state.view)
        assertTrue(state.touched)
    }

    @Test
    fun arrivingWithNoPlaceFitsEveryPhotoAndIsNotCountedAsMovedByHand() {
        val box = GeoBounds(west = 68.0, south = 8.0, east = 97.0, north = 35.0)
        val state = MapViewState(null).apply { maxScale = metrics.maxScale; resize(w, h) }
        controllerOn(state, box).arrive(null, hasData = true)
        assertEquals(state.fitView(box, metrics.fitPadding, metrics.fitMaxScale), state.view)
        assertFalse(state.touched)
    }

    @Test
    fun arrivingBeforeTheCanvasHasASizeDoesNothing() {
        val state = MapViewState(null).apply { maxScale = metrics.maxScale }
        controllerOn(state, null).arrive(place, hasData = false)
        assertNull(state.view)
    }

    @Test
    fun arrivingOnAViewThePersonMovedLeavesItAlone() {
        val moved = MapView(10.0, 20.0, 300.0)
        val state = MapViewState(moved, touched = true).apply { maxScale = metrics.maxScale; resize(w, h) }
        controllerOn(state, GeoBounds(west = 68.0, south = 8.0, east = 97.0, north = 35.0)).arrive(place, hasData = true)
        assertEquals(moved.clamped(w, h, metrics.maxScale), state.view)
    }
}

package com.markfoundry.gallery.ui.map

import androidx.compose.animation.core.exponentialDecay
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.geometry.Offset
import com.markfoundry.gallery.domain.GeoBounds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapViewStateTest {
    private fun ready(view: MapView? = MapView(20.0, 10.0, 20.0)): MapViewState =
        MapViewState(view).apply {
            maxScale = 6000.0
            resize(1080f, 2000f)
        }

    @Test
    fun noViewUntilSomethingSetsOne() {
        val s = MapViewState(null)
        assertNull(s.view)
        assertFalse(s.ready)
        s.resize(1080f, 2000f)
        assertTrue(s.ready)
        assertNull(s.view)
        // Nothing to move yet: gestures before the first fit are ignored, not crashes.
        s.pan(10f, 10f)
        s.zoom(2.0, 0f, 0f)
        assertNull(s.view)
        assertFalse(s.touched)
    }

    @Test
    fun aDragOrAPinchMarksTheMapAsMovedByHand() {
        val s = ready()
        assertFalse(s.touched)
        s.pan(100f, 0f)
        assertTrue(s.touched)
        assertEquals(5.0, s.view!!.lon, 1e-9)
        val t = ready()
        t.zoom(2.0, 540f, 1000f)
        assertTrue(t.touched)
        assertEquals(40.0, t.view!!.scale, 1e-9)
    }

    @Test
    fun theFirstFitIsNotAMoveByHand() {
        val s = ready(null)
        s.show(MapView(30.0, 20.0, 15.0))
        assertFalse(s.touched)
        assertEquals(15.0, s.view!!.scale, 1e-9)
        s.show(MapView(30.0, 20.0, 30.0), byHand = true)
        assertTrue(s.touched)
    }

    @Test
    fun aRotationKeepsTheViewInsideTheWorld() {
        val s = ready(MapView(0.0, 170.0, 20.0))
        s.resize(2000f, 1080f)
        val v = s.view!!
        assertTrue(v.lon + 2000f / 2.0 / v.scale <= 180.0 + 1e-9)
        // A wider canvas raises the least zoom (the whole world fits its width): a view below it is stretched to it.
        val small = ready(MapView(0.0, 0.0, 3.0))
        small.resize(4000f, 1080f)
        assertEquals(4000f / 360.0, small.view!!.scale, 1e-9)
    }

    @Test
    fun fitAndWorldViewsAreComputedForTheCurrentCanvas() {
        val s = ready()
        val india = s.fitView(GeoBounds(68.0, 8.0, 97.0, 35.0), paddingPx = 100f, maxFitScale = 1e6)
        assertEquals(880.0 / 29.0, india.scale, 1e-9)
        val world = s.worldView()
        assertEquals(1080f / 360.0, world.scale, 1e-9)
        assertEquals(0.0, world.lat, 1e-9)
        assertEquals(0.0, world.lon, 1e-9)
    }

    @Test
    fun theSaverKeepsThePlaceTheZoomAndWhetherItWasMoved() {
        val s = ready()
        s.pan(30f, 0f)
        val saved = with(MapViewState.Saver) { SaverScope { true }.save(s) }
        assertNotNull(saved)
        val back = MapViewState.Saver.restore(saved!!)!!
        assertEquals(s.view, back.view)
        assertTrue(back.touched)
        // Nothing to keep before the first fit: the saver stores nothing, and the screen starts from its own fit.
        assertNull(with(MapViewState.Saver) { SaverScope { true }.save(MapViewState(null)) })
    }

    /** A frame clock that ticks 16 ms each time it is asked and counts the frames, so a fling runs to its end inside the test. */
    private class Frames : MonotonicFrameClock {
        var count = 0
        private var now = 0L

        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            count++
            now += 16_000_000L
            return onFrame(now)
        }
    }

    private fun scopeOf(frames: Frames) = CoroutineScope(Dispatchers.Unconfined + frames)

    @Test
    fun aFlingGlidesOnAfterTheFingerLetsGo() {
        val s = ready(MapView(20.0, 10.0, 20.0))
        val frames = Frames()
        s.fling(scopeOf(frames), Offset(1500f, 0f), exponentialDecay())
        val v = s.view!!
        // Dragged right, the map slides right (the view's longitude goes down) by a good part of a second of glide.
        val travelPx = (10.0 - v.lon) * v.scale
        assertTrue("glided $travelPx px in ${frames.count} frames", travelPx > 200.0)
        assertTrue("a glide lasts many frames, not one: ${frames.count}", frames.count > 10)
        assertEquals(20.0, v.lat, 1e-9)
        assertTrue(s.touched)
    }

    @Test
    fun aFlingIntoTheEdgeOfTheWorldStopsInsteadOfRunningOutItsGlide() {
        // The view already shows the west edge of the world; dragging right pushes against it.
        val atWest = MapView(0.0, -180.0 + 1080f / 2.0 / 20.0, 20.0)
        val blocked = Frames()
        ready(atWest).fling(scopeOf(blocked), Offset(4000f, 0f), exponentialDecay())
        val free = Frames()
        ready(atWest).fling(scopeOf(free), Offset(-4000f, 0f), exponentialDecay())
        assertTrue("blocked fling ran ${blocked.count} frames, a free one ${free.count}", blocked.count <= 4 && free.count > 10)
    }

    @Test
    fun aTouchStopsAFlingInProgress() {
        val s = ready(MapView(20.0, 10.0, 20.0))
        val frames = Frames()
        s.fling(scopeOf(frames), Offset(1500f, 0f), exponentialDecay())
        val end = s.view
        s.stop()
        assertEquals(end, s.view)
    }
}

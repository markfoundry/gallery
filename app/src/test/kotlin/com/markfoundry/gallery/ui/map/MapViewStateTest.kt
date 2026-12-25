package com.markfoundry.gallery.ui.map

import com.markfoundry.gallery.domain.GeoBounds
import androidx.compose.runtime.saveable.SaverScope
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
}

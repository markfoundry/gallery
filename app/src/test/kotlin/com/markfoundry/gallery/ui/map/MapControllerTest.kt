package com.markfoundry.gallery.ui.map

import androidx.compose.ui.unit.Density
import com.markfoundry.gallery.domain.GeoBounds
import org.junit.Assert.assertEquals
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
}

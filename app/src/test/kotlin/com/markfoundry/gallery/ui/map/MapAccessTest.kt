package com.markfoundry.gallery.ui.map

import com.markfoundry.gallery.domain.MapClusters
import com.markfoundry.gallery.domain.MapPoints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapAccessTest {
    private fun level(vararg p: Triple<Double, Double, Int>): com.markfoundry.gallery.domain.ClusterLevel {
        val lat = ArrayList<Float>()
        val lon = ArrayList<Float>()
        for ((la, lo, n) in p) repeat(n) { lat += la.toFloat(); lon += lo.toFloat() }
        return MapClusters(MapPoints(LongArray(lat.size) { it + 1L }, lat.toFloatArray(), lon.toFloatArray())).level(10)
    }

    @Test
    fun theBiggestPlacesOnScreenComeFirstAndOnlyThose() {
        val lv = level(Triple(28.6, 77.2, 7), Triple(12.9, 77.6, 3), Triple(51.5, -0.1, 9), Triple(-33.9, 151.2, 1))
        // Asia and Europe in view, Sydney not.
        val view = MapView(lat = 35.0, lon = 40.0, scale = 6.0)
        val shown = MapAccess.visibleByCount(lv, view, 1080f, 1500f, limit = 10)
        assertEquals(listOf(9, 7, 3), shown.map { lv.count[it] })
        // Limit cuts from the small end.
        assertEquals(listOf(9, 7), MapAccess.visibleByCount(lv, view, 1080f, 1500f, limit = 2).map { lv.count[it] })
        assertTrue(MapAccess.visibleByCount(lv, view, 1080f, 1500f, limit = 0).isEmpty())
    }

    @Test
    fun anEmptyViewHasNoPlaces() {
        val lv = level(Triple(-33.9, 151.2, 2))
        assertTrue(MapAccess.visibleByCount(lv, MapView(60.0, -100.0, 20.0), 1080f, 1500f, 5).isEmpty())
    }

    @Test
    fun theSpokenNameSaysHowManyAndWhere() {
        assertEquals("128 photos near 12.4° N, 75.7° E", MapAccess.describe(128, 12.4244, 75.7382, java.util.Locale.US))
        assertEquals("1 photo near 33.9° S, 151.2° E", MapAccess.describe(1, -33.87, 151.21, java.util.Locale.US))
    }
}

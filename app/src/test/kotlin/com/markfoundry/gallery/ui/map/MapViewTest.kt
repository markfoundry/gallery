package com.markfoundry.gallery.ui.map

import com.markfoundry.gallery.domain.GeoBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapViewTest {
    private val w = 1080f
    private val h = 2000f
    private val max = 2048.0 * 3

    private fun view(lat: Double = 0.0, lon: Double = 0.0, scale: Double = 12.0) = MapView(lat, lon, scale)

    @Test
    fun theCentreIsTheMiddleOfTheCanvas() {
        val v = view(lat = 40.0, lon = -75.0, scale = 10.0)
        assertEquals(w / 2.0, v.x(-75.0, w), 1e-9)
        assertEquals(h / 2.0, v.y(40.0, h), 1e-9)
    }

    @Test
    fun oneDegreeIsScalePixelsAndNorthIsUp() {
        val v = view(scale = 10.0)
        assertEquals(10.0, v.x(1.0, w) - v.x(0.0, w), 1e-9)
        assertEquals(10.0, v.y(0.0, h) - v.y(1.0, h), 1e-9)
        assertTrue("east is right", v.x(10.0, w) > v.x(0.0, w))
        assertTrue("north is up", v.y(10.0, h) < v.y(0.0, h))
    }

    @Test
    fun projectionRoundTripsBothWays() {
        val v = view(lat = -33.9, lon = 151.2, scale = 77.0)
        for ((lat, lon) in listOf(-33.0 to 150.0, -34.5 to 152.9, -33.9 to 151.2)) {
            assertEquals(lon, v.lon(v.x(lon, w).toFloat(), w), 1e-4)
            assertEquals(lat, v.lat(v.y(lat, h).toFloat(), h), 1e-4)
        }
        for ((x, y) in listOf(0f to 0f, w to h, 300f to 1700f)) {
            assertEquals(x.toDouble(), v.x(v.lon(x, w), w), 1e-3)
            assertEquals(y.toDouble(), v.y(v.lat(y, h), h), 1e-3)
        }
    }

    @Test
    fun panMovesTheMapWithTheFinger() {
        val v = view(lat = 10.0, lon = 20.0, scale = 20.0)
        // Dragging the map 100 px right shows what was 5 degrees further west.
        val p = v.panBy(100f, 0f, w, h, max)
        assertEquals(15.0, p.lon, 1e-9)
        assertEquals(10.0, p.lat, 1e-9)
        // Dragging it 50 px down shows what was 2.5 degrees further north.
        assertEquals(12.5, v.panBy(0f, 50f, w, h, max).lat, 1e-9)
    }

    @Test
    fun panStopsAtTheEdgesOfTheWorld() {
        val v = view(scale = 12.0) // 90 degrees across, 166 degrees tall on this canvas: the world is wider than the view
        val far = v.panBy(-1_000_000f, -1_000_000f, w, h, max)
        assertEquals(180.0 - w / 2.0 / 12.0, far.lon, 1e-9)
        val west = v.panBy(1_000_000f, 1_000_000f, w, h, max)
        assertEquals(-180.0 + w / 2.0 / 12.0, west.lon, 1e-9)
        assertEquals(90.0 - h / 2.0 / 12.0, west.lat, 1e-9)
        assertEquals(-90.0 + h / 2.0 / 12.0, far.lat, 1e-9)
    }

    @Test
    fun aWorldSmallerThanTheCanvasStaysCentred() {
        // Fit to width: 3 px per degree is 1080 wide and 540 tall on a 2000 px tall canvas.
        val v = view(lat = 30.0, lon = 40.0, scale = 3.0).clamped(w, h, max)
        assertEquals(0.0, v.lat, 1e-9)
        assertEquals(0.0, v.lon, 1e-9)
        assertEquals(0.0, v.panBy(500f, 500f, w, h, max).lon, 1e-9)
    }

    @Test
    fun zoomKeepsThePointUnderTheFingerStill() {
        val v = view(lat = 20.0, lon = 10.0, scale = 20.0)
        val fx = 300f
        val fy = 1500f
        val lonBefore = v.lon(fx, w)
        val latBefore = v.lat(fy, h)
        val z = v.zoomAround(2.5, fx, fy, w, h, max)
        assertEquals(50.0, z.scale, 1e-9)
        assertEquals(lonBefore, z.lon(fx, w), 1e-9)
        assertEquals(latBefore, z.lat(fy, h), 1e-9)
    }

    @Test
    fun zoomStaysBetweenTheWholeWorldAndTheLimit() {
        val v = view(scale = 12.0)
        assertEquals(max, v.zoomAround(1e9, w / 2, h / 2, w, h, max).scale, 1e-9)
        // The least scale is the world exactly as wide as the canvas.
        assertEquals(w / 360.0, v.zoomAround(1e-9, w / 2, h / 2, w, h, max).scale, 1e-9)
        assertEquals(w / 360.0, MapView.minScale(w), 1e-12)
    }

    @Test
    fun zoomingOutFromAnEdgeSlidesBackInsideTheWorld() {
        val edge = view(lat = 0.0, lon = 180.0 - w / 2.0 / 40.0, scale = 40.0)
        val out = edge.zoomAround(0.25, w - 1f, h / 2, w, h, max)
        assertTrue("east edge ${out.lon + w / 2.0 / out.scale}", out.lon + w / 2.0 / out.scale <= 180.0 + 1e-9)
    }

    @Test
    fun boundsAreWhatTheCanvasShowsInsideTheWorld() {
        val b = view(lat = 10.0, lon = 20.0, scale = 20.0).bounds(w, h)
        assertEquals(20.0 - 27.0, b.west, 1e-9)
        assertEquals(20.0 + 27.0, b.east, 1e-9)
        assertEquals(10.0 - 50.0, b.south, 1e-9)
        assertEquals(10.0 + 50.0, b.north, 1e-9)
        // A world that fits: the whole of it.
        val all = view(scale = 3.0).bounds(w, h)
        assertEquals(-180.0, all.west, 1e-9)
        assertEquals(180.0, all.east, 1e-9)
        assertEquals(-90.0, all.south, 1e-9)
        assertEquals(90.0, all.north, 1e-9)
    }

    @Test
    fun boundsContainWithAMarginInDegrees() {
        val b = GeoBounds(west = 10.0, south = 20.0, east = 30.0, north = 40.0)
        assertTrue(b.contains(lat = 25.0, lon = 15.0))
        assertTrue(!b.contains(lat = 25.0, lon = 35.0))
        assertTrue(!b.contains(lat = 45.0, lon = 15.0))
        assertTrue(b.expanded(5.0).contains(lat = 45.0, lon = 15.0))
        assertTrue(b.expanded(5.0).contains(lat = 25.0, lon = 5.0))
        assertTrue(!b.expanded(5.0).contains(lat = 25.0, lon = 4.9))
    }

    @Test
    fun fitShowsEveryPointWithPadding() {
        val b = GeoBounds(west = 68.0, south = 8.0, east = 97.0, north = 35.0) // India
        val v = MapView.fit(b, w, h, paddingPx = 100f, maxScale = max, maxFitScale = 1e6)
        assertEquals((68.0 + 97.0) / 2, v.lon, 1e-9)
        assertEquals((8.0 + 35.0) / 2, v.lat, 1e-9)
        val seen = v.bounds(w, h)
        assertTrue(seen.west < 68.0 && seen.east > 97.0 && seen.south < 8.0 && seen.north > 35.0)
        // The padding is kept on the tight axis: 29 degrees across 880 px.
        assertEquals(880.0 / 29.0, v.scale, 1e-9)
    }

    @Test
    fun fitToOnePlaceStopsAtTheFitLimit() {
        val one = GeoBounds(west = 75.7, south = 12.4, east = 75.7, north = 12.4)
        val v = MapView.fit(one, w, h, paddingPx = 100f, maxScale = max, maxFitScale = 60.0)
        assertEquals(60.0, v.scale, 1e-9)
        assertEquals(75.7, v.lon, 1e-9)
        assertEquals(12.4, v.lat, 1e-9)
    }

    @Test
    fun fitNeverGoesBelowTheWholeWorld() {
        val world = GeoBounds(west = -180.0, south = -90.0, east = 180.0, north = 90.0)
        val v = MapView.fit(world, w, h, paddingPx = 100f, maxScale = max, maxFitScale = 60.0)
        assertEquals(w / 360.0, v.scale, 1e-9)
        assertEquals(0.0, v.lon, 1e-9)
    }

    @Test
    fun interpolatingBetweenViewsIsSmoothInZoom() {
        val a = view(lat = 0.0, lon = 0.0, scale = 3.0)
        val b = view(lat = 40.0, lon = 80.0, scale = 300.0)
        assertEquals(a, MapView.between(a, b, 0.0))
        assertEquals(b, MapView.between(a, b, 1.0))
        val mid = MapView.between(a, b, 0.5)
        // Scale moves geometrically (the same zoom factor per step), the centre linearly.
        assertEquals(30.0, mid.scale, 1e-9)
        assertEquals(20.0, mid.lat, 1e-9)
        assertEquals(40.0, mid.lon, 1e-9)
    }
}

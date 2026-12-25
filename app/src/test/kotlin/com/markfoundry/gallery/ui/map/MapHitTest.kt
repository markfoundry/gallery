package com.markfoundry.gallery.ui.map

import com.markfoundry.gallery.domain.ClusterLevel
import com.markfoundry.gallery.domain.MapClusters
import com.markfoundry.gallery.domain.MapPoints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapHitTest {
    private val w = 1080f
    private val h = 2000f
    private val view = MapView(lat = 20.0, lon = 20.0, scale = 3.0)

    // Delhi and Gurgaon (20 km apart), Sydney, Reykjavik.
    private val clusters = MapClusters(
        MapPoints(longArrayOf(1, 2, 3, 4), floatArrayOf(28.61f, 28.46f, -33.87f, 64.15f), floatArrayOf(77.21f, 77.03f, 151.21f, -21.94f)),
    )

    private fun tapOn(level: ClusterLevel, cluster: Int, slopPx: Float = 10f): Int =
        MapHit.at(level, view, w, h, view.x(level.lon[cluster].toDouble(), w).toFloat(), view.y(level.lat[cluster].toDouble(), h).toFloat(), slopPx, 60f) { 20f }

    @Test
    fun aTapOnADotFindsItsCluster() {
        val level = clusters.level(3) // 45 degree cells: Delhi and Gurgaon are one cluster, three in all
        assertEquals(3, level.size)
        for (i in 0 until level.size) assertEquals("cluster $i", i, tapOn(level, i))
    }

    @Test
    fun aTapStillFindsEveryClusterAfterTheLevelChanged() {
        // The first level has three clusters, the next four. Whatever a tap handler kept from the first must not decide
        // what the second can find: the last cluster of the bigger level is the one that used to be missed.
        val coarse = clusters.level(3)
        val fine = clusters.level(12)
        assertTrue(fine.size > coarse.size)
        assertEquals(coarse.size - 1, tapOn(coarse, coarse.size - 1))
        for (i in 0 until fine.size) assertEquals("cluster $i", i, tapOn(fine, i))
        // And back to the smaller one.
        assertEquals(0, tapOn(coarse, 0))
    }

    @Test
    fun aTapOnEmptyMapOrBeforeAnythingIsBuiltFindsNothing() {
        val level = clusters.level(3)
        assertEquals(-1, MapHit.at(level, view, w, h, 5f, 5f, 10f, 60f) { 20f })
        assertEquals(-1, MapHit.at(null, view, w, h, 500f, 500f, 10f, 60f) { 20f })
        assertEquals(-1, MapHit.at(level, null, w, h, 500f, 500f, 10f, 60f) { 20f })
        assertEquals(-1, MapHit.at(MapClusters(MapPoints.EMPTY).level(3), view, w, h, 500f, 500f, 10f, 60f) { 20f })
    }

    @Test
    fun theSlopWidensADotButNotPastIt() {
        val level = clusters.level(3)
        val i = 0
        val x = view.x(level.lon[i].toDouble(), w).toFloat()
        val y = view.y(level.lat[i].toDouble(), h).toFloat()
        // The dot is 20 px; 25 px away is a miss with 4 px of slop and a hit with 10.
        assertEquals(-1, MapHit.at(level, view, w, h, x + 25f, y, 4f, 60f) { 20f })
        assertEquals(i, MapHit.at(level, view, w, h, x + 25f, y, 10f, 60f) { 20f })
    }
}

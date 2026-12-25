package com.markfoundry.gallery.ui.map

import com.markfoundry.gallery.domain.ClusterLevel
import com.markfoundry.gallery.domain.MapClusters
import com.markfoundry.gallery.domain.MapPoints
import com.markfoundry.gallery.domain.MapSummary
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapDotsTest {
    @Test
    fun dotSizeGrowsWithTheLogOfTheCount() {
        val r = { count: Int -> MapDots.radius(count, maxCount = 1000, minPx = 10f, maxPx = 40f) }
        assertEquals(10f, r(1), 1e-4f)
        assertEquals(40f, r(1000), 1e-4f)
        // A hundred is two thirds of the way up the log scale: 10 + 30 * log(100) / log(1000) = 30.
        assertEquals(30f, r(100), 1e-3f)
        var last = 0f
        for (c in listOf(1, 2, 3, 5, 10, 50, 200, 999, 1000)) {
            assertTrue("count $c", r(c) >= last)
            last = r(c)
        }
        // Past the biggest (a stale count) it stays at the limit; nothing below one is smaller than one.
        assertEquals(40f, r(5000), 1e-4f)
        assertEquals(10f, r(0), 1e-4f)
    }

    @Test
    fun smallLibrariesStillGrowDotsOutOfASingleton() {
        // With a biggest cluster of 3 the scale is relative to eight, so a pair is not already full size.
        val two = MapDots.radius(2, maxCount = 3, minPx = 10f, maxPx = 40f)
        val three = MapDots.radius(3, maxCount = 3, minPx = 10f, maxPx = 40f)
        assertTrue(two > 10f && three > two && three < 40f)
        assertEquals(10f, MapDots.radius(1, 1, 10f, 40f), 1e-4f)
    }

    @Test
    fun labelsAreShortAndAbsentForOnePhoto() {
        assertEquals("", MapDots.label(1))
        assertEquals("", MapDots.label(0))
        assertEquals("2", MapDots.label(2))
        assertEquals("999", MapDots.label(999))
        assertEquals("1k", MapDots.label(1000))
        assertEquals("1.2k", MapDots.label(1234))
        assertEquals("9.9k", MapDots.label(9949))
        assertEquals("10k", MapDots.label(9999))
        assertEquals("48k", MapDots.label(48_123))
        assertEquals("120k", MapDots.label(120_400))
    }

    private fun level(vararg p: Triple<Double, Double, Int>): ClusterLevel {
        // One photo per entry; `Int` repeats the entry that many times at the same place so clusters have counts.
        val lat = ArrayList<Float>()
        val lon = ArrayList<Float>()
        for ((la, lo, n) in p) repeat(n) { lat += la.toFloat(); lon += lo.toFloat() }
        val pts = MapPoints(LongArray(lat.size) { it + 1L }, lat.toFloatArray(), lon.toFloatArray())
        return MapClusters(pts).level(12)
    }

    @Test
    fun aTapHitsTheDotItLandsOnOrJustOutsideItsEdge() {
        val w = 1000f
        val h = 1000f
        val view = MapView(lat = 0.0, lon = 0.0, scale = 100.0)
        val lv = level(Triple(0.0, 0.0, 5), Triple(0.0, 1.0, 1))
        val idx = IntArray(lv.size) { it }
        val radius = { i: Int -> if (lv.count[i] > 1) 30f else 12f }
        val big = (0 until lv.size).first { lv.count[it] == 5 }
        val small = (0 until lv.size).first { lv.count[it] == 1 }
        // Centre of the big one is the canvas centre; the small one is 100 px to the right.
        assertEquals(big, MapHit.nearest(lv, idx, lv.size, view, w, h, 500f, 500f, slopPx = 8f, radiusOf = radius))
        assertEquals(big, MapHit.nearest(lv, idx, lv.size, view, w, h, 500f + 36f, 500f, slopPx = 8f, radiusOf = radius))
        assertEquals(-1, MapHit.nearest(lv, idx, lv.size, view, w, h, 500f + 50f, 500f, slopPx = 8f, radiusOf = radius))
        assertEquals(small, MapHit.nearest(lv, idx, lv.size, view, w, h, 600f, 510f, slopPx = 8f, radiusOf = radius))
        assertEquals(-1, MapHit.nearest(lv, idx, 0, view, w, h, 500f, 500f, slopPx = 8f, radiusOf = radius))
    }

    @Test
    fun overlappingDotsGoToTheNearestCentre() {
        val w = 1000f
        val h = 1000f
        val view = MapView(0.0, 0.0, 100.0)
        val lv = level(Triple(0.0, 0.0, 3), Triple(0.0, 0.3, 3))
        val idx = IntArray(lv.size) { it }
        val radius = { _: Int -> 40f }
        val left = (0 until lv.size).minBy { lv.lon[it] }
        val right = (0 until lv.size).maxBy { lv.lon[it] }
        // 30 px apart, both 40 px wide: a tap at 10 px from the left centre is in both, and closer to the left.
        assertEquals(left, MapHit.nearest(lv, idx, lv.size, view, w, h, 510f, 500f, 0f, radius))
        assertEquals(right, MapHit.nearest(lv, idx, lv.size, view, w, h, 525f, 500f, 0f, radius))
    }

    @Test
    fun coordinatesAreRoundedToATenthOfADegree() {
        assertEquals("12.4° N, 75.7° E", MapText.coordinates(12.4244, 75.7382))
        assertEquals("33.9° S, 151.2° E", MapText.coordinates(-33.87, 151.21))
        assertEquals("64.1° N, 21.9° W", MapText.coordinates(64.13, -21.94))
        assertEquals("0.0° N, 0.0° E", MapText.coordinates(0.0, 0.0))
        // Never "-0.0": a point a hair south of the equator rounds to zero and reads as north.
        assertEquals("0.0° N, 0.0° E", MapText.coordinates(-0.01, -0.02))
        assertEquals("90.0° N, 180.0° E", MapText.coordinates(90.0, 180.0))
    }

    @Test
    fun countsReadAsPhotos() {
        assertEquals("1 photo", MapText.photos(1, Locale.US))
        assertEquals("2 photos", MapText.photos(2, Locale.US))
        assertEquals("1,204 photos", MapText.photos(1204, Locale.US))
        assertEquals("0 photos", MapText.photos(0, Locale.US))
    }

    @Test
    fun theDateRangeSaysMonthsAndSkipsUndatedPhotos() {
        val zone = ZoneId.of("UTC")
        fun ms(y: Int, m: Int, d: Int) = java.time.LocalDate.of(y, m, d).atStartOfDay(zone).toInstant().toEpochMilli()
        assertEquals("Mar 2024", MapText.dateRange(listOf(ms(2024, 3, 2), ms(2024, 3, 28)), zone, Locale.US))
        assertEquals("Mar 2024 to Jun 2025", MapText.dateRange(listOf(ms(2025, 6, 1), ms(2024, 3, 2), ms(2024, 9, 9)), zone, Locale.US))
        assertEquals("Mar 2024", MapText.dateRange(listOf(0L, ms(2024, 3, 2)), zone, Locale.US))
        assertNull(MapText.dateRange(listOf(0L, 0L), zone, Locale.US))
        assertNull(MapText.dateRange(emptyList(), zone, Locale.US))
    }

    @Test
    fun theLibraryCardSaysWhatTheMapHasWithoutClaimingMore() {
        val none = MapSummary(total = 10, located = 0, unlocated = 10, unread = 0)
        val some = MapSummary(total = 10, located = 1204, unlocated = 6, unread = 0)
        val busy = MapSummary(total = 10, located = 0, unlocated = 2, unread = 8)
        assertEquals("Where your photos were taken", MapText.libraryStatus(null, canRead = true, Locale.US))
        assertEquals("Allow photo locations to see them here", MapText.libraryStatus(some, canRead = false, Locale.US))
        assertEquals("1,204 photos with a place", MapText.libraryStatus(some, canRead = true, Locale.US))
        assertEquals("Reading places", MapText.libraryStatus(busy, canRead = true, Locale.US))
        assertEquals("No photo has a place yet", MapText.libraryStatus(none, canRead = true, Locale.US))
        assertEquals("1 photo with a place", MapText.libraryStatus(some.copy(located = 1), canRead = true, Locale.US))
    }
}

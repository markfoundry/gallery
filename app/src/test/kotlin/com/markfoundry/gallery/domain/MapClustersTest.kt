package com.markfoundry.gallery.domain

import com.markfoundry.gallery.bestMeanMs
import com.markfoundry.gallery.bestTimeMs
import com.markfoundry.gallery.testItem
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MapClustersTest {
    private fun points(vararg p: Triple<Long, Double, Double>) =
        MapPoints(LongArray(p.size) { p[it].first }, FloatArray(p.size) { p[it].second.toFloat() }, FloatArray(p.size) { p[it].third.toFloat() })

    private val delhi = Triple(1L, 28.61, 77.21)
    private val gurgaon = Triple(2L, 28.46, 77.03)
    private val sydney = Triple(3L, -33.87, 151.21)
    private val reykjavik = Triple(4L, 64.15, -21.94)

    private fun totalOf(level: ClusterLevel) = (0 until level.size).sumOf { level.count[it] }

    @Test
    fun neighboursMergeWhenZoomedOutAndSeparateWhenZoomedIn() {
        val c = MapClusters(points(delhi, gurgaon, sydney))
        // 45 degree cells (level 3): Delhi and Gurgaon share one, Sydney is alone.
        val coarse = c.level(3)
        assertEquals(2, coarse.size)
        assertEquals(listOf(1, 2), (0 until coarse.size).map { coarse.count[it] }.sorted())
        // 0.0879 degree cells (level 12), about 10 km: Delhi and Gurgaon are 20 km apart.
        val fine = c.level(12)
        assertEquals(3, fine.size)
        assertEquals(listOf(1, 1, 1), (0 until fine.size).map { fine.count[it] })
    }

    @Test
    fun noPhotoIsLostAtAnyZoom() {
        val rnd = Random(7)
        val n = 5_000
        val p = MapPoints(LongArray(n) { it + 1L }, FloatArray(n) { (rnd.nextDouble() * 180 - 90).toFloat() }, FloatArray(n) { (rnd.nextDouble() * 360 - 180).toFloat() })
        val c = MapClusters(p)
        var previous = Int.MAX_VALUE
        for (z in MapClusters.MAX_LEVEL downTo 0) {
            val level = c.level(z)
            assertEquals("level $z", n, totalOf(level))
            assertTrue("clusters only merge as the view zooms out: level $z has ${level.size} after $previous", level.size <= previous)
            previous = level.size
        }
        // The whole world is one cell.
        assertEquals(1, c.level(0).size)
    }

    @Test
    fun aPhotosPlaceFindsTheClusterThatHoldsItAtEveryZoom() {
        val rnd = Random(11)
        val n = 3_000
        val p = MapPoints(LongArray(n) { it + 1L }, FloatArray(n) { (rnd.nextDouble() * 180 - 90).toFloat() }, FloatArray(n) { (rnd.nextDouble() * 360 - 180).toFloat() })
        val c = MapClusters(p)
        for (z in 0..MapClusters.MAX_LEVEL) {
            val level = c.level(z)
            for (i in 0 until n step 7) {
                val found = level.indexAt(p.lat[i], p.lon[i])
                assertTrue("photo $i at level $z", found >= 0)
                assertTrue("photo $i is a member of the cluster found at level $z", level.members(found).contains(p.ids[i]))
            }
        }
    }

    @Test
    fun aPhotoAtAPoleOrOnTheDateLineIsFoundInItsOwnCluster() {
        // The corners of the world are the cells most likely to be off by one: each photo must still find the cluster holding it.
        val corners = points(Triple(1L, 90.0, 180.0), Triple(2L, -90.0, -180.0), Triple(3L, 90.0, -180.0), Triple(4L, -90.0, 180.0))
        val c = MapClusters(corners)
        for (z in 0..MapClusters.MAX_LEVEL) {
            val level = c.level(z)
            for (i in 0 until corners.size) {
                val found = level.indexAt(corners.lat[i], corners.lon[i])
                assertTrue("photo ${corners.ids[i]} at level $z", found >= 0)
                assertTrue("photo ${corners.ids[i]} is in the cluster found at level $z", level.members(found).contains(corners.ids[i]))
            }
        }
    }

    @Test
    fun aPlaceWithNoPhotoInItsCellFindsNoCluster() {
        val level = MapClusters(points(delhi, sydney)).level(12)
        // Reykjavik's cell holds none, and neither does the one a cell north of Delhi's.
        assertEquals(-1, level.indexAt(reykjavik.second.toFloat(), reykjavik.third.toFloat()))
        assertEquals(-1, level.indexAt(delhi.second.toFloat() + 0.2f, delhi.third.toFloat()))
        // The poles and the antimeridian are cells like any other: no throw, no wrap.
        assertEquals(-1, level.indexAt(90f, 180f))
        assertEquals(-1, level.indexAt(-90f, -180f))
        assertEquals(-1, MapClusters(MapPoints.EMPTY).level(5).indexAt(10f, 10f))
    }

    @Test
    fun aClusterIsFoundFromAnyPlaceInItsCell() {
        val c = MapClusters(points(delhi, gurgaon)).level(3)
        // Delhi and Gurgaon share a 45 degree cell: a place near neither, in that cell, still finds it.
        assertEquals(0, c.indexAt(30f, 80f))
        assertEquals(c.indexAt(delhi.second.toFloat(), delhi.third.toFloat()), c.indexAt(gurgaon.second.toFloat(), gurgaon.third.toFloat()))
    }

    @Test
    fun aClusterSitsAtTheMeanOfItsPhotos() {
        val c = MapClusters(points(delhi, gurgaon)).level(3)
        assertEquals(1, c.size)
        assertEquals((28.61 + 28.46) / 2, c.lat[0].toDouble(), 1e-4)
        assertEquals((77.21 + 77.03) / 2, c.lon[0].toDouble(), 1e-4)
        assertEquals(2, c.count[0])
        assertEquals(2, c.maxCount)
    }

    @Test
    fun membersOfEveryClusterAreEveryPhotoOnce() {
        val c = MapClusters(points(delhi, gurgaon, sydney, reykjavik))
        val level = c.level(3)
        val seen = ArrayList<Long>()
        for (i in 0 until level.size) {
            val ids = level.members(i)
            assertEquals(level.count[i], ids.size)
            seen += ids.toList()
        }
        assertEquals(listOf(1L, 2L, 3L, 4L), seen.sorted())
        // The cluster that holds Delhi holds Gurgaon and nothing else.
        val withDelhi = (0 until level.size).first { 1L in level.members(it).toList() }
        assertEquals(setOf(1L, 2L), level.members(withDelhi).toSet())
    }

    @Test
    fun aClusterIsFoundAgainByItsCellAfterAReload() {
        val level = MapClusters(points(delhi, gurgaon, sydney)).level(3)
        val delhiCluster = (0 until level.size).first { 1L in level.members(it).toList() }
        val key = level.keyOf(delhiCluster)
        // A rebuilt library (another instance, the photos in another order) finds the same cell.
        val again = MapClusters(points(sydney, gurgaon, delhi, reykjavik)).level(3)
        val found = again.indexOfKey(key)
        assertEquals(setOf(1L, 2L), again.members(found).toSet())
        assertEquals(-1, again.indexOfKey(key + 1_000_000))
        assertEquals(-1, MapClusters(MapPoints.EMPTY).level(3).indexOfKey(key))
    }

    @Test
    fun aClusterKnowsTheBoxAroundItsOwnPhotos() {
        val level = MapClusters(points(delhi, gurgaon, sydney)).level(3)
        val withDelhi = (0 until level.size).first { 1L in level.members(it).toList() }
        val box = level.bounds(withDelhi)
        assertEquals(77.03, box.west, 1e-4)
        assertEquals(77.21, box.east, 1e-4)
        assertEquals(28.46, box.south, 1e-4)
        assertEquals(28.61, box.north, 1e-4)
        // One photo: a box of no size, which the map treats as "one place".
        val alone = (0 until level.size).first { 3L in level.members(it).toList() }
        val one = level.bounds(alone)
        assertEquals(one.west, one.east, 0.0)
        assertEquals(one.south, one.north, 0.0)
    }

    @Test
    fun theWorldsEdgesAreInsideTheGrid() {
        val c = MapClusters(points(Triple(1, 90.0, 180.0), Triple(2, -90.0, -180.0), Triple(3, 90.0, -180.0), Triple(4, -90.0, 180.0)))
        for (z in 0..MapClusters.MAX_LEVEL) assertEquals("level $z", 4, totalOf(c.level(z)))
        // Opposite corners never share a cluster except in one cell for the whole world.
        assertEquals(4, c.level(MapClusters.MAX_LEVEL).size)
        // Either side of the antimeridian is a different cell (no wrapping).
        val near = MapClusters(points(Triple(1, 0.0, 179.99), Triple(2, 0.0, -179.99)))
        assertEquals(2, near.level(4).size)
    }

    @Test
    fun noPlacesMeansNoClusters() {
        val c = MapClusters(MapPoints.EMPTY)
        for (z in 0..MapClusters.MAX_LEVEL) {
            assertEquals(0, c.level(z).size)
            assertEquals(0, c.level(z).maxCount)
        }
        assertEquals(null, MapPoints.EMPTY.bounds())
    }

    @Test
    fun theLevelFollowsTheScaleAboutOneCellPerTarget() {
        // 3 px a degree with 150 px cells: 360 * 3 / 150 = 7.2, so 2^3 = 8 columns of 45 degrees (135 px).
        assertEquals(3, MapClusters.levelFor(scalePxPerDeg = 3.0, targetPx = 150f))
        // Twice the scale is one level deeper, and never past the limits.
        assertEquals(4, MapClusters.levelFor(6.0, 150f))
        assertEquals(0, MapClusters.levelFor(0.001, 150f))
        assertEquals(MapClusters.MAX_LEVEL, MapClusters.levelFor(1e9, 150f))
        var last = -1
        var scale = 1.0
        while (scale < 10_000) {
            val z = MapClusters.levelFor(scale, 150f)
            assertTrue("never goes back as the scale grows", z >= last)
            last = z
            scale *= 1.1
        }
        assertEquals(360.0, MapClusters.cellDeg(0), 1e-12)
        assertEquals(45.0, MapClusters.cellDeg(3), 1e-12)
    }

    @Test
    fun clustersInABoxWithAMargin() {
        val level = MapClusters(points(delhi, gurgaon, sydney, reykjavik)).level(12)
        val out = IntArray(level.size)
        // Around India: Delhi and Gurgaon, not Sydney or Reykjavik.
        val india = GeoBounds(west = 68.0, south = 8.0, east = 97.0, north = 35.0)
        val n = level.inBounds(india, marginDeg = 0.0, out)
        assertEquals(setOf(1L, 2L), (0 until n).flatMap { level.members(out[it]).toList() }.toSet())
        // A cluster just outside the box shows when the margin takes it in (its dot overlaps the edge).
        val narrow = GeoBounds(west = 77.5, south = 28.0, east = 80.0, north = 29.0)
        assertEquals(0, level.inBounds(narrow, 0.0, out).let { m -> (0 until m).count { level.members(out[it]).contains(2L) } })
        assertEquals(1, level.inBounds(narrow, 0.6, out).let { m -> (0 until m).count { level.members(out[it]).contains(2L) } })
    }

    @Test
    fun samePlacesInAnotherOrderAreTheSameFingerprint() {
        val a = points(delhi, gurgaon, sydney)
        val b = points(sydney, delhi, gurgaon)
        assertEquals(a.fingerprint, b.fingerprint)
        assertNotEquals(a.fingerprint, points(delhi, gurgaon).fingerprint)
        // One photo moved a little (its place was edited): a different set.
        assertNotEquals(a.fingerprint, points(delhi, gurgaon, Triple(3L, -33.87, 151.26)).fingerprint)
        assertNotEquals(MapPoints.EMPTY.fingerprint, a.fingerprint)
    }

    @Test
    fun aLibraryChangeThatMovesNothingKeepsTheClusters() {
        val c = MapClusters(points(delhi, gurgaon))
        val level = c.level(5)
        assertSame(c, c.withPoints(points(gurgaon, delhi)))
        val grown = c.withPoints(points(delhi, gurgaon, sydney))
        assertNotSame(c, grown)
        assertEquals(3, totalOf(grown.level(5)))
        assertEquals(2, totalOf(level))
    }

    @Test
    fun levelsAreBuiltOnceAndReused() {
        val c = MapClusters(points(delhi, gurgaon, sydney))
        assertSame(c.level(6), c.level(6))
        assertSame(c.level(MapClusters.MAX_LEVEL + 10), c.level(MapClusters.MAX_LEVEL))
        assertSame(c.level(-3), c.level(0))
    }

    @Test
    fun fiftyThousandPhotosCluster() {
        val rnd = Random(11)
        // Twelve places with a tight spread plus scattered ones, like a library with some travel in it.
        val hubs = List(12) { doubleArrayOf(rnd.nextDouble() * 120 - 50, rnd.nextDouble() * 300 - 150) }
        val n = 50_000
        val lat = FloatArray(n)
        val lon = FloatArray(n)
        for (i in 0 until n) {
            if (i % 10 == 0) {
                lat[i] = (rnd.nextDouble() * 160 - 80).toFloat()
                lon[i] = (rnd.nextDouble() * 360 - 180).toFloat()
            } else {
                val h = hubs[rnd.nextInt(hubs.size)]
                lat[i] = (h[0] + rnd.nextGaussian() * 0.2).toFloat().coerceIn(-90f, 90f)
                lon[i] = (h[1] + rnd.nextGaussian() * 0.2).toFloat().coerceIn(-180f, 180f)
            }
        }
        val points = MapPoints(LongArray(n) { it + 1L }, lat, lon)
        // Budgets (MapPerf.kt says how they are set). Measured on the development machine: 3 to 7 ms to build one level
        // of 50k photos, 77 ms for all sixteen; a level is built off the main thread the first time a zoom needs it.
        val oneLevelMs = (0..MapClusters.MAX_LEVEL).maxOf { z -> bestTimeMs { MapClusters(points).level(z) } }
        assertTrue("one level of 50k photos took up to $oneLevelMs ms", oneLevelMs < 100)
        val allMs = bestTimeMs { val c = MapClusters(points); for (z in 0..MapClusters.MAX_LEVEL) assertEquals(n, totalOf(c.level(z))) }
        assertTrue("all ${MapClusters.MAX_LEVEL + 1} levels of 50k photos took $allMs ms", allMs < 600)

        val c = MapClusters(points)
        // A tap on a big cluster reads its photos without scanning the library again (measured 0.02 ms for 3,800 photos).
        val level = c.level(6)
        val biggest = (0 until level.size).maxBy { level.count[it] }
        val membersMs = bestMeanMs { assertEquals(level.count[biggest], level.members(biggest).size) }
        assertTrue("members took $membersMs ms", membersMs < 1.0)

        // What every frame asks: the clusters on screen, from the cell rows the view touches (measured 0.01 ms for 146 of
        // 1,734 clusters; a quarter of a millisecond would already be a sixtieth of a frame on a phone).
        val out = IntArray(level.size)
        var inView = 0
        val cullMs = bestMeanMs { inView = level.inBounds(GeoBounds(-30.0, -20.0, 60.0, 40.0), 1.0, out) }
        assertTrue("a viewport query found $inView clusters in $cullMs ms", inView > 0 && cullMs < 0.25)
    }

    @Test
    fun theBuilderSplitsLocatedFromThePhotosThatHaveNoPlace() {
        val items = listOf(
            testItem(1), // at Delhi
            testItem(2), // read, no GPS in the file
            testItem(3), // not read yet
            testItem(4, isVideo = true), // videos are not read
            testItem(5), // at Sydney
            testItem(6, isVideo = true), // a video that has a place in the index anyway
        )
        val where = mapOf(1L to GeoPoint(28.61, 77.21), 5L to GeoPoint(-33.87, 151.21), 6L to GeoPoint(1.0, 2.0))
        val read = setOf(1L, 2L, 5L)
        val built = MapPoints.of(items, locate = { where[it.id] }, known = { it.id in read })
        assertEquals(listOf(1L, 5L, 6L), built.points.ids.toList())
        assertEquals(MapSummary(total = 6, located = 3, unlocated = 2, unread = 1), built.summary)
        // The list behind the "no location" count is those two: the photo read without GPS and the video, not the unread one.
        assertEquals(listOf(2L, 4L), built.unlocated.map { it.id })
        assertEquals(28.61f, built.points.lat[0], 1e-4f)
        assertEquals(151.21f, built.points.lon[1], 1e-4f)
    }

    @Test
    fun theCountsAddUpForAnyMixOfItemsAndTheNoLocationListIsTheCountOfThem() {
        val rnd = Random(3)
        repeat(20) { round ->
            val items = List(200) { testItem(it + 1L, isVideo = rnd.nextInt(4) == 0) }
            val where = items.filter { rnd.nextInt(3) == 0 }.associate { it.id to GeoPoint(rnd.nextDouble() * 100 - 50, rnd.nextDouble() * 300 - 150) }
            val read = items.filter { rnd.nextInt(2) == 0 }.map { it.id }.toSet() + where.keys
            val built = MapPoints.of(items, locate = { where[it.id] }, known = { it.id in read })
            val s = built.summary
            assertEquals("round $round", items.size, s.total)
            assertEquals("round $round", s.total, s.located + s.unlocated + s.unread)
            assertEquals("round $round", where.size, s.located)
            // One rule for the chip and the page: what the page lists is exactly what the chip counts, and none of it has a place.
            assertEquals("round $round", s.unlocated, built.unlocated.size)
            assertTrue(built.unlocated.none { it.id in where })
            assertTrue("round $round: an unread photo is on no list", built.unlocated.all { it.isVideo || it.id in read })
            assertEquals("round $round", s.unread, items.count { !it.isVideo && it.id !in read && it.id !in where })
        }
    }

    @Test
    fun theSummarySaysWhenThereIsNothingToShow() {
        assertTrue(MapSummary(10, 0, 4, 6).reading)
        assertTrue(!MapSummary(10, 0, 10, 0).reading)
        val none = MapPoints.of(emptyList(), { null }, { true })
        assertEquals(MapSummary(0, 0, 0, 0), none.summary)
        assertTrue(none.unlocated.isEmpty())
    }

    @Test
    fun theBoxAroundAllPlacesIsTight() {
        val b = points(delhi, sydney, reykjavik).bounds()!!
        assertEquals(-21.94, b.west, 1e-4)
        assertEquals(151.21, b.east, 1e-4)
        assertEquals(-33.87, b.south, 1e-4)
        assertEquals(64.15, b.north, 1e-4)
    }

    @Test
    fun aLevelBeingBuiltDoesNotHoldUpAskingForAnother() {
        // The screen asks for a level off the main thread while another part of it may ask for a different one: one
        // slow build must not make the other wait behind it.
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val c = MapClusters(points(delhi, gurgaon, sydney)) { z ->
            if (z == 5) {
                entered.countDown()
                release.await()
            }
        }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val slow = pool.submit<ClusterLevel> { c.level(5) }
            assertTrue("the slow build started", entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val other = pool.submit<ClusterLevel> { c.level(6) }
            // With the build under a lock this waits for it, and the build waits for this test: a timeout.
            assertEquals(6, other.get(5, java.util.concurrent.TimeUnit.SECONDS).z)
            release.countDown()
            assertEquals(5, slow.get(5, java.util.concurrent.TimeUnit.SECONDS).z)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun threadsAskingTogetherAllGetTheOneLevel() {
        val c = MapClusters(points(delhi, gurgaon, sydney, reykjavik))
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            val start = java.util.concurrent.CountDownLatch(1)
            val got = List(8) { pool.submit<ClusterLevel> { start.await(); c.level(9) } }
            start.countDown()
            val levels = got.map { it.get(10, java.util.concurrent.TimeUnit.SECONDS) }
            assertTrue("every caller sees the level that is kept", levels.all { it === levels[0] })
            assertSame(levels[0], c.level(9))
        } finally {
            pool.shutdownNow()
        }
    }
}

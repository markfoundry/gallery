package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * The Map screen's data (docs/MAP.md): which photos have a place, and how they group at each zoom. Pure Kotlin, no
 * Android: the screen builds this off the main thread and only reads finished arrays while it draws.
 */

/** A box on the globe in degrees. */
data class GeoBounds(val west: Double, val south: Double, val east: Double, val north: Double) {
    fun contains(lat: Double, lon: Double): Boolean = lat in south..north && lon in west..east

    /** Every side moved out by [deg] degrees. */
    fun expanded(deg: Double): GeoBounds = GeoBounds(west - deg, south - deg, east + deg, north + deg)
}

/**
 * How many of the library's items the map has an answer for. [located] have a place and are on the map; [unlocated]
 * have none (a photo with no GPS in it, or a video: videos are not read, docs/places.md); [unread] are photos the place
 * index has not reached yet. The three add up to [total], so no item is ever missing from the counts.
 */
data class MapSummary(val total: Int, val located: Int, val unlocated: Int, val unread: Int) {
    /** The place index is still working through photos. */
    val reading: Boolean get() = unread > 0
}

/**
 * [points] and the [summary] of the items they came from, and the [unlocated] items themselves: the list behind the
 * summary's `unlocated` count, so the number a person is shown and the page it opens cannot disagree.
 */
class MapBuild(val points: MapPoints, val summary: MapSummary, val unlocated: List<MediaItem>)

/**
 * The photos that have a place, as parallel arrays (no object per photo: a 50k library is 600 KB here). [fingerprint]
 * is the same for the same photos at the same places in any order, so a library reload that moved nothing is cheap to
 * recognise.
 */
class MapPoints(val ids: LongArray, val lat: FloatArray, val lon: FloatArray) {
    val size: Int get() = ids.size

    val fingerprint: Long = run {
        var h = 0L
        for (i in ids.indices) {
            val place = (java.lang.Float.floatToIntBits(lat[i]).toLong() shl 32) or (java.lang.Float.floatToIntBits(lon[i]).toLong() and 0xffffffffL)
            h += mix(ids[i] * GOLDEN + place)
        }
        h
    }

    /** The smallest box holding every place, or null when there are none. */
    fun bounds(): GeoBounds? {
        if (size == 0) return null
        var west = Float.MAX_VALUE
        var east = -Float.MAX_VALUE
        var south = Float.MAX_VALUE
        var north = -Float.MAX_VALUE
        for (i in 0 until size) {
            west = minOf(west, lon[i])
            east = maxOf(east, lon[i])
            south = minOf(south, lat[i])
            north = maxOf(north, lat[i])
        }
        return GeoBounds(west.toDouble(), south.toDouble(), east.toDouble(), north.toDouble())
    }

    companion object {
        val EMPTY = MapPoints(LongArray(0), FloatArray(0), FloatArray(0))

        private const val GOLDEN = -7046029254386353131L

        /** SplitMix64's finalizer: spreads a value so that a sum of them is a fair fingerprint of a set. */
        private fun mix(value: Long): Long {
            var z = value
            z = (z xor (z ushr 30)) * -4658895280553007687L
            z = (z xor (z ushr 27)) * -7723592293110705685L
            return z xor (z ushr 31)
        }

        /**
         * The map's view of [items]: every item with a [locate]d place in item order, and the counts of the rest. A
         * photo that is not [known] to the place index and has no place yet is "unread" (the index reads photos, never
         * videos, so a video without a place is "unlocated"). The unlocated ones are kept, in item order: a video, or a
         * photo the index has read and found no place in.
         */
        fun of(items: List<MediaItem>, locate: (MediaItem) -> GeoPoint?, known: (MediaItem) -> Boolean): MapBuild {
            val ids = LongArray(items.size)
            val lat = FloatArray(items.size)
            val lon = FloatArray(items.size)
            var located = 0
            var unread = 0
            val unlocated = ArrayList<MediaItem>()
            for (item in items) {
                val place = locate(item)
                when {
                    place != null -> {
                        ids[located] = item.id
                        lat[located] = place.lat.toFloat()
                        lon[located] = place.lon.toFloat()
                        located++
                    }
                    !item.isVideo && !known(item) -> unread++
                    else -> unlocated += item
                }
            }
            val points = if (located == 0) EMPTY else MapPoints(ids.copyOf(located), lat.copyOf(located), lon.copyOf(located))
            return MapBuild(points, MapSummary(items.size, located, unlocated.size, unread), unlocated)
        }
    }
}

/**
 * One zoom of the map: the photos grouped by the cells of a world grid, a cluster each. Clusters are in cell order
 * (south to north, west to east: a cell's number is its row from the south pole times the columns, plus its column). [lat] and [lon] are where a cluster is drawn, the mean of its photos; [count] how many
 * there are. [members] gives a cluster's photo ids without scanning the library.
 */
class ClusterLevel internal constructor(
    val z: Int,
    val cellDeg: Double,
    private val cols: Long,
    private val keys: LongArray,
    val lat: FloatArray,
    val lon: FloatArray,
    val count: IntArray,
    private val start: IntArray,
    private val order: IntArray,
    private val ids: LongArray,
    private val points: MapPoints,
) {
    val size: Int get() = keys.size

    /** The biggest cluster's count: dot sizes are relative to it. 0 when there are no clusters. */
    val maxCount: Int = count.maxOrNull() ?: 0

    /** A cluster's cell number: stable while the photos in it stay (the library can be reloaded), unlike its index. */
    fun keyOf(cluster: Int): Long = keys[cluster]

    /** The cluster in cell [key], or -1 when that cell holds no photo now. */
    fun indexOfKey(key: Long): Int = lowerBound(key).takeIf { it < keys.size && keys[it] == key } ?: -1

    /** The cluster a photo at [lat], [lon] is in (the cell it would be grouped into), or -1 when that cell holds no photo now. */
    fun indexAt(lat: Float, lon: Float): Int = indexOfKey(cellKey(lat, lon, cellDeg, cols))

    /** The smallest box holding the photos of [cluster]. */
    fun bounds(cluster: Int): GeoBounds {
        var west = Float.MAX_VALUE
        var east = -Float.MAX_VALUE
        var south = Float.MAX_VALUE
        var north = -Float.MAX_VALUE
        for (j in start[cluster] until start[cluster + 1]) {
            val i = order[j]
            west = minOf(west, points.lon[i])
            east = maxOf(east, points.lon[i])
            south = minOf(south, points.lat[i])
            north = maxOf(north, points.lat[i])
        }
        return GeoBounds(west.toDouble(), south.toDouble(), east.toDouble(), north.toDouble())
    }

    fun members(cluster: Int): LongArray = LongArray(start[cluster + 1] - start[cluster]) { ids[order[start[cluster] + it]] }

    /**
     * Writes into [out] the indexes of the clusters drawn inside [box] grown by [marginDeg] (a dot that is half out of
     * the screen still shows), and returns how many. Only the cell rows the box touches are looked at.
     */
    fun inBounds(box: GeoBounds, marginDeg: Double, out: IntArray): Int {
        if (size == 0) return 0
        val wide = box.expanded(marginDeg)
        val rows = max(1L, cols / 2)
        val first = floor((wide.south + 90.0) / cellDeg).toLong().coerceIn(0L, rows - 1)
        val last = floor((wide.north + 90.0) / cellDeg).toLong().coerceIn(0L, rows - 1)
        var i = lowerBound(first * cols)
        val end = lowerBound((last + 1) * cols)
        var n = 0
        while (i < end && n < out.size) {
            if (wide.contains(lat[i].toDouble(), lon[i].toDouble())) out[n++] = i
            i++
        }
        return n
    }

    /** The first cluster whose cell key is at least [key]. */
    private fun lowerBound(key: Long): Int {
        var lo = 0
        var hi = keys.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (keys[mid] < key) lo = mid + 1 else hi = mid
        }
        return lo
    }
}

/** The number of the cell, in a world grid of [cols] columns of [cellDeg] degrees, that holds [lat], [lon]: one rule for grouping and for looking a place up. */
private fun cellKey(lat: Float, lon: Float, cellDeg: Double, cols: Long): Long {
    val rows = max(1L, cols / 2)
    val row = floor((lat + 90.0) / cellDeg).toLong().coerceIn(0L, rows - 1)
    val col = floor((lon + 180.0) / cellDeg).toLong().coerceIn(0L, cols - 1)
    return row * cols + col
}

/**
 * Photos grouped by zoom. Level z cuts the world into 2^z columns, so a cell is 360 / 2^z degrees wide and every cell of
 * level z is four of level z + 1 (clusters only merge as the view zooms out). A level is built the first time the view
 * asks for it, in one sort of the photos' cell numbers (about 4 ms for 50k photos), and kept; a library change goes
 * through [withPoints], which keeps the levels when nothing moved and starts from none otherwise, so only the levels
 * the view then visits are built again.
 */
class MapClusters(val points: MapPoints, private val onBuild: (z: Int) -> Unit = {}) {
    private val levels = AtomicReferenceArray<ClusterLevel>(MAX_LEVEL + 1)

    /**
     * The clusters of zoom [z] (kept between 0 and [MAX_LEVEL]). Safe to call from any thread, and nobody waits for a
     * build they did not ask for: a level is made outside any lock and published once. Callers that ask for the same
     * level at the same moment may each build it (about 4 ms for 50k photos); they all get the one that was kept.
     */
    fun level(z: Int): ClusterLevel {
        val k = z.coerceIn(0, MAX_LEVEL)
        levels.get(k)?.let { return it }
        val built = build(k)
        return if (levels.compareAndSet(k, null, built)) built else levels.get(k)
    }

    /** These clusters when [next] is the same photos in the same places, else the clusters of [next]. */
    fun withPoints(next: MapPoints): MapClusters =
        if (next.size == points.size && next.fingerprint == points.fingerprint) this else MapClusters(next)

    private fun build(z: Int): ClusterLevel {
        onBuild(z)
        val n = points.size
        require(n < (1 shl IDX_BITS)) { "too many photos for one map: $n" }
        val cols = 1L shl z
        val cell = cellDeg(z)
        val packed = LongArray(n)
        for (i in 0 until n) packed[i] = (cellKey(points.lat[i], points.lon[i], cell, cols) shl IDX_BITS) or i.toLong()
        packed.sort()
        var groups = 0
        var previous = -1L
        for (p in packed) {
            val key = p ushr IDX_BITS
            if (key != previous) {
                groups++
                previous = key
            }
        }
        val keys = LongArray(groups)
        val count = IntArray(groups)
        val start = IntArray(groups + 1)
        val lat = FloatArray(groups)
        val lon = FloatArray(groups)
        val order = IntArray(n)
        var g = -1
        var sumLat = 0.0
        var sumLon = 0.0
        previous = -1L
        for (j in 0 until n) {
            val key = packed[j] ushr IDX_BITS
            val i = (packed[j] and IDX_MASK).toInt()
            if (key != previous) {
                if (g >= 0) {
                    lat[g] = (sumLat / count[g]).toFloat()
                    lon[g] = (sumLon / count[g]).toFloat()
                }
                g++
                keys[g] = key
                start[g] = j
                sumLat = 0.0
                sumLon = 0.0
                previous = key
            }
            count[g]++
            sumLat += points.lat[i]
            sumLon += points.lon[i]
            order[j] = i
        }
        if (g >= 0) {
            lat[g] = (sumLat / count[g]).toFloat()
            lon[g] = (sumLon / count[g]).toFloat()
        }
        start[groups] = n
        return ClusterLevel(z, cell, cols, keys, lat, lon, count, start, order, points.ids, points)
    }

    companion object {
        /** 360 / 2^15 is 0.011 degrees, about a kilometre: finer than any cluster the screen can pull apart. */
        const val MAX_LEVEL = 15

        private const val IDX_BITS = 24
        private const val IDX_MASK = (1L shl IDX_BITS) - 1

        /** Width of a level's cell in degrees. */
        fun cellDeg(z: Int): Double = 360.0 / (1L shl z.coerceIn(0, MAX_LEVEL))

        /** The level whose cells are nearest [targetPx] wide at [scalePxPerDeg] pixels per degree. */
        fun levelFor(scalePxPerDeg: Double, targetPx: Float): Int {
            if (!(scalePxPerDeg > 0.0) || !(targetPx > 0f)) return 0
            return log2(360.0 * scalePxPerDeg / targetPx).roundToInt().coerceIn(0, MAX_LEVEL)
        }
    }
}

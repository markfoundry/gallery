package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** A point on Earth, in degrees. */
data class GeoPoint(val lat: Double, val lon: Double) {
    companion object {
        private const val EARTH_KM = 6371.0088

        /** Great-circle distance in km (haversine on the mean Earth radius). */
        fun distanceKm(a: GeoPoint, b: GeoPoint): Double {
            val dLat = Math.toRadians(b.lat - a.lat)
            val dLon = Math.toRadians(b.lon - a.lon)
            val h = sin(dLat / 2).let { it * it } +
                cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2).let { it * it }
            return 2 * EARTH_KM * asin(min(1.0, sqrt(h)))
        }
    }
}

/**
 * Days away from home (design 5.37). [startDay] and [endDay] are local epoch days, inclusive. [items] are every
 * memorable item taken on those days, located or not, oldest first. [center] is the median of the photos taken away,
 * [distanceKm] how far that is from the nearest home, [name] the offline place name when one is known.
 */
data class Trip(
    val startDay: Long,
    val endDay: Long,
    val items: List<MediaItem>,
    val center: GeoPoint,
    val distanceKm: Int,
    val name: String? = null,
) {
    val days: Int get() = (endDay - startDay + 1).toInt()

    /** Stable while the trip keeps its first day: hiding and `memory/{id}` rely on it. */
    val id: String get() = "trip-${LocalDate.ofEpochDay(startDay)}"
}

/** Local calendar days for epoch milliseconds: one offset lookup per call, no `LocalDate` per item. */
internal class DayClock(zone: ZoneId) {
    private val rules = zone.rules
    private val fixedSec: Int? = if (rules.isFixedOffset) rules.getOffset(Instant.EPOCH).totalSeconds else null

    fun day(ms: Long): Long {
        val offsetSec = fixedSec ?: rules.getOffset(Instant.ofEpochMilli(ms)).totalSeconds
        return Math.floorDiv(ms + offsetSec * 1000L, DAY_MS)
    }

    companion object {
        const val DAY_MS = 86_400_000L
    }
}

/**
 * Trip detection from photo locations and time, with no network and no place table (design 5.37):
 * 1. Home is where the library spends its days: the 0.1 degree cells (about 11 km) with the most distinct days that
 *    have a located photo. Every cell with at least a quarter of the busiest cell's days counts as a home too (a
 *    second home, a work city), so going there is not a trip.
 * 2. A day is away when at least half of its located photos are [MIN_AWAY_KM] or more from every home.
 * 3. Away days chain into one trip across at most [MAX_GAP_DAYS] days without a located photo; a day with photos at
 *    home ends it. A trip needs [MIN_DAYS] or more days and [MIN_ITEMS] or more items.
 *
 * Only items with a trustworthy date ([Memories.hasReliableDate]) and no screenshots take part, so a folder copied in
 * one afternoon cannot become a trip. A library without locations has no trips.
 */
object Trips {
    const val MIN_AWAY_KM = 75.0
    const val MIN_ITEMS = 10
    const val MIN_DAYS = 2
    const val MAX_GAP_DAYS = 1
    const val CELL_DEG = 0.1
    const val HOME_SHARE = 0.25

    /** Home centres are compared with every located photo: keep the list short. */
    private const val MAX_HOMES = 16

    /** Trips newest first. [locate] gives a photo's position, or null when it has none. */
    fun detect(items: List<MediaItem>, locate: (MediaItem) -> GeoPoint?, zone: ZoneId = ZoneId.systemDefault()): List<Trip> {
        val clock = DayClock(zone)
        val byDay = HashMap<Long, ArrayList<MediaItem>>()
        val fixDay = LongArrayList()
        val fixLat = DoubleArrayList()
        val fixLon = DoubleArrayList()
        for (item in items) {
            if (!Memories.isMemorable(item) || !Memories.hasReliableDate(item)) continue
            val day = clock.day(item.takenMs)
            byDay.getOrPut(day) { ArrayList() }.add(item)
            val p = locate(item) ?: continue
            if (!MediaFormat.validLocation(p.lat, p.lon)) continue
            fixDay.add(day)
            fixLat.add(p.lat)
            fixLon.add(p.lon)
        }
        if (fixDay.size == 0) return emptyList()
        val homes = homes(fixDay, fixLat, fixLon)

        // Per day: how many located photos, how many of them away, and where the away ones were.
        val located = HashMap<Long, IntArray>()
        val awayAt = HashMap<Long, ArrayList<GeoPoint>>()
        for (i in 0 until fixDay.size) {
            val p = GeoPoint(fixLat[i], fixLon[i])
            val counts = located.getOrPut(fixDay[i]) { IntArray(2) }
            counts[0]++
            if (nearestKm(p, homes) >= MIN_AWAY_KM) {
                counts[1]++
                awayAt.getOrPut(fixDay[i]) { ArrayList() }.add(p)
            }
        }

        val trips = ArrayList<Trip>()
        var start = NONE
        var end = NONE
        fun close() {
            if (start == NONE) return
            makeTrip(start, end, byDay, awayAt, homes)?.let(trips::add)
            start = NONE
        }
        for (day in located.keys.sorted()) {
            val (all, away) = located.getValue(day).let { it[0] to it[1] }
            if (away * 2 >= all) {
                if (start != NONE && day - end <= MAX_GAP_DAYS + 1) end = day else {
                    close()
                    start = day
                    end = day
                }
            } else {
                close()
            }
        }
        close()
        trips.sortByDescending { it.endDay }
        return trips
    }

    private fun makeTrip(
        start: Long,
        end: Long,
        byDay: Map<Long, List<MediaItem>>,
        awayAt: Map<Long, List<GeoPoint>>,
        homes: List<GeoPoint>,
    ): Trip? {
        if (end - start + 1 < MIN_DAYS) return null
        val items = ArrayList<MediaItem>()
        val points = ArrayList<GeoPoint>()
        for (d in start..end) {
            byDay[d]?.let(items::addAll)
            awayAt[d]?.let(points::addAll)
        }
        if (items.size < MIN_ITEMS) return null
        items.sortWith(Memories.chronological)
        val center = GeoPoint(median(points.map { it.lat }), median(points.map { it.lon }))
        return Trip(start, end, items, center, nearestKm(center, homes).roundToInt())
    }

    /** Home centres (design 5.37 "the user's most common place"), busiest first. */
    private fun homes(fixDay: LongArrayList, lat: DoubleArrayList, lon: DoubleArrayList): List<GeoPoint> {
        val days = HashMap<Long, HashSet<Long>>()
        val sums = HashMap<Long, DoubleArray>()
        for (i in 0 until fixDay.size) {
            val cell = cellOf(lat[i], lon[i])
            days.getOrPut(cell) { HashSet() }.add(fixDay[i])
            sums.getOrPut(cell) { DoubleArray(3) }.let {
                it[0] += lat[i]
                it[1] += lon[i]
                it[2] += 1.0
            }
        }
        val top = days.values.maxOf { it.size }
        val bar = maxOf(1, ceil(top * HOME_SHARE).toInt())
        return days.entries
            .filter { it.value.size >= bar }
            .sortedWith(compareByDescending<Map.Entry<Long, HashSet<Long>>> { it.value.size }.thenBy { it.key })
            .take(MAX_HOMES)
            .map { e -> sums.getValue(e.key).let { GeoPoint(it[0] / it[2], it[1] / it[2]) } }
    }

    /** The latitude of the busiest home, or null without located photos (the hemisphere for season names). */
    fun homeLatitude(items: List<MediaItem>, locate: (MediaItem) -> GeoPoint?, zone: ZoneId = ZoneId.systemDefault()): Double? {
        val clock = DayClock(zone)
        val fixDay = LongArrayList()
        val lat = DoubleArrayList()
        val lon = DoubleArrayList()
        for (item in items) {
            if (!Memories.isMemorable(item) || !Memories.hasReliableDate(item)) continue
            val p = locate(item)?.takeIf { MediaFormat.validLocation(it.lat, it.lon) } ?: continue
            fixDay.add(clock.day(item.takenMs))
            lat.add(p.lat)
            lon.add(p.lon)
        }
        return if (fixDay.size == 0) null else homes(fixDay, lat, lon).first().lat
    }

    internal fun cellOf(lat: Double, lon: Double): Long {
        val row = floor(lat / CELL_DEG).toLong()
        val col = floor(lon / CELL_DEG).toLong()
        return (row shl 32) or (col and 0xffffffffL)
    }

    private fun nearestKm(p: GeoPoint, homes: List<GeoPoint>): Double = homes.minOf { GeoPoint.distanceKm(p, it) }

    private fun median(values: List<Double>): Double {
        val s = values.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    /**
     * The title of a trip without a place name: "Weekend away" for up to three days that take in a Saturday or a
     * Sunday, else "{n} days away".
     */
    fun fallbackTitle(trip: Trip): String {
        val weekend = trip.days <= 3 && (trip.startDay..trip.endDay).any {
            LocalDate.ofEpochDay(it).dayOfWeek.let { d -> d == DayOfWeek.SATURDAY || d == DayOfWeek.SUNDAY }
        }
        return if (weekend) "Weekend away" else "${trip.days} days away"
    }

    private const val NONE = Long.MIN_VALUE
}

/** Growable primitive lists, so 50,000 locations do not box. */
internal class LongArrayList {
    private var data = LongArray(64)
    var size = 0
        private set

    fun add(v: Long) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = v
    }

    operator fun get(i: Int): Long = data[i]
}

internal class DoubleArrayList {
    private var data = DoubleArray(64)
    var size = 0
        private set

    fun add(v: Double) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = v
    }

    operator fun get(i: Int): Double = data[i]
}

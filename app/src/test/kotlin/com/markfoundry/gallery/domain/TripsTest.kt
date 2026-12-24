package com.markfoundry.gallery.domain

import com.markfoundry.gallery.bestTimeMs
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.MemoryFixtures.bengaluru
import com.markfoundry.gallery.domain.MemoryFixtures.coorg
import com.markfoundry.gallery.domain.MemoryFixtures.goa
import com.markfoundry.gallery.domain.MemoryFixtures.item
import com.markfoundry.gallery.domain.MemoryFixtures.ms
import com.markfoundry.gallery.domain.MemoryFixtures.mysuru
import com.markfoundry.gallery.domain.MemoryFixtures.zone
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripsTest {
    private val places = MemoryFixtures.Places()
    private val items = ArrayList<MediaItem>()
    private var nextId = 1L

    /** One located photo a day at home, for each day of November and the first half of December 2026. */
    private fun homeLife() {
        for (d in 1..30) add(ms(2026, 11, d), bengaluru)
        for (d in 1..15) add(ms(2026, 12, d), bengaluru)
    }

    private fun add(at: Long, p: GeoPoint?, source: DateSource = DateSource.TAKEN, bucket: String = "Camera"): MediaItem {
        val it = item(nextId++, at, source = source, bucket = bucket)
        if (p != null) places[it.id] = p
        items += it
        return it
    }

    /** [n] photos on [day] of December 2026 at [p], an hour apart from 9:00. */
    private fun away(day: Int, n: Int, p: GeoPoint?, month: Int = 12) {
        repeat(n) { add(ms(2026, month, day, 9 + it % 12, it / 12), p) }
    }

    private fun detect() = Trips.detect(MemoryFixtures.library(*items.toTypedArray()), places.locate, zone)

    private fun day(m: Int, d: Int) = LocalDate.of(2026, m, d).toEpochDay()

    @Test
    fun aLibraryWithoutLocationsHasNoTrips() {
        repeat(40) { add(ms(2026, 12, 19, 9, it), null) }
        assertEquals(emptyList<Trip>(), detect())
    }

    @Test
    fun aWeekendInCoorgIsATripWithEveryPhotoOfThoseDays() {
        homeLife()
        away(19, 5, coorg)
        away(20, 4, coorg)
        away(21, 3, coorg)
        // Taken during the trip without a location (another camera): still part of it.
        add(ms(2026, 12, 20, 22), null)
        val trips = detect()
        assertEquals(1, trips.size)
        val t = trips.single()
        assertEquals(day(12, 19), t.startDay)
        assertEquals(day(12, 21), t.endDay)
        assertEquals(13, t.items.size)
        assertEquals(t.items.sortedWith(Memories.chronological), t.items)
        assertTrue("about 210 km, was ${t.distanceKm}", t.distanceKm in 190..230)
        assertTrue(GeoPoint.distanceKm(t.center, coorg) < 1)
        assertEquals("trip-2026-12-19", t.id)
        assertEquals("Weekend away", Trips.fallbackTitle(t))
    }

    @Test
    fun photosAtHomeAndNearHomeAreNotTrips() {
        homeLife()
        // Two busy days 10 km away: a day out, not 75 km from home.
        away(19, 15, GeoPoint(13.05, 77.62))
        away(20, 15, GeoPoint(13.05, 77.62))
        assertEquals(emptyList<Trip>(), detect())
    }

    @Test
    fun oneDayAwayOrTooFewPhotosIsNotATrip() {
        homeLife()
        away(19, 30, goa)
        assertEquals("one day", emptyList<Trip>(), detect())
        away(20, 1, goa)
        assertEquals("two days, 31 photos", 1, detect().size)

        items.clear()
        homeLife()
        away(22, 5, goa)
        away(23, 4, goa)
        assertEquals("9 items", emptyList<Trip>(), detect())
    }

    @Test
    fun aDayWithoutLocatedPhotosDoesNotBreakATripButTwoDo() {
        homeLife()
        away(17, 6, goa)
        away(18, 2, null) // photos, none located
        away(19, 6, goa)
        val bridged = detect().single()
        assertEquals(day(12, 17), bridged.startDay)
        assertEquals(day(12, 19), bridged.endDay)
        assertEquals(14, bridged.items.size)

        items.clear()
        homeLife()
        away(16, 6, goa)
        away(17, 6, goa)
        // 18 and 19 empty
        away(20, 6, goa)
        away(21, 6, goa)
        assertEquals(listOf(day(12, 20), day(12, 16)), detect().map { it.startDay })
    }

    @Test
    fun aDayBackHomeEndsTheTrip() {
        homeLife()
        away(17, 6, goa)
        away(18, 6, goa)
        away(19, 3, bengaluru)
        away(20, 6, goa)
        away(21, 6, goa)
        val trips = detect()
        assertEquals(2, trips.size)
        assertEquals(day(12, 20), trips[0].startDay)
        assertEquals("newest first", day(12, 17), trips[1].startDay)
    }

    @Test
    fun aSecondHomeIsNotATrip() {
        homeLife()
        // Mysuru on 15 days: more than a quarter of home's 45 days, so it is a home too.
        for (d in 1..15) away(d, 1, mysuru, month = 10)
        away(19, 6, mysuru)
        away(20, 6, mysuru)
        assertEquals(emptyList<Trip>(), detect())
        // Goa is still away from both.
        away(21, 6, goa)
        away(22, 6, goa)
        assertEquals(listOf(day(12, 21)), detect().map { it.startDay })
    }

    @Test
    fun copiedFilesAndScreenshotsNeverMakeATrip() {
        homeLife()
        repeat(12) { add(ms(2026, 12, 19, 9, it), goa, source = DateSource.ADDED) }
        repeat(12) { add(ms(2026, 12, 20, 9, it), goa, source = DateSource.MODIFIED) }
        repeat(12) { add(ms(2026, 12, 21, 9, it), goa, bucket = "Screenshots") }
        repeat(12) { add(ms(2026, 12, 22, 9, it), goa, bucket = "Screenshots") }
        assertEquals(emptyList<Trip>(), detect())
    }

    @Test
    fun aMajorityOfTheDayDecidesWhetherItIsAway() {
        homeLife()
        // Leaving day: 3 at home in the morning, 3 in Goa later; then a full day away.
        away(19, 3, bengaluru)
        repeat(3) { add(ms(2026, 12, 19, 20, it), goa) }
        away(20, 6, goa)
        val t = detect().single()
        assertEquals(day(12, 19), t.startDay)
        assertEquals(12, t.items.size)
    }

    @Test
    fun invalidLocationsAreIgnored() {
        homeLife()
        away(19, 6, GeoPoint(0.0, 0.0))
        away(20, 6, GeoPoint(0.0, 0.0))
        assertEquals(emptyList<Trip>(), detect())
    }

    @Test
    fun fallbackTitlesNameWeekendsAndLongerTrips() {
        val sample = listOf(item(1, ms(2026, 12, 1)))
        fun t(from: LocalDate, to: LocalDate) = Trip(from.toEpochDay(), to.toEpochDay(), sample, goa, 480)
        assertEquals("Weekend away", Trips.fallbackTitle(t(LocalDate.of(2026, 12, 18), LocalDate.of(2026, 12, 20))))
        assertEquals("2 days away", Trips.fallbackTitle(t(LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 16))))
        assertEquals("5 days away", Trips.fallbackTitle(t(LocalDate.of(2026, 12, 17), LocalDate.of(2026, 12, 21))))
    }

    @Test
    fun haversineMatchesKnownDistances() {
        val london = GeoPoint(51.5074, -0.1278)
        val paris = GeoPoint(48.8566, 2.3522)
        assertEquals(343.5, GeoPoint.distanceKm(london, paris), 1.5)
        assertEquals(0.0, GeoPoint.distanceKm(paris, paris), 1e-9)
        // Across the antimeridian: Fiji to Samoa is about 1,150 km, not half the planet.
        assertTrue(GeoPoint.distanceKm(GeoPoint(-17.7, 178.0), GeoPoint(-13.8, -172.1)) < 1_300)
    }

    @Test
    fun homeLatitudeIsTheBusiestPlace() {
        homeLife()
        away(19, 6, goa)
        assertEquals(bengaluru.lat, Trips.homeLatitude(items, places.locate, zone)!!, 0.01)
        assertNull(Trips.homeLatitude(items, { null }, zone))
    }

    @Test
    fun fiftyThousandLocatedItemsDetectFast() {
        val lib = com.markfoundry.gallery.syntheticLibrary(50_000)
        // Home most of the time; every 40th day in Goa.
        val locate: (MediaItem) -> GeoPoint? = { if ((it.takenMs / 86_400_000L) % 40 < 3) goa else bengaluru }
        var trips = emptyList<Trip>()
        val best = bestTimeMs { trips = Trips.detect(lib, locate, zone) }
        assertTrue("took $best ms", best < 500)
        assertTrue("found ${trips.size}", trips.size > 100)
    }
}

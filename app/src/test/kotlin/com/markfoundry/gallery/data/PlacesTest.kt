package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.GeoPoint
import com.markfoundry.gallery.domain.MemoryFixtures
import com.markfoundry.gallery.domain.MemoryFixtures.item
import com.markfoundry.gallery.domain.MemoryFixtures.ms
import com.markfoundry.gallery.domain.Trip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacesTest {
    private val e = LocationTable.Entry(100, 12.5f, 75.5f)

    @Test
    fun theLocationFileRoundTripsAndRejectsDamage() {
        val table = LocationTable.of(mapOf(3L to e, 1L to LocationTable.Entry.none(50), 2L to LocationTable.Entry(70, -33.9f, 151.2f)))
        val back = LocationTable.decode(table.encode())!!
        assertEquals(3, back.size)
        assertEquals(2, back.located)
        assertEquals(12.5, back[3]!!.lat, 1e-5)
        assertEquals(151.2, back[2]!!.lon, 1e-4)
        assertNull("read, no location", back[1])
        assertNull("never read", back[9])

        val bytes = table.encode()
        assertNull(LocationTable.decode(bytes.copyOf(bytes.size - 1)))
        assertNull(LocationTable.decode(ByteArray(0)))
        assertNull(LocationTable.decode(bytes.clone().also { it[0] = 0 }))
        // Ids out of order: the file is damaged.
        val swapped = bytes.clone()
        System.arraycopy(bytes, 8, swapped, 8 + 24, 8)
        System.arraycopy(bytes, 8 + 24, swapped, 8, 8)
        assertNull(LocationTable.decode(swapped))
    }

    @Test
    fun aPhotoIsReadAgainOnlyWhenItChanged() {
        val table = LocationTable.of(mapOf(5L to e))
        assertTrue(table.knows(item(5, 100_000)))
        assertFalse("edited since", table.knows(item(5, 200_000)))
        assertFalse(table.knows(item(6, 100_000)))
    }

    @Test
    fun mergeReplacesAddsAndDropsWhatLeftTheLibrary() {
        val table = LocationTable.of(mapOf(1L to e, 2L to e), version = 4)
        assertTrue(table.hasOthers(setOf(1L)))
        assertFalse(table.hasOthers(setOf(1L, 2L, 3L)))
        val next = table.merge(mapOf(3L to LocationTable.Entry(9, 1f, 2f), 1L to LocationTable.Entry.none(101)), keep = setOf(1L, 3L))
        assertEquals(2, next.size)
        assertNull(next[1])
        assertEquals(1.0, next[3]!!.lat, 1e-6)
        assertNull(next[2])
        assertEquals(5, next.version)
        assertEquals(0, LocationTable.EMPTY.size)
    }

    @Test
    fun fiftyThousandLocationsMergeAndRoundTripFast() {
        val all = (1L..50_000L).associateWith { LocationTable.Entry(it, (it % 90).toFloat(), (it % 180).toFloat()) }
        val table = LocationTable.of(all)
        val batch = (50_001L..51_000L).associateWith { LocationTable.Entry.none(it) }
        val keep = (1L..51_000L).toHashSet()
        var merged = table
        val mergeMs = com.markfoundry.gallery.bestTimeMs { merged = table.merge(batch, keep) }
        assertTrue("merge took $mergeMs ms", mergeMs < 300)
        assertEquals(51_000, merged.size)
        var back: LocationTable? = null
        val ioMs = com.markfoundry.gallery.bestTimeMs { back = LocationTable.decode(merged.encode()) }
        assertTrue("encode and decode took $ioMs ms", ioMs < 300)
        assertEquals(51_000, back!!.size)
        assertEquals(7.0, back!![7]!!.lat, 1e-6)
        assertFalse(merged.hasOthers(keep))
        val lookups = com.markfoundry.gallery.bestTimeMs { for (id in 1L..50_000L) merged.knows(item(id, id * 1000)) }
        assertTrue("lookups took $lookups ms", lookups < 300)
    }

    private val geonamesRow = listOf(
        "1273294", "Madikeri", "Madikeri", "Mercara", "12.42602", "75.7382", "P", "PPL", "IN", "", "19", "", "", "",
        "33381", "", "1150", "Asia/Kolkata", "2020-06-10",
    ).joinToString("\t")

    @Test
    fun theCityTableReadsGeoNamesRowsAndTheCompactForm() {
        val table = CityTable.parse(
            sequenceOf(
                geonamesRow,
                "# a comment",
                "",
                "Bengaluru\t12.97194\t77.59369\tIN\t8443675",
                "Broken\tnot-a-number\t1",
                "Nowhere\t0\t0",
            ),
        )
        assertEquals(2, table.size)
        assertEquals("Madikeri", table.nearest(GeoPoint(12.40, 75.70))!!.name)
        assertEquals("IN", table.nearest(GeoPoint(12.40, 75.70))!!.country)
        assertEquals("Bengaluru", table.nearest(GeoPoint(13.05, 77.62))!!.name)
        assertNull("too far from any city", table.nearest(GeoPoint(15.49, 73.83)))
    }

    @Test
    fun nearestLooksAcrossBucketEdgesAndTheAntimeridian() {
        val table = CityTable.parse(sequenceOf("East\t0.5\t179.95\tFJ\t20000", "North\t1.02\t10.0\tXX\t20000"))
        assertEquals("East", table.nearest(GeoPoint(0.5, -179.95))!!.name)
        assertEquals("North", table.nearest(GeoPoint(0.98, 10.0))!!.name)
        assertEquals(0, CityTable(emptyList()).size)
        assertNull(CityTable(emptyList()).nearest(GeoPoint(1.0, 1.0)))
    }

    @Test
    fun genericFoldersNameNoPlace() {
        for (n in listOf("Camera", "DCIM", "100ANDRO", "101MSDCF", "WhatsApp Images", "Screenshots", "Download", "2026", "2026-12", "IMG_", "DSC0012", "x")) {
            assertTrue(n, PlaceNames.isGenericFolder(n))
        }
        for (n in listOf("Coorg 2026", "Goa", "NYC", "Wedding", "Ladakh trip")) assertFalse(n, PlaceNames.isGenericFolder(n))
    }

    private fun trip(buckets: List<String>, center: GeoPoint = MemoryFixtures.coorg) = Trip(
        0, 1, buckets.mapIndexed { i, b -> item(i.toLong() + 1, ms(2026, 12, 19, 9, i), bucket = b) }, center, 210,
    )

    @Test
    fun aTripIsNamedByTheCityThenByItsFolderThenNotAtAll() {
        val cities = CityTable.parse(sequenceOf(geonamesRow))
        val folder = trip(List(7) { "Coorg 2026" } + List(3) { "Camera" })
        assertEquals("Madikeri", PlaceNames.name(folder, cities))
        assertEquals("Coorg 2026", PlaceNames.name(folder, null))
        assertEquals("Coorg 2026", PlaceNames.name(folder.copy(center = MemoryFixtures.goa), cities))
        assertNull("camera folder", PlaceNames.name(trip(List(10) { "Camera" }), null))
        assertNull("no folder holds most of it", PlaceNames.name(trip(List(5) { "Coorg 2026" } + List(5) { "Camera" }), null))
        assertNull(PlaceNames.folderName(emptyList()))
    }
}

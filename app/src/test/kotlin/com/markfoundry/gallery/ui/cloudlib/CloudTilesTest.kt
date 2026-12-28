package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.data.DateSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudTilesTest {
    private val rows = rowsOf(
        row(0, mime = "image/jpeg", size = 100, onPhone = true),
        row(1, mime = "video/mp4", size = 5_000),
        row(2, mime = "image/jpeg", size = 300, lost = true),
        row(3, mime = "video/mp4", size = 7_000, onPhone = true),
        row(4, takenMs = 0, mime = "image/png", size = 40),
    )

    @Test
    fun allTheRowsAreTilesInTheirOrderWithNoName() {
        val tiles = CloudTiles.of(rows, LibraryFilter.ALL)
        assertEquals(5, tiles.items.size)
        assertEquals(List(5) { testId(it) }, tiles.ids)
        assertTrue(tiles.items.all { it.name.isEmpty() && it.relativePath.isEmpty() && it.bucket.isEmpty() })
        assertEquals(listOf(false, true, false, true, false), tiles.items.map { it.isVideo })
        assertEquals(DateSource.UNKNOWN, tiles.items[4].dateSource)
        assertEquals(DateSource.TAKEN, tiles.items[0].dateSource)
    }

    @Test
    fun theChipsKeepTheirRows() {
        assertEquals(listOf(testId(1), testId(2), testId(4)), CloudTiles.of(rows, LibraryFilter.NOT_ON_PHONE).ids)
        assertEquals(listOf(testId(1), testId(3)), CloudTiles.of(rows, LibraryFilter.VIDEOS).ids)
        assertEquals(listOf(testId(2), testId(4)), CloudTiles.of(rows, LibraryFilter.NOT_RESTORED, setOf(testId(2), testId(4), "not in the list")).ids)
        assertEquals(emptyList<String>(), CloudTiles.of(rows, LibraryFilter.NOT_RESTORED).ids)
    }

    @Test
    fun aTileIdIsNegativeAndStableForTheObjectId() {
        for (i in 0 until 50) {
            val id = testId(i)
            assertTrue(CloudTiles.tileId(id) < 0)
            assertEquals(CloudTiles.tileId(id), CloudTiles.tileId(id))
        }
        // A top bit set in the hex (an id whose first character is above 7) still parses: it must not fall back to a hash of the text.
        val high = "f" + "0".repeat(63)
        assertEquals(java.lang.Long.parseUnsignedLong("f000000000000000", 16) or Long.MIN_VALUE, CloudTiles.tileId(high))
        assertEquals(50, (0 until 50).map { CloudTiles.tileId(testId(it)) }.toSet().size)
    }

    @Test
    fun aTileGoesBackToItsRowAndItsObjectId() {
        val tiles = CloudTiles.of(rows, LibraryFilter.VIDEOS)
        val tile = tiles.items[1].id
        assertEquals(3, tiles.rowOf(tile))
        assertEquals(testId(3), tiles.idOf(tile))
        assertEquals(-1, tiles.rowOf(12345L))
        assertNull(tiles.idOf(12345L))
        assertEquals(1, tiles.indexOfObject(testId(3)))
        assertEquals(-1, tiles.indexOfObject(testId(0)))
    }

    @Test
    fun anItemTheBucketLostCannotBeRestored() {
        val tiles = CloudTiles.of(rows, LibraryFilter.ALL)
        val all = tiles.items.map { it.id }
        assertEquals(listOf(testId(0), testId(1), testId(3), testId(4)), tiles.restorable(all))
        assertEquals(100L + 5_000 + 7_000 + 40, tiles.restorableBytes(all))
        assertEquals(emptyList<String>(), tiles.restorable(listOf(tiles.items[2].id, 99L)))
        assertEquals(0L, tiles.restorableBytes(listOf(tiles.items[2].id)))
    }

    @Test
    fun anIdThatIsNotHexStillGetsAStableTile() {
        val odd = rowsOf(row(0).copy(id = "not hex at all"))
        val a = CloudTiles.of(odd, LibraryFilter.ALL)
        val b = CloudTiles.of(odd, LibraryFilter.ALL)
        assertEquals(a.items[0].id, b.items[0].id)
        assertTrue(a.items[0].id < 0)
    }
}

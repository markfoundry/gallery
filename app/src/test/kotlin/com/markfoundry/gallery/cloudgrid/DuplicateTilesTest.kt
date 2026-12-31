package com.markfoundry.gallery.cloudgrid

import com.markfoundry.gallery.domain.Row
import com.markfoundry.sealedbucket.domain.BackupRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One photo is one tile (docs/CLOUD_GRID.md, "Duplicates"). The backup keeps identical content once, so two files of the phone can be one
 * object of the bucket; Free up space moves one of them and leaves the others. While the phone has any file of that object, the photo is
 * the phone's and has no cloud tile.
 */
class DuplicateTilesTest {
    private fun ids(t: MovedTiles) = t.items.map { t.objectOf(it.id)!! }

    /** The ledger as a backup of two identical files left it: both paths filed under object 1. */
    private val rows = mapOf(
        "DCIM/Camera/IMG_1.jpg" to BackupRecord("DCIM/Camera/IMG_1.jpg", 1_000, 0, "o/" + gridId(1), 0),
        "Pictures/Copies/IMG_1 (1).jpg#55" to BackupRecord("Pictures/Copies/IMG_1 (1).jpg#55", 1_000, 0, "o/" + gridId(1), 0),
        "DCIM/Camera/IMG_2.jpg" to BackupRecord("DCIM/Camera/IMG_2.jpg", 2_000, 0, "o/" + gridId(2), 0),
    )
    // Its date is not the camera's (a copy made by a file manager): only the ledger's row says it is the object's bytes.
    private val twin = phoneFile(1, id = 55, folder = "Pictures/Copies/").copy(name = "IMG_1 (1).jpg", takenMs = T0 + 7)

    @Test
    fun whileAnotherFileOfTheSameObjectIsOnThePhoneThereIsNoCloudTileAndWhenTheLastGoesThereIs() {
        val freed = listOf(moved(1), moved(2))
        val copies = MovedRecords.copies(freed, rows)
        val withTwin = MovedTiles.of(freed, listOf(twin, phoneFile(7, id = 17)), copies = copies)
        assertEquals("the photo is on the phone under another name: one tile for it, the phone's", listOf(gridId(2)), ids(withTwin))
        val list = MovedTiles.merged(listOf(twin, phoneFile(7, id = 17)), withTwin, GridFilter.ALL)
        assertEquals("nothing is counted twice", 3, list.size)
        assertEquals(list.size, list.map { Row.Tile(it).key }.toSet().size)
        assertEquals(1, MovedTiles.merged(listOf(twin, phoneFile(7, id = 17)), withTwin, GridFilter.CLOUD_ONLY).size)
        // The last file of the object leaves the phone: now only the bucket has the photo.
        assertEquals(listOf(gridId(1), gridId(2)), ids(MovedTiles.of(freed, listOf(phoneFile(7, id = 17)), copies = copies)))
        // The twin was edited: its bytes are not the object's any more, so the original is only in the bucket.
        assertEquals(listOf(gridId(1), gridId(2)), ids(MovedTiles.of(freed, listOf(twin.copy(sizeBytes = 999)), copies = copies)))
    }

    /** A photo that came back by another way with its camera date lost is the phone's once a backup filed it under its object. */
    @Test
    fun aFreedPhotoThatCameBackUnderAnotherNameAndDateIsNotShownTwiceOnceTheLedgerFilesIt() {
        val freed = listOf(moved(1))
        val back = phoneFile(1, id = 300, folder = "Download/").copy(name = "holiday.jpg", takenMs = T0 + 5)
        assertEquals("not known yet: no backup has looked at it", 1, MovedTiles.of(freed, listOf(back)).items.size)
        val after = rows + ("Download/holiday.jpg" to BackupRecord("Download/holiday.jpg", 1_000, 0, "o/" + gridId(1), 0))
        assertEquals(0, MovedTiles.of(freed, listOf(back), copies = MovedRecords.copies(freed, after)).items.size)
    }

    @Test
    fun twoMovesOfOneObjectAreOneTileAndOnePageOfTheViewer() {
        val twice = listOf(moved(1), moved(1, media = 201, name = "IMG_1 (1).jpg", movedAt = 9))
        val tiles = MovedTiles.of(twice, listOf(phoneFile(7, id = 17)))
        assertEquals(1, tiles.items.size)
        val shown = MovedTiles.merged(listOf(phoneFile(7, id = 17)), tiles, GridFilter.ALL)
        assertEquals("one page an object", listOf(gridId(1)), tiles.idsIn(shown))
    }

    /** The rows are a whole table and are not read for every read of the records, but a newly moved photo is always asked about. */
    @Test
    fun theLedgerIsAskedAboutAPhotoMovedSinceTheLastReadAndNotOtherwise() {
        var reads = 0
        var clock = 0L
        val copies = MovedCopies({ reads++; rows }, { clock })
        assertTrue(copies.of("t", listOf(moved(2)), 0).containsKey(gridId(2)))
        copies.of("t", listOf(moved(2)), 0)
        assertEquals(1, reads)
        // Free up space moved photo 1, which has a twin on the phone: without a new read its tile would show beside the twin.
        val both = copies.of("t", listOf(moved(1), moved(2)), 0)
        assertEquals(2, reads)
        assertEquals(2, both.getValue(gridId(1)).size)
        assertEquals(0, MovedTiles.of(listOf(moved(1)), listOf(twin), copies = both).items.size)
        // Old rows are read again (a backup may have filed a file since), but only when the records are read.
        clock += MovedCopies.OLD_MS - 1
        copies.of("t", listOf(moved(1), moved(2)), 0)
        assertEquals(2, reads)
        clock += 1
        copies.of("t", listOf(moved(1), moved(2)), 0)
        assertEquals(3, reads)
    }
}

package com.markfoundry.gallery.cloudgrid

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Row
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.testItem
import com.markfoundry.gallery.ui.cloudlib.CloudTiles
import com.markfoundry.gallery.ui.library.TimelineKey
import com.markfoundry.gallery.ui.library.TimelineMemo
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** An object id for item [n]: 64 lower-case hex characters made at run time; [head] sets its first 16 (two ids that share them share a base tile id). */
internal fun gridId(n: Int, head: Long = (n + 1) * -7046029254386353131L): String =
    java.lang.Long.toHexString(head).padStart(16, '0') + java.lang.Long.toHexString(n.toLong()).padStart(48, '0')

internal const val DAY = 86_400_000L
internal const val T0 = 1_790_000_000_000L

/** The phone's file number [n], under the library id [id]. */
internal fun phoneFile(n: Int, id: Long, size: Long = n * 1_000L, video: Boolean = false, folder: String = "DCIM/Camera/"): MediaItem =
    testItem(id, takenMs = T0 - n * DAY, name = "IMG_$n.jpg", sizeBytes = size, isVideo = video).copy(relativePath = folder)

/** The record of file [n], moved to the cloud. */
internal fun moved(n: Int, media: Long = 100L + n, id: String = gridId(n), name: String = "IMG_$n.jpg", takenMs: Long = T0 - n * DAY, movedAt: Long = n.toLong(), trashUntil: Long = 0) =
    MovedItem(id, media, name, "DCIM/Camera/", "image/jpeg", false, n * 1_000L, takenMs, trashUntil, movedAt)

/** Only what this phone moved to the cloud is a cloud tile of the Photos grid, once, under a key of its own. */
class MovedTilesTest {
    private fun ids(t: MovedTiles) = t.items.map { t.objectOf(it.id)!! }

    private fun keysOf(list: List<MediaItem>) = list.map { Row.Tile(it).key }

    @Test
    fun aMovedPhotoIsATileWithItsNameFolderDateAndItsTimeLeftInTrash() {
        val t = MovedTiles.of(listOf(moved(1, trashUntil = 99)), emptyList())
        val item = t.items.single()
        assertTrue(item.id < 0)
        assertTrue(item.isCloudOnly)
        assertEquals("IMG_1.jpg", item.name)
        assertEquals("DCIM/Camera/", item.relativePath)
        assertEquals("Camera", item.bucket)
        assertEquals(T0 - DAY, item.takenMs)
        assertEquals(99L, item.cloud!!.inTrashUntilSec)
        assertEquals(101L, item.cloud!!.formerMediaId)
        assertEquals("not an item of the system Trash", 0L, item.expiresSec)
        assertNull(item.source)
        assertEquals(gridId(1), t.objectOf(item.id))
    }

    @Test
    fun aTileIdIsTheCloudLibrarysForTheSameObject() {
        for (n in 0 until 50) assertEquals(CloudTiles.tileId(gridId(n)), MovedTiles.baseTileId(gridId(n)))
        assertNull(MovedTiles.baseTileId("o/not-an-id"))
    }

    @Test
    fun aLibraryItemIsNeverACloudTile() {
        val local = listOf(phoneFile(9, id = 9))
        val t = MovedTiles.of(listOf(moved(1)), local)
        assertFalse(local[0].isCloudOnly)
        assertNull(t.of(9))
        assertNull(t.objectOf(local[0].id))
        assertEquals(local[0].id, local[0].gridKey)
    }

    @Test
    fun withNothingMovedTheGridGetsTheVeryListItAlwaysHad() {
        val local = listOf(phoneFile(1, id = 11))
        assertSame(local, MovedTiles.merged(local, MovedTiles.EMPTY, GridFilter.ALL))
        assertSame(MovedTiles.EMPTY, MovedTiles.of(emptyList(), local))
        val some = MovedTiles.of(listOf(moved(2)), local)
        assertSame(local, MovedTiles.merged(local, some, GridFilter.ON_PHONE))
        assertSame(some.items, MovedTiles.merged(local, some, GridFilter.CLOUD_ONLY))
        assertEquals(2, MovedTiles.merged(local, some, GridFilter.ALL).size)
    }

    @Test
    fun aPhotoPutBackFromTrashIsThePhonesOwnTileAndNeverBoth() {
        val record = moved(1, media = 11, trashUntil = 50)
        assertEquals(listOf(gridId(1)), ids(MovedTiles.of(listOf(record), emptyList())))
        assertEquals(emptyList<String>(), ids(MovedTiles.of(listOf(record), listOf(phoneFile(1, id = 11)))))
    }

    @Test
    fun aPhotoPutBackAndThenEditedInPlaceIsStillThePhonesOwn() {
        // Rotated, its date set, its location removed: the same row and name, another size. No tile comes back for it.
        val record = moved(1, media = 11, trashUntil = 50)
        assertEquals(emptyList<String>(), ids(MovedTiles.of(listOf(record), listOf(phoneFile(1, id = 11, size = 987)))))
    }

    @Test
    fun aPhotoRestoredFromTheBucketUnderANewLibraryIdIsNotShownTwice() {
        val record = moved(1, media = 11)
        assertEquals("the same folder, name and size under another id: it is on the phone", emptyList<String>(), ids(MovedTiles.of(listOf(record), listOf(phoneFile(1, id = 77)))))
        assertEquals("another file that only has its name: the moved photo stays", listOf(gridId(1)), ids(MovedTiles.of(listOf(record), listOf(phoneFile(1, id = 77, size = 5)))))
        assertEquals("the same name in another folder, taken at another moment, is another file", listOf(gridId(1)), ids(MovedTiles.of(listOf(record), listOf(phoneFile(1, id = 77, folder = "Pictures/").copy(takenMs = T0)))))
    }

    /** Saved again from a chat, copied to Download: another name and folder, which no backup may ever file. The same size and moment taken tell. */
    @Test
    fun aPhotoBackUnderAnotherNameAndFolderWithTheSameSizeAndMomentTakenIsNotShownTwice() {
        val record = moved(1, media = 11)
        val back = phoneFile(1, id = 300, folder = "Download/").copy(name = "holiday.jpg")
        assertEquals(emptyList<String>(), ids(MovedTiles.of(listOf(record), listOf(back))))
        assertEquals("another size: not those bytes", listOf(gridId(1)), ids(MovedTiles.of(listOf(record), listOf(back.copy(sizeBytes = 999)))))
        assertEquals("another moment: another photo", listOf(gridId(1)), ids(MovedTiles.of(listOf(record), listOf(back.copy(takenMs = back.takenMs + 1)))))
        assertEquals("a date that is not the camera's (the file's own time) proves nothing", listOf(gridId(1)), ids(MovedTiles.of(listOf(record), listOf(back.copy(dateSource = com.markfoundry.gallery.data.DateSource.UNKNOWN)))))
        assertEquals("a record with no date taken is never matched by it", listOf(gridId(1)), ids(MovedTiles.of(listOf(record.copy(takenMs = 0)), listOf(back.copy(takenMs = 0)))))
    }

    @Test
    fun aFileTheLedgerFilesUnderTheObjectHidesItsTileWhereverTheRestorePutIt() {
        val record = moved(1, media = 11)
        // A restore that did not keep the camera's date: only the ledger's row says it is the object's file.
        val restored = phoneFile(1, id = 77, folder = "Pictures/Restored/").copy(takenMs = T0)
        val copies = mapOf(gridId(1) to listOf(PhoneCopy("Pictures/Restored/IMG_1.jpg", 1_000)))
        assertEquals(emptyList<String>(), ids(MovedTiles.of(listOf(record), listOf(restored), copies = copies)))
        assertEquals("that file is gone again: only the bucket has the photo", listOf(gridId(1)), ids(MovedTiles.of(listOf(record), emptyList(), copies = copies)))
        assertEquals("edited since: not the object's bytes any more", listOf(gridId(1)), ids(MovedTiles.of(listOf(record), listOf(restored.copy(sizeBytes = 9)), copies = copies)))
        assertEquals("the row of another object says nothing of this one", listOf(gridId(1)), ids(MovedTiles.of(listOf(record), listOf(restored), copies = mapOf(gridId(2) to copies.getValue(gridId(1))))))
        assertEquals("DCIM/Camera/IMG_1.jpg", PhoneCopy.pathOf("DCIM/Camera/IMG_1.jpg#4711"))
        assertEquals("DCIM/Camera/IMG_1.jpg", PhoneCopy.pathOf("DCIM/Camera/IMG_1.jpg"))
        assertEquals("a name with a hash sign is a name", "DCIM/Camera/IMG#a.jpg", PhoneCopy.pathOf("DCIM/Camera/IMG#a.jpg"))
    }

    @Test
    fun twoRecordsOfOneLibraryIdNeverBothTakeItAsTheirKey() {
        // An id Android gave twice (a rebuilt library), both files moved and still in Trash: other names, so neither is the other's older version.
        val t = MovedTiles.of(listOf(moved(1, media = 5, name = "A.jpg", trashUntil = 9), moved(2, media = 5, name = "B.jpg", trashUntil = 9)), emptyList())
        assertEquals(2, t.items.size)
        assertEquals(2, keysOf(t.items).toSet().size)
        assertEquals("one keeps the library id, the other its tile id", 1, t.items.count { it.gridKey == 5L })
    }

    @Test
    fun theTilesKnowWhichOfThemLostTheirCopy() {
        val t = MovedTiles.of(listOf(moved(1), moved(2).copy(lost = true)), emptyList())
        assertTrue(t.has(gridId(1)))
        assertFalse(t.has(gridId(3)))
        assertFalse(t.lost(gridId(1)))
        assertTrue(t.lost(gridId(2)))
        assertTrue(t.items.single { t.objectOf(it.id) == gridId(2) }.cloud!!.lost)
    }

    @Test
    fun aRebuiltLibraryThatGaveTheIdToAnotherFileHidesNoMovedPhoto() {
        val stranger = listOf(phoneFile(7, id = 11))
        val t = MovedTiles.of(listOf(moved(1, media = 11, trashUntil = 50)), stranger)
        assertEquals(listOf(gridId(1)), ids(t))
        val merged = MovedTiles.merged(stranger, t, GridFilter.ALL)
        assertEquals("the live file keeps its library id as its key; the tile falls back to its tile id", merged.size, keysOf(merged).toSet().size)
        assertEquals(t.items[0].id, t.items[0].gridKey)
    }

    @Test
    fun aTileKeepsItsLibraryIdAsItsKeyWhileInTrashAndItsTileIdOnceTrashIsEmptied() {
        val inTrash = MovedTiles.of(listOf(moved(1, media = 11, trashUntil = 50)), emptyList()).items.single()
        assertEquals("the same key as the phone's tile had: no fade when a photo is moved or put back", 11L, inTrash.gridKey)
        val freed = MovedTiles.of(listOf(moved(1, media = 11)), emptyList()).items.single()
        assertEquals(freed.id, freed.gridKey)
        assertEquals("selection and the viewer know it by one id through both", inTrash.id, freed.id)
    }

    @Test
    fun aPhotoRemovedFromPhotosIsNotATile() {
        assertEquals(listOf(gridId(2)), ids(MovedTiles.of(listOf(moved(1), moved(2)), emptyList(), hidden = setOf(gridId(1)))))
    }

    @Test
    fun aRecordThatNamesNoObjectIsNotATile() {
        assertEquals(listOf(gridId(2)), ids(MovedTiles.of(listOf(moved(1, id = "Backup/IMG_1.jpg"), moved(2)), emptyList())))
    }

    @Test
    fun oneObjectIsOneTileAndAFileMovedAgainShowsOnlyItsLastVersion() {
        assertEquals(1, MovedTiles.of(listOf(moved(1, media = 5, movedAt = 2), moved(1, media = 6, movedAt = 1)), emptyList()).items.size)
        // The same file (folder, name, date) moved, restored, edited and moved again: two objects, the later move is the photo.
        val older = moved(1, id = gridId(41), movedAt = 10)
        val newer = moved(1, id = gridId(42), movedAt = 20)
        assertEquals(listOf(gridId(42)), ids(MovedTiles.of(listOf(older, newer), emptyList())))
        assertEquals(listOf(gridId(42)), ids(MovedTiles.of(listOf(newer, older), emptyList())))
    }

    @Test
    fun twoObjectsThatShareSixtyThreeBitsAreTwoTilesAndTheLowerIdKeepsTheBaseIdInAnyOrder() {
        val a = gridId(1, head = 0x77L)
        val b = gridId(2, head = 0x77L)
        val base = MovedTiles.baseTileId(a)!!
        for (records in listOf(listOf(moved(1, id = a), moved(2, id = b)), listOf(moved(2, id = b), moved(1, id = a)))) {
            val t = MovedTiles.of(records, emptyList())
            assertEquals(a, t.objectOf(base))
            assertEquals(b, t.objectOf(base + 1))
            assertEquals(2, t.items.size)
        }
    }

    @Test
    fun theTilesSayWhenAPhotoWasMoved() {
        val t = MovedTiles.of(listOf(moved(2, movedAt = 77)), emptyList())
        assertEquals(77L, t.movedAt(gridId(2)))
        assertEquals("not a tile", 0L, t.movedAt(gridId(3)))
    }

    @Test
    fun movedPhotosAndPhoneFilesAreSortedByDateTogether() {
        val local = listOf(phoneFile(1, id = 11), phoneFile(3, id = 13))
        val t = MovedTiles.of(listOf(moved(2), moved(4)), local)
        val shown = TimelineMemo.build(MovedTiles.merged(local, t, GridFilter.ALL), TimelineKey(hideScreenshots = false, sortKey = SortKey.TAKEN, descending = true))
        assertEquals(listOf(1, 2, 3, 4).map { T0 - it * DAY }, shown.map { it.takenMs })
        assertEquals(listOf(false, true, false, true), shown.map { it.isCloudOnly })
        assertEquals("the Cloud viewer pages over the cloud tiles only, in the grid's order", listOf(gridId(2), gridId(4)), t.idsIn(shown))
    }

    /** A lazy grid crashes on a key given twice: whatever is moved, put back, emptied, removed or renumbered, the keys and the ids stay unique. */
    @Test
    fun noTwoItemsOfTheGridEverShareAKeyOrAnIdUnderRandomOperations() {
        val random = Random(20261231)
        val local = HashMap<Long, MediaItem>()
        val records = ArrayList<MovedItem>()
        val hidden = HashSet<String>()
        var next = 1
        repeat(2_000) {
            when (random.nextInt(8)) {
                0, 1 -> next++.let { local[it.toLong()] = phoneFile(it, id = it.toLong()) }
                // A move: the file leaves the library for Trash. Some ids collide on 63 bits.
                2, 3 -> local.keys.randomOrNull(random)?.let { id ->
                    val n = id.toInt()
                    local.remove(id)
                    records += moved(n, media = id, id = if (random.nextInt(6) == 0) gridId(n, head = 0x99L) else gridId(n), trashUntil = 77, movedAt = it.toLong())
                }
                // Put back: the same library id is live again; the record leaves the moved states.
                4 -> records.filter { it.inTrashUntilSec > 0 }.randomOrNull(random)?.let { r ->
                    records.remove(r)
                    local[r.mediaId] = phoneFile(r.mediaId.toInt(), id = r.mediaId)
                }
                // Trash emptied.
                5 -> records.indices.randomOrNull(random)?.let { k -> records[k] = records[k].copy(inTrashUntilSec = 0) }
                6 -> records.randomOrNull(random)?.let { hidden += it.objectId }
                // The library was rebuilt: an id a moved photo had now names another file.
                else -> records.randomOrNull(random)?.let { r -> local[r.mediaId] = phoneFile(next++, id = r.mediaId) }
            }
            val list = local.values.toList()
            val t = MovedTiles.of(records.shuffled(random), list, hidden)
            val merged = MovedTiles.merged(list, t, GridFilter.ALL)
            assertEquals(merged.size, keysOf(merged).toSet().size)
            assertEquals(merged.size, merged.map { it.id }.toSet().size)
            assertTrue(t.items.none { t.objectOf(it.id) in hidden })
        }
    }

    @Test
    fun aPhotoStillInTrashIsPutBackByItsFormerLibraryIdAndOneAndroidDeletedIsNot() {
        val t = MovedTiles.of(listOf(moved(1, media = 41, trashUntil = 99), moved(2, media = 42)), emptyList())
        val item = t.inTrash(gridId(1))!!
        assertEquals("the Restore request names the file in Trash", 41L, item.id)
        assertFalse(item.isCloudOnly)
        assertEquals("IMG_1.jpg", item.name)
        assertNull("gone from the phone: only the bucket has it", t.inTrash(gridId(2)))
        assertNull(t.inTrash(gridId(3)))
        assertNull(MovedTiles.EMPTY.inTrash(gridId(1)))
    }
}

package com.markfoundry.gallery.cloudgrid

import com.markfoundry.gallery.freeup.FreeUpDestination
import com.markfoundry.gallery.freeup.FreeUpMover
import com.markfoundry.gallery.freeup.FreeUpRecord
import com.markfoundry.gallery.freeup.FreeUpState
import com.markfoundry.gallery.freeup.storeIn
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.domain.BackupRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Which records of the free-up store are tiles of the Photos grid, and how a restore ends one. */
class MovedRecordsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val bucket = FreeUpDestination(FreeUpDestination.BUCKET_PREFIX + "a", "stamp-1", "", "Bucket", "")
    private val now = 1_000L

    private fun record(n: Int, state: FreeUpState, target: String = bucket.target, stamp: String = bucket.stamp, dest: String = "o/" + gridId(n), expires: Long = now + 900) = FreeUpRecord(
        target = target, stamp = stamp, mediaId = n.toLong(), key = "DCIM/Camera/IMG_$n.jpg", name = "IMG_$n.jpg", folder = "DCIM/Camera/", mime = "image/jpeg",
        video = false, untyped = false, sizeBytes = n * 1_000L, modifiedMs = 0, generation = 0, sha256 = "", destPath = dest, favorite = false,
        takenMs = T0 - n * DAY, group = "", state = state, trashedAt = 500L + n, expiresSec = expires,
    )

    private fun row(n: Int, key: String = "DCIM/Camera/IMG_$n.jpg", size: Long = n * 1_000L) = BackupRecord(key, size, 0, "o/" + gridId(n), 0)

    /** In Trash with other bytes than were checked: the bucket has the older version only, so the photo is not "in your bucket". */
    @Test
    fun aPhotoThatChangedAndWasThenTrashedIsNeverACloudTile() {
        val why = com.markfoundry.gallery.freeup.FreeUpWhy.CHANGED_THEN_TRASHED
        val left = record(1, FreeUpState.LEFT).copy(why = why)
        assertTrue(left.isChangedThenTrashed)
        assertEquals(emptyList<MovedItem>(), MovedRecords.of(listOf(left), bucket, now))
        // Whatever state such a record is later given, the reason alone keeps it out.
        for (state in listOf(FreeUpState.IN_TRASH, FreeUpState.FREED)) {
            assertEquals(state.name, emptyList<MovedItem>(), MovedRecords.of(listOf(record(1, state).copy(why = why)), bucket, now))
        }
        assertEquals(1, MovedRecords.of(listOf(record(1, FreeUpState.FREED)), bucket, now).size)
    }

    /** The key is not on this phone, or the consent is off: the moved photos are not shown, and that is said, never read as "none moved". */
    @Test
    fun whenTheBucketCannotBeReadTheMovedPhotosAreCountedNotForgotten() {
        val all = listOf(record(1, FreeUpState.FREED), record(2, FreeUpState.IN_TRASH, stamp = "stamp-0"), record(3, FreeUpState.VERIFIED), record(4, FreeUpState.FREED, target = "saf:tree", dest = "Backup/IMG_4.jpg"))
        var asked = 0
        val refused = MovedRecords.read(all, null, now) { _, _ -> asked++; emptyMap() }
        assertEquals("of any recovery code: none of them can be opened now", 2, refused.unshown)
        assertTrue(refused.items.isEmpty())
        assertEquals("the ledger is not read for photos that are not shown", 0, asked)
        val ok = MovedRecords.read(all, bucket, now) { _, _ -> asked++; emptyMap() }
        assertEquals(listOf(gridId(1)), ok.items.map { it.objectId })
        assertEquals(0, ok.unshown)
        assertEquals(1, asked)
        assertEquals("nothing moved: nothing to say", MovedRead.NONE, MovedRecords.read(listOf(record(3, FreeUpState.VERIFIED)), null, now) { _, _ -> emptyMap() })
    }

    @Test
    fun onlyWhatThisPhoneMovedToTheBucketInUseIsATile() {
        val all = FreeUpState.entries.mapIndexed { i, state -> record(i + 1, state) }
        val tiles = MovedRecords.of(all, bucket, now)
        assertEquals(listOf(FreeUpState.IN_TRASH, FreeUpState.FREED), tiles.map { t -> all.first { it.mediaId == t.mediaId }.state })
        assertEquals(all.filter(MovedRecords::isMoved).map { it.mediaId }, tiles.map { it.mediaId })
        val inTrash = tiles[0]
        assertEquals(gridId(inTrash.mediaId.toInt()), inTrash.objectId)
        assertEquals("IMG_${inTrash.mediaId}.jpg", inTrash.name)
        assertEquals("DCIM/Camera/", inTrash.folder)
        assertEquals(now + 900, inTrash.inTrashUntilSec)
        assertEquals(500L + inTrash.mediaId, inTrash.movedAtMs)
        assertEquals("gone from Trash: no time left in it", 0L, tiles[1].inTrashUntilSec)
    }

    @Test
    fun aPhotoWhoseDaysInTrashRanOutCountsAsGoneThoughItsRecordStillSaysInTrash() {
        val records = listOf(record(1, FreeUpState.IN_TRASH, expires = now), record(2, FreeUpState.IN_TRASH, expires = now - 5), record(3, FreeUpState.IN_TRASH, expires = now + 1), record(4, FreeUpState.IN_TRASH, expires = 0))
        assertEquals(listOf(0L, 0L, now + 1, 0L), MovedRecords.of(records, bucket, now).map { it.inTrashUntilSec })
        // So no "in Trash until" a day that passed, and no "Put back on this phone" for a file Android deleted.
        val tiles = MovedTiles.of(MovedRecords.of(records, bucket, now), emptyList())
        assertEquals(listOf(false, false, true, false), (1..4).map { tiles.inTrash(gridId(it)) != null })
    }

    @Test
    fun aRecordOfAnotherBucketAnotherRecoveryCodeOrADriveIsNotATile() {
        val records = listOf(
            record(1, FreeUpState.IN_TRASH, target = FreeUpDestination.BUCKET_PREFIX + "b"),
            record(2, FreeUpState.FREED, stamp = "stamp-2"),
            record(3, FreeUpState.FREED, target = "saf:tree", dest = "Backup/2026/IMG_3.jpg"),
            record(4, FreeUpState.FREED, dest = "Backup/IMG_4.jpg"),
        )
        assertEquals(emptyList<MovedItem>(), MovedRecords.of(records, bucket, now))
        assertEquals("no bucket in use: no tile", emptyList<MovedItem>(), MovedRecords.of(listOf(record(5, FreeUpState.FREED)), null, now))
        val drive = FreeUpDestination("saf:tree", "vol:1", "tree", "Drive", "1")
        assertEquals(emptyList<MovedItem>(), MovedRecords.of(listOf(record(5, FreeUpState.FREED)), drive, now))
    }

    @Test
    fun aCopyTheLookAfterTheMoveFoundGoneIsATileMarkedLost() {
        val gone = record(1, FreeUpState.IN_TRASH).copy(batch = FreeUpMover.goneBatchOf("move-1"), lookedAfter = true)
        val fine = record(2, FreeUpState.IN_TRASH).copy(batch = "move-1", lookedAfter = true)
        assertEquals(listOf(true, false), MovedRecords.of(listOf(gone, fine), bucket, now).map { it.lost })
    }

    /** The whole way: moved, Trash emptied, restored from the Cloud viewer. The restore's ledger row ends the record, and the tile is gone. */
    @Test
    fun aRestoreOfAMovedPhotoEndsItsRecordInTheSameStepSoThePhotoIsNotShownTwice() {
        val store = storeIn(tmp.root)
        store.put(listOf(record(1, FreeUpState.FREED), record(2, FreeUpState.IN_TRASH), record(3, FreeUpState.FREED), record(4, FreeUpState.VERIFIED)))
        val inner = MemoryLedger()
        val warned = ArrayList<String>()
        val ledger: BackupLedger = RestoreLedger(inner, { store }) { warned += it }
        fun tiles() = MovedTiles.of(MovedRecords.of(store.all(), bucket, now), emptyList()).items.size
        assertEquals(3, tiles())
        val before = RestoreLedger.epoch.get()

        // The restore's last step for the file: the row of the new file, wherever it was put, under the object it came from.
        ledger.record(bucket.target, row(1, key = "Pictures/Restored/IMG_1.jpg"))
        assertEquals("the row itself is written", "o/" + gridId(1), inner.records(bucket.target).getValue("Pictures/Restored/IMG_1.jpg").destPath)
        assertEquals(FreeUpState.RESTORED, store.get(bucket.target, 1)!!.state)
        assertEquals(2, tiles())
        assertEquals(before + 1, RestoreLedger.epoch.get())
        // One still in Trash that was restored from the bucket all the same.
        ledger.record(bucket.target, row(2))
        assertEquals(FreeUpState.RESTORED, store.get(bucket.target, 2)!!.state)
        assertEquals(1, tiles())
        // It is journalled: the app after a kill reads the same.
        assertEquals(FreeUpState.RESTORED, storeIn(tmp.root).get(bucket.target, 1)!!.state)

        // A row of a photo that was never moved, of a drive's copy, and of a record in another state change no record.
        ledger.record(bucket.target, row(9))
        ledger.record(bucket.target, BackupRecord("DCIM/Camera/IMG_3.jpg", 3_000, 0, "Backup/IMG_3.jpg", 0))
        ledger.record(bucket.target, row(4))
        assertEquals(listOf(FreeUpState.FREED, FreeUpState.VERIFIED), listOf(3L, 4L).map { store.get(bucket.target, it)!!.state })
        // A restore from another bucket whose object has the same path ends no record of this one.
        val here = listOf(record(7, FreeUpState.FREED))
        assertEquals(emptyList<FreeUpRecord>(), MovedRecords.restored(here, FreeUpDestination.BUCKET_PREFIX + "other", "o/" + gridId(7)))
        assertEquals(listOf(FreeUpState.RESTORED), MovedRecords.restored(here, bucket.target, "o/" + gridId(7)).map { it.state })
        assertEquals(1, tiles())
        assertTrue(warned.isEmpty())
    }

    @Test
    fun aRecordThatCannotBeWrittenNeverStopsTheRestoreAndItsRowStillHidesTheTile() {
        val inner = MemoryLedger()
        val warned = ArrayList<String>()
        val ledger = RestoreLedger(inner, { throw java.io.IOException("IMG_1.jpg") }) { warned += it }
        ledger.record(bucket.target, row(1))
        assertEquals(1, inner.records(bucket.target).size)
        assertEquals("the class of what was thrown, never its words", listOf("record: the move record of a restored file could not be written, IOException"), warned)
        // The record still says freed; the row the restore wrote is read by the grid, and the library has that file.
        val moved = MovedRecords.of(listOf(record(1, FreeUpState.FREED)), bucket, now)
        val copies = MovedRecords.copies(moved, inner.records(bucket.target))
        assertEquals(mapOf(gridId(1) to listOf(PhoneCopy("DCIM/Camera/IMG_1.jpg", 1_000))), copies)
        assertEquals(0, MovedTiles.of(moved, listOf(phoneFile(1, id = 77)), copies = copies).items.size)
    }

    @Test
    fun theLedgersRowsOfTheMovedObjectsAreTheirFilesByFolderAndName() {
        val moved = MovedRecords.of(listOf(record(1, FreeUpState.FREED), record(2, FreeUpState.FREED)), bucket, now)
        val rows = listOf(row(1, key = "Pictures/Restored/IMG_1.jpg#31"), row(1, key = "DCIM/Camera/IMG_1.jpg"), row(5), BackupRecord("x", 1, 0, "Backup/x", 0)).associateBy { it.key }
        assertEquals(
            mapOf(gridId(1) to setOf(PhoneCopy("Pictures/Restored/IMG_1.jpg", 1_000), PhoneCopy("DCIM/Camera/IMG_1.jpg", 1_000))),
            MovedRecords.copies(moved, rows).mapValues { it.value.toSet() },
        )
        assertEquals(emptyMap<String, List<PhoneCopy>>(), MovedRecords.copies(emptyList(), rows))
    }

    @Test
    fun theLedgerIsReadOnceADestinationAndAgainAfterARestoreAtMostEveryHalfMinute() {
        var reads = 0
        var clock = 0L
        var rows = mapOf("DCIM/Camera/IMG_1.jpg" to row(1))
        val copies = MovedCopies({ reads++; rows }, { clock })
        val moved = MovedRecords.of(listOf(record(1, FreeUpState.FREED), record(2, FreeUpState.FREED)), bucket, now)
        assertEquals(setOf(gridId(1)), copies.of("t", moved, 0).keys)
        repeat(50) { copies.of("t", moved, 0) }
        assertEquals("a move reads the records twice a second: the ledger is not read with them", 1, reads)
        rows = rows + ("DCIM/Camera/IMG_2.jpg" to row(2))
        clock = 1_000
        assertEquals("a restore wrote a row a moment after the last read: not yet", setOf(gridId(1)), copies.of("t", moved, 1).keys)
        clock = MovedCopies.EVERY_MS
        assertEquals(setOf(gridId(1), gridId(2)), copies.of("t", moved, 1).keys)
        assertEquals(2, reads)
        assertEquals("another destination is read at once", 3, copies.of("u", moved, 1).let { reads })
    }
}

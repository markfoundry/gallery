package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.library.PhonePlace
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupSource
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Already on this phone" (design 3.4) on a fake library: each tier, the redacted view, the bracketed read, Trash and the cap. The rule
 * under every test: a name, a date or a size is never proof, and any doubt restores the file rather than skipping it.
 */
class LocalMatchTest {
    private val phone = FakeRestorePhone()
    private val keys = CloudKeys(CloudRepo.newMaster())
    private val idOf: (BackupSource) -> String = { CloudKeys.hex(keys.id(it.key, it.sizeBytes, it.modifiedMs)) }
    private val records = HashMap<String, BackupRecord>()

    private fun match(cap: Int = LocalMatch.CANDIDATES) = LocalMatch(phone, records, idOf, cap)

    private fun bytes(size: Int, seed: Int) = Random(seed).nextBytes(size)

    private fun sha(b: ByteArray) = CloudKeys.hex(MessageDigest.getInstance("SHA-256").digest(b))

    /** An object id no library file has (built at run time: no literal that looks like a key). */
    private fun otherId(n: Int) = CloudKeys.hex(MessageDigest.getInstance("SHA-256").digest("other $n".toByteArray()))

    private fun entry(
        id: String = otherId(1),
        name: String = "IMG_1.jpg",
        folder: String = "DCIM/Camera/",
        size: Long,
        modifiedMs: Long = 1_600_000_000_000L,
        takenMs: Long = 1_690_000_000_000L,
        sha256: String?,
    ) = CloudEntry(id, name, folder, "image/jpeg", size, modifiedMs, takenMs, 0, 0, false, sha256, true, 1_700_000_000_000L)

    private fun sourceOf(row: PhoneRow): BackupSource = phone.sources().single { it.mediaId == row.mediaId }

    // ------------------------------------------------------------------------------------------------------------- tier A

    @Test
    fun aLedgerRowNamingTheObjectFindsItsFileWhileTheFileIsAsTheRowSays() {
        val row = phone.add("IMG_1.jpg", bytes(500, 1), modifiedMs = 1_700_000_000_000L)
        val s = sourceOf(row)
        // A restored file: its key and time are not the ones the object's id was made of, only the ledger row ties them.
        val id = otherId(7)
        records[s.key] = BackupRecord(s.key, s.sizeBytes, s.modifiedMs, "o/$id", 1L)
        val found = match().find(entry(id = id, size = 500, sha256 = null))
        assertEquals(Found.Here("DCIM/Camera/", How.LEDGER), found)
        assertTrue("the ledger tier reads no file", phone.reads.isEmpty())
        assertTrue(match().isHereCheaply(id))
        // The file was edited since (an older copy of it is in the bucket): the row no longer says what the file is.
        phone.edit(row.mediaId, bytes(500, 2), modifiedMs = 1_700_000_100_000L)
        assertEquals(Found.NeedsDownload, match().find(entry(id = id, size = 500, sha256 = null)))
        assertFalse(match().isHereCheaply(id))
    }

    // ------------------------------------------------------------------------------------------------------------- tier B

    @Test
    fun theIdABackupWouldGiveAFileNowFindsItAndAsksForTheLedgerRowItLacks() {
        val row = phone.add("IMG_2.jpg", bytes(400, 3))
        val s = sourceOf(row)
        val found = match().find(entry(id = idOf(s), size = 400, sha256 = null))
        assertEquals(Found.Here("DCIM/Camera/", How.ID, newRow = s), found)
        assertTrue(phone.reads.isEmpty())
        // With its row in the ledger there is nothing to write.
        records[s.key] = BackupRecord(s.key, s.sizeBytes, s.modifiedMs, "o/" + idOf(s), 1L)
        assertEquals(Found.Here("DCIM/Camera/", How.LEDGER), match().find(entry(id = idOf(s), size = 400, sha256 = null)))
    }

    @Test
    fun twoFilesThatShareAFolderAndANameAreToldApart() {
        // The phone and a memory card both have DCIM/Camera/IMG_3.jpg: a backup keys them "key#id", and the id of each is its own.
        val a = phone.add("IMG_3.jpg", bytes(300, 4), id = 11)
        val b = phone.add("IMG_3.jpg", bytes(300, 5), id = 12)
        val sa = sourceOf(a)
        val sb = sourceOf(b)
        assertEquals("DCIM/Camera/IMG_3.jpg#11", sa.key)
        assertEquals(Found.Here("DCIM/Camera/", How.ID, newRow = sb), match().find(entry(id = idOf(sb), size = 300, sha256 = null)))
        // The id of the plain key is neither file's.
        val plain = idOf(sa.copy(key = "DCIM/Camera/IMG_3.jpg"))
        assertEquals(Found.NeedsDownload, match().find(entry(id = plain, size = 300, sha256 = null)))
    }

    @Test
    fun aFileInTrashIsNeverFoundByTheCheapTiers() {
        val row = phone.add("IMG_4.jpg", bytes(200, 6), trashed = true)
        val asIfLive = BackupSource("DCIM/Camera/IMG_4.jpg", "IMG_4.jpg", "DCIM/Camera/", 200, row.modifiedMs, row.takenMs, row.mediaId, "image/jpeg")
        assertFalse(match().isHereCheaply(idOf(asIfLive)))
        assertEquals(Found.NeedsDownload, match().find(entry(id = idOf(asIfLive), size = 200, sha256 = null)))
    }

    // ------------------------------------------------------------------------------------------------------------- tier C

    @Test
    fun aFileWhoseBytesHashToTheEntrysIsHereAndGetsTheLedgerRowItLacks() {
        val data = bytes(1000, 7)
        val row = phone.add("Copy of holiday.jpg", data, folder = "Pictures/", modifiedMs = 1_710_000_000_000L)
        phone.add("IMG_9.jpg", bytes(1000, 8))
        val found = match().find(entry(size = 1000, sha256 = sha(data)))
        assertEquals(Found.Here("Pictures/", How.CONTENT, newRow = sourceOf(row)), found)
        val s = sourceOf(row)
        records[s.key] = BackupRecord(s.key, s.sizeBytes, s.modifiedMs, "o/" + otherId(3), 1L)
        assertEquals("a file the ledger has as it is now needs no row", Found.Here("Pictures/", How.CONTENT), match().find(entry(size = 1000, sha256 = sha(data))))
    }

    @Test
    fun theSameFolderNameSizeAndDateWithOtherBytesIsNotAMatch() {
        // Everything a look at the list can compare is the same; only the bytes differ.
        phone.add("IMG_1.jpg", bytes(800, 9), modifiedMs = 1_700_000_000_000L, takenMs = 1_690_000_000_000L)
        val e = entry(name = "IMG_1.jpg", size = 800, modifiedMs = 1_700_000_001_000L, takenMs = 1_690_000_000_000L, sha256 = sha(bytes(800, 10)))
        assertEquals(Found.NotHere, match().find(e))
        assertEquals(PhonePlace.NotFound, match().place(e, byContent = true))
    }

    @Test
    fun aCopyBackedUpWithoutLocationAccessMatchesTheRedactedViewAndEarnsNoLedgerRow() {
        val original = bytes(600, 11)
        val redacted = bytes(600, 12)
        phone.add("IMG_5.jpg", original, redacted = redacted)
        val found = match().find(entry(size = 600, sha256 = sha(redacted)))
        assertEquals(Found.Here("DCIM/Camera/", How.REDACTED, newRow = null), found)
        assertEquals("the original first, the redacted view second", listOf(View.ORIGINAL, View.REDACTED), phone.reads.map { it.second })
    }

    @Test
    fun theRedactedViewIsReadOnlyAfterAnOriginalReadThatDidNotMatch() {
        val redacted = bytes(600, 14)
        val row = phone.add("IMG_6.jpg", bytes(600, 13), redacted = redacted)
        phone.unreadable = setOf(row.mediaId)
        assertEquals(Found.NotHere, match().find(entry(size = 600, sha256 = sha(redacted))))
        assertEquals("an original that could not be read is never stood in for by the redacted view", listOf(row.mediaId to View.ORIGINAL), phone.reads)
        // An original that matched needs no second read.
        phone.unreadable = emptySet()
        phone.reads.clear()
        val data = bytes(700, 15)
        phone.add("IMG_7.jpg", data, redacted = bytes(700, 16))
        match().find(entry(size = 700, sha256 = sha(data)))
        assertEquals(listOf(View.ORIGINAL), phone.reads.map { it.second })
    }

    @Test
    fun anOriginalMatchBeatsARedactedOneAndALibraryFileBeatsOneInTrash() {
        val data = bytes(900, 17)
        phone.add("IMG_8.jpg", bytes(900, 18), redacted = data, takenMs = 1_690_000_000_000L)
        val exact = phone.add("other.jpg", data, folder = "Download/", takenMs = 1_000L)
        assertEquals(Found.Here("Download/", How.CONTENT, newRow = sourceOf(exact)), match().find(entry(name = "IMG_8.jpg", size = 900, sha256 = sha(data))))
        phone.items.clear()
        phone.reads.clear()
        phone.add("IMG_8.jpg", data, trashed = true)
        val live = phone.add("kept.jpg", bytes(900, 19), redacted = data)
        assertEquals(Found.Here("DCIM/Camera/", How.REDACTED), match().find(entry(name = "IMG_8.jpg", size = 900, sha256 = sha(data))))
        assertEquals(live.mediaId, phone.reads.first().first)
    }

    // ------------------------------------------------------------------------------------------------------------- bracketed reads

    @Test
    fun aRowThatChangesWhileItIsReadIsReadAgainAndOneThatKeepsChangingIsNotAMatch() {
        val data = bytes(500, 20)
        val row = phone.add("IMG_1.jpg", data)
        var changes = 1
        phone.duringRead = { item, _ -> if (changes-- > 0) phone.touch(item.row.mediaId) }
        assertEquals(Found.Here("DCIM/Camera/", How.CONTENT, newRow = sourceOf(phone.item(row.mediaId).row)), match().find(entry(size = 500, sha256 = sha(data))))
        assertEquals("read once more after the change", 2, phone.reads.size)

        phone.reads.clear()
        phone.duringRead = { item, _ -> phone.touch(item.row.mediaId) }
        assertEquals(Found.NotHere, match().find(entry(size = 500, sha256 = sha(data))))
        assertEquals("tried three times, then left as not a match", LocalMatch.TRIES, phone.reads.count { it.second == View.ORIGINAL })
    }

    @Test
    fun bytesWrittenDuringTheReadNeverCountEvenWhenTheyHashToTheEntry() {
        val wanted = bytes(500, 21)
        val row = phone.add("IMG_1.jpg", bytes(500, 22))
        // Another app writes the wanted bytes into the file while it is read: the row moves on, so what was read is thrown away.
        phone.duringRead = { item, _ ->
            if (item.bytes !== wanted) {
                item.bytes = wanted
                phone.touch(row.mediaId)
            }
        }
        val found = match().find(entry(size = 500, sha256 = sha(wanted)))
        // The second read sees the row as it stays: that one is a real match of the file as it is now.
        assertEquals(Found.Here("DCIM/Camera/", How.CONTENT, newRow = sourceOf(phone.item(row.mediaId).row)), found)
        assertEquals(2, phone.reads.size)
    }

    @Test
    fun aRowThatGoesOrIsShortDuringTheReadIsNotAMatch() {
        val data = bytes(500, 23)
        val row = phone.add("IMG_1.jpg", data)
        phone.duringRead = { _, _ -> phone.items.remove(row.mediaId) }
        assertEquals(Found.NotHere, match().find(entry(size = 500, sha256 = sha(data))))
        phone.duringRead = null
        val cut = phone.add("IMG_2.jpg", data)
        // The row says 500 bytes and the read gives fewer: a file being written.
        phone.item(cut.mediaId).bytes = data.copyOf(499)
        assertEquals(Found.NotHere, match().find(entry(size = 500, sha256 = sha(data.copyOf(499)))))
    }

    @Test
    fun eachRowIsReadOnceARestoreWhileItStaysAsItWas() {
        val data = bytes(500, 24)
        phone.add("a.jpg", bytes(500, 25))
        phone.add("b.jpg", bytes(500, 26))
        val m = match()
        m.find(entry(id = otherId(1), size = 500, sha256 = sha(data)))
        m.find(entry(id = otherId(2), size = 500, sha256 = sha(data)))
        val originals = phone.reads.filter { it.second == View.ORIGINAL }
        assertEquals("two rows, each read as the original once", 2, originals.size)
        assertEquals(2, originals.toSet().size)
    }

    // ------------------------------------------------------------------------------------------------------------- Trash

    @Test
    fun aMatchOnlyInTrashIsLeftOutAndCountedNotRestoredNorRecorded() {
        val data = bytes(500, 27)
        phone.add(".trashed-1800000000-IMG_1.jpg", data, trashed = true)
        assertEquals(Found.InTrash, match().find(entry(size = 500, sha256 = sha(data))))
        assertEquals(PhonePlace.InTrash, match().place(entry(size = 500, sha256 = sha(data)), byContent = true))
    }

    // ------------------------------------------------------------------------------------------------------------- the cap

    @Test
    fun atMostEightRowsOfTheSizeAreReadAndAMatchPastThemIsRestored() {
        val data = bytes(500, 28)
        // Nine rows of the size, none of the entry's name: the newest come first, so the oldest one, the real copy, is ninth.
        val real = phone.add("copy.jpg", data, id = 1)
        for (i in 2..9) phone.add("other_$i.jpg", bytes(500, 100 + i), id = i.toLong())
        assertEquals(Found.NotHere, match().find(entry(name = "IMG_1.jpg", size = 500, sha256 = sha(data))))
        assertEquals(LocalMatch.CANDIDATES, phone.reads.count { it.second == View.ORIGINAL })
        assertFalse(phone.reads.any { it.first == real.mediaId })
        // The same row under the entry's name is read first, and found.
        phone.reads.clear()
        phone.items.remove(real.mediaId)
        phone.add("IMG_1.jpg", data, id = 1)
        assertTrue(match().find(entry(name = "IMG_1.jpg", size = 500, sha256 = sha(data))) is Found.Here)
        assertEquals(1L, phone.reads.first().first)
    }

    // ------------------------------------------------------------------------------------------------------------- tier D

    @Test
    fun anEntryWithNoHashIsDownloadedThenComparedAsTierC() {
        val data = bytes(500, 29)
        val row = phone.add("IMG_1.jpg", data)
        val e = entry(size = 500, sha256 = null)
        val m = match()
        assertEquals(Found.NeedsDownload, m.find(e))
        assertTrue("nothing is read before the download", phone.reads.isEmpty())
        assertEquals(Found.Here("DCIM/Camera/", How.CONTENT, newRow = sourceOf(row)), m.matchDownloaded(e, sha(data)))
        assertEquals(Found.NotHere, m.matchDownloaded(e, sha(bytes(500, 30))))
        phone.item(row.mediaId).row = phone.item(row.mediaId).row.copy(trashed = true)
        assertEquals(Found.InTrash, match().matchDownloaded(e, sha(data)))
        assertEquals(PhonePlace.NotChecked, match().place(e, byContent = true))
    }

    // ------------------------------------------------------------------------------------------------------------- cannot tell

    @Test
    fun aPhoneThatCannotTellSkipsNothingAndRestoresNothing() {
        val data = bytes(500, 31)
        phone.add("IMG_1.jpg", data)
        val e = entry(size = 500, sha256 = sha(data))
        phone.everything = false
        assertEquals("partial photo access", Found.CannotTell, match().find(e))
        phone.everything = true
        phone.originals = false
        assertEquals("location access off", Found.CannotTell, match().find(e))
        assertEquals(Found.CannotTell, match().matchDownloaded(e, sha(data)))
        phone.originals = true
        phone.locationLostOnRead = true
        assertEquals("location access taken back during the read: never a redacted read instead", Found.CannotTell, match().find(e))
        assertTrue(phone.reads.none { it.second == View.REDACTED })
        phone.locationLostOnRead = false
        phone.sizeQueryFails = true
        assertEquals("MediaStore did not answer", Found.CannotTell, match().find(e))
        phone.sizeQueryFails = false
        phone.libraryFails = true
        assertEquals(Found.CannotTell, match().find(e))
        assertFalse(match().isHereCheaply(e.id))
        assertEquals(PhonePlace.NotChecked, match().place(e, byContent = false))
    }

    @Test
    fun placeSaysWhereAndHowFarItLooked() {
        val data = bytes(500, 32)
        val row = phone.add("IMG_1.jpg", data, folder = "DCIM/Trip/")
        val s = sourceOf(row)
        assertEquals(PhonePlace.Here("DCIM/Trip/"), match().place(entry(id = idOf(s), size = 500, sha256 = null), byContent = false))
        val byHash = entry(size = 500, sha256 = sha(data))
        assertEquals(PhonePlace.NotChecked, match().place(byHash, byContent = false))
        assertTrue(phone.reads.isEmpty())
        assertEquals(PhonePlace.Here("DCIM/Trip/"), match().place(byHash, byContent = true))
        assertEquals(PhonePlace.NotFound, match().place(entry(size = 500, sha256 = sha(bytes(500, 33))), byContent = true))
    }
}

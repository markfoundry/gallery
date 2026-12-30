package com.markfoundry.gallery.backup.cloud.restore

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.data.Access
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.restore.NoLocationAccess
import com.markfoundry.sealedbucket.backup.cloud.restore.PhoneFull
import com.markfoundry.sealedbucket.backup.cloud.restore.RowState
import com.markfoundry.sealedbucket.backup.cloud.restore.View
import java.io.IOException
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The phone port of a restore over a fake MediaStore ([FakeRestoreStore]): a restored file goes only into a new hidden row of this app, in the folder
 * it came from or under Pictures/Restored/; nothing shown and nothing of another app is ever written, published or deleted; a hidden row's length
 * is its file's; a published row reads back as a backup sees it; every failure is an IOException. The MediaStore calls themselves are checked on
 * the emulator (docs/CLOUD_BACKUP.md section 13).
 */
class AndroidRestorePhoneTest {
    private val store = FakeRestoreStore()
    private val phone = AndroidRestorePhone(store)
    private val own = store.ownPackage

    private fun entry(name: String = "IMG_1.jpg", folder: String = "DCIM/Camera/", mime: String = "image/jpeg", size: Long = 10, takenMs: Long = 1_690_000_000_000) =
        CloudEntry("%064x".format(7), name, folder, mime, size, 1_700_000_000_000, takenMs, 0, 0, false, null, true, 1_700_000_000_000)

    private fun writeAll(uri: String, bytes: ByteArray) = phone.open(uri)!!.use { f ->
        f.write(0, bytes, 0, bytes.size)
        f.sync()
    }

    private inline fun refused(what: String, block: () -> Unit) {
        try {
            block()
            fail("$what: should have been refused")
        } catch (e: IOException) {
            // refused, as an IOException (the only kind the engine classifies)
        }
    }

    // ------------------------------------------------------------------------------------------------------------- creating

    @Test
    fun aNewRowIsHiddenOfThisAppInTheFolderItCameFromWithItsNameTypeAndDateTaken() {
        val uri = phone.create(entry())
        val r = store.rows.getValue(AndroidRestorePhone.idOf(uri)!!).row
        assertTrue(r.pending)
        assertEquals(own, r.owner)
        assertEquals("DCIM/Camera/", r.relativePath)
        assertEquals("IMG_1.jpg", r.name)
        assertEquals(StoreTable.IMAGES, store.inserts.single().table)
        assertEquals("image/jpeg", store.inserts.single().mime)
        assertEquals(1_690_000_000_000, store.inserts.single().takenMs)
        // No date taken in the list: none is given (MediaStore's own scan decides).
        phone.create(entry(name = "IMG_2.png", mime = "image/png", takenMs = 0))
        assertEquals(0, store.inserts.last().takenMs)
        phone.create(entry(name = "VID_3.mp4", mime = "video/mp4", folder = "DCIM/Camera"))
        assertEquals(StoreTable.VIDEO, store.inserts.last().table)
        assertEquals("a folder is always given with its last slash", "DCIM/Camera/", store.inserts.last().folder)
        phone.create(entry(name = "a.jpg", folder = "Download/Chats/"))
        assertEquals("Download/ takes any type only through the Files table", StoreTable.FILES, store.inserts.last().table)
    }

    @Test
    fun aFolderAndroidRefusesGoesUnderPicturesRestoredAndThenToPicturesRestored() {
        store.refused = setOf("Android/media/com.chat/Media/")
        phone.create(entry(folder = "Android/media/com.chat/Media/"))
        assertEquals("Pictures/Restored/Android/media/com.chat/Media/", store.inserts.last().folder)
        store.refused = setOf("Movies/Trips/", "Pictures/Restored/Movies/Trips/")
        phone.create(entry(folder = "Movies/Trips/"))
        assertEquals("Pictures/Restored/", store.inserts.last().folder)
        assertEquals(listOf("Pictures/Restored/"), AndroidRestorePhone.foldersFor(""))
        assertEquals(listOf("Pictures/Restored/"), AndroidRestorePhone.foldersFor("/"))
        assertEquals("no path is ever built from a . or .. part", listOf("Pictures/Restored/"), AndroidRestorePhone.foldersFor("DCIM/../../data/"))
        assertEquals(listOf("Top/", "Pictures/Restored/Top/", "Pictures/Restored/"), AndroidRestorePhone.foldersFor("Top"))
        assertEquals("under Pictures the Files table is not needed", StoreTable.IMAGES, AndroidRestorePhone.tableFor("Pictures/Restored/Download/a/", "image/jpeg"))
        // Every folder refused: not written, never a guess at another place.
        store.refused = setOf("X/", "Pictures/Restored/X/", "Pictures/Restored/")
        refused("every folder refused") { phone.create(entry(folder = "X/")) }
    }

    @Test
    fun aFullPhoneOrAFailingMediaStoreIsAnIOExceptionAndNoOtherFolderIsTriedForIt() {
        store.insertFails = PhoneFull()
        try {
            phone.create(entry())
            fail()
        } catch (e: PhoneFull) {
        }
        store.insertFails = IOException("no answer")
        refused("no answer") { phone.create(entry()) }
        assertTrue("a failure that is not a refused folder tries no other folder", store.inserts.isEmpty())
    }

    @Test
    fun aNameTakenInTheFolderIsNeverOverwrittenTheNewFileGetsARowOfItsOwn() {
        val old = Random(1).nextBytes(500)
        val oldId = store.add("IMG_1.jpg", old)
        val uri = phone.create(entry())
        val new = Random(2).nextBytes(400)
        writeAll(uri, new)
        val shown = phone.publish(uri)
        assertNotEquals(oldId, shown.mediaId)
        assertEquals("IMG_1 (1).jpg", shown.name)
        assertArrayEquals("the file that had the name is as it was", old, store.bytesOf(oldId))
        assertArrayEquals(new, store.bytesOf(shown.mediaId))
    }

    @Test
    fun aPhoneThatAnswersAnInsertWithTheRowAlreadyThereIsNeverWrittenTo() {
        val old = Random(1).nextBytes(500)
        val oldId = store.add("IMG_1.jpg", old)
        val mine = store.add("IMG_1.jpg", old, folder = "Pictures/Restored/DCIM/Camera/", owner = own)
        store.insertReturnsTaken = true
        refused("an insert that answers a row already there") { phone.create(entry()) }
        refused("this app's own shown row is not taken either") { phone.create(entry(folder = "Pictures/Restored/DCIM/Camera/")) }
        assertArrayEquals("the file that had the name is as it was", old, store.bytesOf(oldId))
        assertArrayEquals(old, store.bytesOf(mine))
        assertTrue("nothing was opened to write", store.syncs.isEmpty())
    }

    // ------------------------------------------------------------------------------------------------------------- the guards

    @Test
    fun onlyAHiddenRowOfThisAppIsEverOpenedPublishedOrDeleted() {
        for (unguarded in listOf(false, true)) {
            // unguarded: a MediaStore call whose selection was lost. The port refuses by itself then too.
            store.unguarded = unguarded
            val shownOfOurs = store.add("A.jpg", byteArrayOf(1, 2, 3), owner = own)
            val hiddenOfOthers = store.add("B.jpg", byteArrayOf(4, 5, 6), owner = "com.other.app", pending = true)
            val shownOfOthers = store.add("C.jpg", byteArrayOf(7, 8, 9))
            for (id in listOf(shownOfOurs, hiddenOfOthers, shownOfOthers)) {
                val uri = store.uriOf(id)
                val before = store.rows.getValue(id).row
                assertNull("open [$unguarded $id]", phone.open(uri))
                refused("publish $id") { phone.publish(uri) }
                refused("delete $id") { phone.delete(uri) }
                assertEquals("the row is as it was [$unguarded $id]", before, store.rows.getValue(id).row)
            }
            // Another app's row is not the restore's, whatever Uri the queue holds.
            assertEquals(RowState.Gone, phone.look(store.uriOf(hiddenOfOthers)))
            assertEquals(RowState.Gone, phone.look(store.uriOf(shownOfOthers)))
            // A hidden row of this app is: deleted, and a row that is gone already is fine.
            val mine = phone.create(entry(name = "D$unguarded.jpg"))
            phone.delete(mine)
            assertNull(store.row(mine))
            phone.delete(mine)
        }
    }

    @Test
    fun theRealCallsPublishAndDeleteOnlyAHiddenRowOfThisAppAndOpenFilesWithoutTruncating() {
        val source = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/restore/AndroidRestorePhone.kt" }.second)
        val store = source.substringAfter("internal class ResolverStore(")
        assertTrue(store.contains("""HIDDEN_OF_THIS_APP = "${'$'}{C.IS_PENDING} = 1 AND ${'$'}{C.OWNER_PACKAGE_NAME} = ?""""))
        assertTrue(store.contains("override fun publish(uri: String): Int = resolver.update(Uri.parse(uri), ContentValues().apply { put(C.IS_PENDING, 0) }, hiddenOfThisApp())"))
        assertTrue(store.contains("override fun deleteHidden(uri: String): Int = resolver.delete(Uri.parse(uri), hiddenOfThisApp())"))
        assertTrue(store.contains("args(HIDDEN_OF_THIS_APP, arrayOf(ownPackage), trashed = MediaStore.MATCH_INCLUDE, pending = MediaStore.MATCH_INCLUDE)"))
        // One update and one delete in the whole file, both those; files are opened "rw" (never "w", "wt" or "rwt", which cut a file on open).
        assertEquals(1, Regex("""resolver\.update\(""").findAll(source).count())
        assertEquals(1, Regex("""resolver\.delete\(""").findAll(source).count())
        assertEquals(listOf("\"rw\""), Regex("""openFileDescriptor\([^,]+,\s*("[a-z]+")""").findAll(source).map { it.groupValues[1] }.toList())
        assertTrue("a new row is hidden", store.contains("put(C.IS_PENDING, 1)"))
        // The file's time: the path is asked for with the same selection, so only a hidden row of this app's own has one, and the time is read back.
        assertTrue(store.contains("resolver.query(Uri.parse(uri), arrayOf(C.DATA), hiddenOfThisApp(), null)"))
        assertTrue(store.contains("return file.setLastModified(timeMs) && abs(file.lastModified() - timeMs) < FILE_TIME_SLACK_MS"))
        assertEquals("one path look-up in the file", 1, Regex("""arrayOf\(C\.DATA\)""").findAll(source).count())
    }

    @Test
    fun theDateIsSetOnlyOnTheFileOfAHiddenRowOfThisAppAndANoIsNeverAThrow() {
        val uri = phone.create(entry())
        writeAll(uri, Random(9).nextBytes(10))
        val id = AndroidRestorePhone.idOf(uri)!!
        assertTrue(phone.keepDate(uri, 1_690_000_000_000))
        assertEquals(1_690_000_000_000, store.fileTimes[id])
        assertEquals("the publish scan takes it as DATE_MODIFIED", 1_690_000_000_000, phone.publish(uri).modifiedMs)
        // Shown now (this app's own), another app's shown row and its hidden one: never touched, even by a store whose selection was lost.
        store.unguarded = true
        val others = listOf(store.add("IMG_9.jpg", ByteArray(5)), store.add("IMG_8.jpg", ByteArray(0), pending = true)).map { store.uriOf(it) }
        for (u in listOf(uri) + others) assertFalse(u, phone.keepDate(u, 1_700_000_000_000))
        assertEquals(mapOf(id to 1_690_000_000_000), store.fileTimes.toMap())
        assertFalse("a row that is gone", phone.keepDate("content://media/external_primary/images/media/424242", 1_700_000_000_000))
        store.unguarded = false
        // No date, a refusal of the file layer, a MediaStore that fails: false, never a throw.
        val next = phone.create(entry(name = "IMG_2.jpg"))
        assertFalse(phone.keepDate(next, 0))
        store.fileTimeRefused = true
        assertFalse(phone.keepDate(next, 1_690_000_000_000))
        store.fileTimeRefused = false
        store.rowFails = SecurityException("refused")
        assertFalse(phone.keepDate(next, 1_690_000_000_000))
        store.rowFails = null
        assertEquals(setOf(id), store.fileTimes.keys)
    }

    // ------------------------------------------------------------------------------------------------------------- the hidden file

    @Test
    fun aHiddenRowsLengthIsItsFilesNotTheSizeColumn() {
        val uri = phone.create(entry())
        writeAll(uri, Random(3).nextBytes(300_000))
        assertEquals("MediaStore does not keep SIZE for a hidden row", 0, store.rows.getValue(AndroidRestorePhone.idOf(uri)!!).row.sizeBytes)
        assertEquals(RowState.Pending(300_000), phone.look(uri))
    }

    @Test
    fun theHiddenFileWritesAtItsOffsetsCutsOnlyShorterReadsFromItsStartAndSyncs() {
        val uri = phone.create(entry())
        val a = Random(4).nextBytes(1000)
        val b = Random(5).nextBytes(700)
        phone.open(uri)!!.use { f ->
            f.write(1000, b, 0, b.size)
            f.write(0, a, 0, a.size)
            f.sync()
            assertEquals(1700, f.length())
            assertArrayEquals(a + b, f.read().readBytes())
            f.cut(1200)
            assertArrayEquals((a + b).copyOf(1200), f.read().readBytes())
            f.cut(5000)
            assertEquals("a cut never makes a file longer", 1200, f.length())
        }
        assertEquals(1, store.syncs.size)
        store.fullAt = 2000
        phone.open(uri)!!.use { f ->
            try {
                f.write(1200, a, 0, a.size)
                fail()
            } catch (e: PhoneFull) {
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------- publish

    @Test
    fun aPublishChangesOneRowAndReadsBackWhatABackupSeesTheKeyAndTheModifiedTimeAfterIt() {
        // The same folder and name on a memory card: a backup keys both files "key#id".
        val card = store.add("IMG_1 (1).jpg", ByteArray(9), volume = "1234-abcd")
        store.add("IMG_1.jpg", ByteArray(5))
        val uri = phone.create(entry())
        writeAll(uri, Random(6).nextBytes(321))
        store.clockSec = 1_860_000_123L
        val shown = phone.publish(uri)
        assertEquals("IMG_1 (1).jpg", shown.name)
        assertEquals("DCIM/Camera/IMG_1 (1).jpg#${shown.mediaId}", shown.key)
        assertEquals("the other file of that key keeps its own", card, AndroidRestorePhone.sourcesOf(store.library()).single { it.key == "DCIM/Camera/IMG_1 (1).jpg#$card" }.mediaId)
        assertEquals(321, shown.sizeBytes)
        assertEquals("DATE_MODIFIED read after the publish (no file time was set: the scan's own)", 1_860_000_123_000, shown.modifiedMs)
        assertEquals(RowState.Published(shown), phone.look(uri))
        // A publish that says it changed no row (or two) is not a publish.
        for (answer in listOf(0, 2)) {
            val other = phone.create(entry(name = "IMG_9$answer.jpg"))
            store.publishAnswer = answer
            refused("$answer rows changed") { phone.publish(other) }
        }
        store.publishAnswer = null
        refused("a shown row is not published again") { phone.publish(uri) }
    }

    @Test
    fun aRowAloneInItsFolderAndNameHasThePlainKey() {
        val uri = phone.create(entry(name = "PXL_1.jpg", folder = "Pictures/Trips/"))
        writeAll(uri, ByteArray(12))
        assertEquals("Pictures/Trips/PXL_1.jpg", phone.publish(uri).key)
    }

    // ------------------------------------------------------------------------------------------------------------- reads

    @Test
    fun theOriginalIsReadOnlyWithLocationAccessAndTheViewWithoutTheLocationIsMediaStores() {
        val plain = Random(7).nextBytes(64)
        val redacted = plain.copyOf().also { it[10] = 0 }
        val id = store.add("G.jpg", plain, redacted = redacted)
        val row = phone.sameSize(64).single()
        assertEquals(id, row.mediaId)
        assertEquals(plain.size.toLong(), phone.hash(row, View.ORIGINAL).size)
        assertNotEquals(phone.hash(row, View.ORIGINAL).sha256, phone.hash(row, View.REDACTED).sha256)
        store.location = false
        assertFalse(phone.readsOriginals())
        try {
            phone.hash(row, View.ORIGINAL)
            fail()
        } catch (e: NoLocationAccess) {
        }
        store.location = true
        store.openReadFails = UnsupportedOperationException("no original without the permission")
        try {
            phone.hash(row, View.ORIGINAL)
            fail()
        } catch (e: NoLocationAccess) {
        }
        store.openReadFails = SecurityException("refused")
        try {
            phone.hash(row, View.ORIGINAL)
            fail()
        } catch (e: NoLocationAccess) {
            fail("with the permission held a refusal is a read that failed, not location access taken back")
        } catch (e: IOException) {
        }
    }

    @Test
    fun sameSizeRowsIncludeTrashButNoHiddenRowAndRowsAreLookedUpAgainAsTheyAreNow() {
        store.add("A.jpg", ByteArray(50))
        store.add("B.jpg", ByteArray(50), trashed = true)
        store.add("C.jpg", ByteArray(50), owner = own, pending = true)
        store.add("D.jpg", ByteArray(51))
        val rows = phone.sameSize(50)
        assertEquals(listOf("A.jpg", "B.jpg"), rows.map { it.name })
        assertTrue(rows[1].trashed)
        val a = rows[0]
        assertEquals(a, phone.row(a))
        store.rows.getValue(a.mediaId).let { it.row = it.row.copy(generation = it.row.generation + 1) }
        assertNotEquals("a changed row reads changed", a, phone.row(a))
        store.rows.remove(a.mediaId)
        assertNull(phone.row(a))
    }

    @Test
    fun accessIsFullPhotoAccessAndTheLibraryIsKeyedAsABackupKeysIt() {
        assertTrue(phone.seesEverything())
        store.access = Access.PARTIAL
        assertFalse(phone.seesEverything())
        store.add("IMG_1.jpg", ByteArray(3))
        store.add("IMG_1.jpg", ByteArray(4), volume = "1234-abcd")
        store.add("PXL_2.jpg", ByteArray(5), trashed = true)
        val keys = phone.library().map { it.key }
        assertEquals(2, keys.size)
        assertTrue(keys.all { it.startsWith("DCIM/Camera/IMG_1.jpg#") })
        store.libraryFails = true
        refused("a library that does not answer") { phone.library() }
    }

    @Test
    fun everyFailureOfMediaStoreIsAnIOExceptionAndAFullDiskIsPhoneFull() {
        val uri = phone.create(entry())
        store.rowFails = IllegalStateException("MediaProvider went away")
        refused("look") { phone.look(uri) }
        refused("open") { phone.open(uri) }
        refused("delete") { phone.delete(uri) }
        store.rowFails = null
        store.insertFails = SecurityException("refused")
        refused("insert") { phone.create(entry()) }
        store.insertFails = IllegalStateException("write failed: ENOSPC (No space left on device)")
        try {
            phone.create(entry())
            fail()
        } catch (e: PhoneFull) {
        }
        store.insertFails = null
        store.add("Z.jpg", ByteArray(33))
        val z = phone.sameSize(33).single()
        store.openReadFails = IllegalArgumentException("odd")
        refused("read") { phone.hash(z, View.REDACTED) }
        refused("read") { phone.hash(z, View.ORIGINAL) }
    }

    // ------------------------------------------------------------------------------------------------------------- the sweep

    @Test
    fun theSweepRemovesOnlyAnEmptyUntrackedHiddenRowOfTheRestoreMadeBeforeThisProcess() {
        val before = store.startedMs / 1000 - 60
        val e = entry(name = "IMG_5.jpg", folder = "DCIM/Camera/")
        val orphan = store.add("IMG_5.jpg", ByteArray(0), owner = own, pending = true, addedSec = before)
        val renamed = store.add("img_5 (2).JPG", ByteArray(0), folder = "Pictures/Restored/DCIM/Camera/", owner = own, pending = true, addedSec = before)
        val tracked = store.add("IMG_5 (1).jpg", ByteArray(0), owner = own, pending = true, addedSec = before)
        val thisProcess = store.add("IMG_5 (3).jpg", ByteArray(0), owner = own, pending = true, addedSec = store.startedMs / 1000 + 5)
        val written = store.add("IMG_5 (4).jpg", ByteArray(10), owner = own, pending = true, addedSec = before)
        val othersApp = store.add("IMG_5 (5).jpg", ByteArray(0), owner = "com.other.app", pending = true, addedSec = before)
        val otherName = store.add("IMG_6.jpg", ByteArray(0), owner = own, pending = true, addedSec = before)
        val otherFolder = store.add("IMG_5.jpg", ByteArray(0), folder = "Pictures/Edits/", owner = own, pending = true, addedSec = before)
        val shown = store.add("IMG_5 (6).jpg", ByteArray(0), owner = own, addedSec = before)
        // The queue keeps the Uri as the insert gave it; the sweep tells rows apart by their id, whatever table the Uri names.
        val trackedUri = store.uriOf(tracked).replace("/images/media/", "/file/")
        phone.sweepUntracked(setOf(trackedUri), emptyList())
        assertEquals("with nothing waiting nothing goes", 9, store.rows.size)
        // As if the query and the delete lost their selection of this app's hidden rows: the port keeps to the rule by itself.
        store.unguarded = true
        phone.sweepUntracked(setOf(trackedUri), listOf(e))
        assertNull(store.rows[orphan])
        assertNull(store.rows[renamed])
        for (kept in listOf(tracked, thisProcess, written, othersApp, otherName, otherFolder, shown)) assertTrue("kept $kept", kept in store.rows)
    }

    @Test
    fun aNameIsTheEntrysOrTheOneMediaStoreGivesOnAClash() {
        assertTrue(AndroidRestorePhone.namedAs("IMG_1.jpg", "IMG_1.jpg"))
        assertTrue(AndroidRestorePhone.namedAs("img_1 (12).JPG", "IMG_1.jpg"))
        assertTrue(AndroidRestorePhone.namedAs("README (1)", "README"))
        assertFalse(AndroidRestorePhone.namedAs("IMG_1 (1) (1).jpg", "IMG_1.jpg"))
        assertFalse(AndroidRestorePhone.namedAs("IMG_10.jpg", "IMG_1.jpg"))
        assertFalse(AndroidRestorePhone.namedAs("xIMG_1.jpg", "IMG_1.jpg"))
        assertFalse("a dot in the name is a dot", AndroidRestorePhone.namedAs("IMGx1.jpg", "IMG.1.jpg"))
    }
}

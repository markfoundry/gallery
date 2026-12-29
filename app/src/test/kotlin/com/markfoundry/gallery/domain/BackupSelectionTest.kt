package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which files of the library a backup takes, and the source each becomes (the app's rule over its MediaItem; the planner is the package's). */
class BackupSelectionTest {
    private fun item(id: Long, path: String = "DCIM/Camera/", name: String = "IMG_$id.jpg", size: Long = 1_000, modifiedSec: Long = 100): MediaItem =
        testItem(id, name = name, sizeBytes = size, modifiedSec = modifiedSec).copy(relativePath = path, bucket = path.trimEnd('/').substringAfterLast('/'))

    @Test
    fun theCameraFolderIsTheDefaultChoice() {
        assertEquals(setOf("DCIM/Camera/"), BackupSelection.DEFAULT_ALBUMS)
        val library = listOf(item(1), item(2, "Pictures/Trips/"), item(3, "DCIM/Camera/"))
        assertEquals(listOf(1L, 3L), BackupSelection.sources(library, BackupSelection.DEFAULT_ALBUMS).map { it.mediaId })
    }

    @Test
    fun theSameNameInTheSameFolderOnTwoVolumesGetsAKeyOfItsOwn() {
        // The library merges the phone and a card: "DCIM/Camera/IMG_1.jpg" can be two files. One ledger row per key would
        // flip between them, and every run would copy the one the row does not describe.
        val library = listOf(item(1, name = "IMG_1.jpg"), item(2, name = "IMG_1.jpg"), item(3))
        val keys = BackupSelection.sources(library, BackupSelection.DEFAULT_ALBUMS).associate { it.mediaId to it.key }
        assertEquals(3, keys.values.toSet().size)
        assertEquals("a file with a key of its own keeps it", "DCIM/Camera/IMG_3.jpg", keys.getValue(3))
        assertTrue(keys.getValue(1).startsWith("DCIM/Camera/IMG_1.jpg"))
        assertTrue(keys.getValue(2).startsWith("DCIM/Camera/IMG_1.jpg"))
    }

    @Test
    fun aSharedKeyIsTheSameForTheSameFileOnEveryRun() {
        val library = listOf(item(1, name = "IMG_1.jpg"), item(2, name = "IMG_1.jpg"))
        val first = BackupSelection.sources(library, BackupSelection.DEFAULT_ALBUMS).associate { it.mediaId to it.key }
        val again = BackupSelection.sources(library.reversed(), BackupSelection.DEFAULT_ALBUMS).associate { it.mediaId to it.key }
        assertEquals(first, again)
    }

    @Test
    fun albumsAreMatchedWithoutCaseOrTrailingSlash() {
        val library = listOf(item(1, "DCIM/Camera/"), item(2, "Pictures/Trips/"))
        assertEquals(listOf(1L), BackupSelection.sources(library, setOf("dcim/camera")).map { it.mediaId })
        assertEquals(listOf(1L, 2L), BackupSelection.sources(library, setOf("DCIM/Camera", "pictures/trips/")).map { it.mediaId })
    }

    @Test
    fun theBackupFolderOnThePhoneIsNeverBackedUpIntoItself() {
        val library = listOf(item(1, "DCIM/Camera/"), item(2, "BackupTest/2026/12/"), item(3, "BackupTest/"), item(4, "BackupTestimony/"))
        val all = setOf("DCIM/Camera/", "BackupTest/2026/12/", "BackupTest/", "BackupTestimony/")
        assertEquals(listOf(1L, 4L), BackupSelection.sources(library, all, insideFolder = "BackupTest").map { it.mediaId })
        assertEquals(listOf(1L, 4L), BackupSelection.sources(library, all, insideFolder = "backuptest/").map { it.mediaId })
        assertEquals(listOf(1L, 2L, 3L, 4L), BackupSelection.sources(library, all).map { it.mediaId })
    }

    @Test
    fun aFolderIsInsideAnotherOnlyAtAFolderBoundary() {
        assertTrue(BackupSelection.isInside("BackupTest/2026/12/", "BackupTest"))
        assertTrue(BackupSelection.isInside("BackupTest/", "BackupTest/"))
        assertTrue(BackupSelection.isInside("backuptest/a/", "BackupTest"))
        assertFalse(BackupSelection.isInside("BackupTestimony/", "BackupTest"))
        assertFalse(BackupSelection.isInside("DCIM/BackupTest/", "BackupTest"))
        assertFalse(BackupSelection.isInside("DCIM/Camera/", ""))
    }

    @Test
    fun noChoiceBacksUpNothing() {
        assertTrue(BackupSelection.sources(listOf(item(1)), emptySet()).isEmpty())
    }

    @Test
    fun trashAndFilesFromOtherAppsAreNeverBackedUpEvenInAChosenAlbum() {
        val inTrash = item(1).copy(expiresSec = 1_900_000_000)
        val other = item(3)
        val shared = item(-4)
        val picked = BackupSelection.sources(listOf(inTrash, other, shared), setOf("DCIM/Camera/"))
        assertEquals(listOf(3L), picked.map { it.mediaId })
    }

    @Test
    fun aSourceCarriesWhatTheLedgerAndTheLayoutNeed() {
        val s = BackupSelection.sources(listOf(item(5, name = "IMG_5.jpg", size = 777, modifiedSec = 42)), setOf("DCIM/Camera/")).single()
        assertEquals("DCIM/Camera/IMG_5.jpg", s.key)
        assertEquals("IMG_5.jpg", s.name)
        assertEquals("DCIM/Camera/", s.relativePath)
        assertEquals(777L, s.sizeBytes)
        assertEquals(42_000L, s.modifiedMs)
        assertEquals("image/jpeg", s.mime)
    }

    @Test
    fun theDateFallsBackFromTakenToModifiedToAdded() {
        val taken = item(1).copy(takenMs = 5_000_000, modifiedSec = 9, addedSec = 7)
        val modified = item(2).copy(takenMs = 0, modifiedSec = 9, addedSec = 7)
        val added = item(3).copy(takenMs = 0, modifiedSec = 0, addedSec = 7)
        val none = item(4).copy(takenMs = 0, modifiedSec = 0, addedSec = 0)
        val got = BackupSelection.sources(listOf(taken, modified, added, none), setOf("DCIM/Camera/")).map { it.dateMs }
        assertEquals(listOf(5_000_000L, 9_000L, 7_000L, 0L), got)
    }

    @Test
    fun theSourceKnowsItIsUntypedSoItIsReadFromTheRightTable() {
        val untyped = item(7).copy(untyped = true)
        assertTrue(BackupSelection.sources(listOf(untyped), setOf("DCIM/Camera/")).single().untyped)
        assertFalse(BackupSelection.sources(listOf(item(8)), setOf("DCIM/Camera/")).single().untyped)
    }
}

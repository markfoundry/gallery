package com.markfoundry.gallery.data.drive

import com.markfoundry.gallery.data.drive.DriveCopy.PhoneFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveCopyTest {
    private fun photo(name: String, size: Long = 1_000, mime: String = "image/jpeg") = DriveEntry("id:$name", name, mime, size, 1, DriveKind.PHOTO)
    private fun video(name: String, size: Long = 9_000) = DriveEntry("id:$name", name, "video/mp4", size, 1, DriveKind.VIDEO)
    private val folder = DriveEntry("id:Trips", "Trips", "vnd.android.document/directory", -1, 1, DriveKind.FOLDER)

    @Test
    fun photosGoToPicturesInAFolderNamedLikeTheDriveFolder() {
        assertEquals("Pictures/Goa trip/", DriveCopy.phoneFolder("Pictures", "Goa trip"))
        assertEquals("Movies/Goa trip/", DriveCopy.phoneFolder("Movies", "Goa trip"))
    }

    @Test
    fun theFolderNameIsMadeSafe() {
        assertEquals("Pictures/a_b/", DriveCopy.phoneFolder("Pictures", "a/b"))
        assertEquals("Pictures/_/", DriveCopy.phoneFolder("Pictures", ".."))
    }

    @Test
    fun aFolderIsNeverCopied() {
        val plan = DriveCopy.plan(listOf(folder, photo("a.jpg")), "Trips", emptyList())
        assertEquals(listOf("a.jpg"), plan.toCopy.map { it.name })
    }

    @Test
    fun aFileAlreadyOnThePhoneWithTheSameNameAndSizeIsSkipped() {
        val there = PhoneFile("Pictures/Trips/", "a.jpg", 1_000)
        val plan = DriveCopy.plan(listOf(photo("a.jpg", 1_000), photo("b.jpg")), "Trips", listOf(there))
        assertEquals(listOf("b.jpg"), plan.toCopy.map { it.name })
        assertEquals(1, plan.alreadyHere)
    }

    @Test
    fun theSameNameWithAnotherSizeIsACopyOfItsOwn() {
        val there = PhoneFile("Pictures/Trips/", "a.jpg", 1_000)
        val plan = DriveCopy.plan(listOf(photo("a.jpg", 2_000)), "Trips", listOf(there))
        assertEquals(1, plan.toCopy.size)
        assertEquals(0, plan.alreadyHere)
    }

    @Test
    fun theSameNameInAnotherFolderIsNotTheSameFile() {
        val elsewhere = PhoneFile("DCIM/Camera/", "a.jpg", 1_000)
        assertEquals(1, DriveCopy.plan(listOf(photo("a.jpg", 1_000)), "Trips", listOf(elsewhere)).toCopy.size)
    }

    @Test
    fun aVideoAlreadyInMoviesIsSkippedToo() {
        val there = PhoneFile("Movies/Trips/", "v.mp4", 9_000)
        val plan = DriveCopy.plan(listOf(video("v.mp4")), "Trips", listOf(there))
        assertTrue(plan.toCopy.isEmpty())
        assertEquals(1, plan.alreadyHere)
    }

    @Test
    fun theTotalIsWhatWillBeCopied() {
        val plan = DriveCopy.plan(listOf(photo("a.jpg", 100), photo("b.jpg", 250), video("c.mp4", 4_000)), "Trips", emptyList())
        assertEquals(4_350L, plan.bytes)
    }

    @Test
    fun anUnknownSizeCountsAsNothing() {
        assertEquals(0L, DriveCopy.plan(listOf(photo("a.jpg", -1)), "Trips", emptyList()).bytes)
    }

    @Test
    fun aGenericMimeTypeIsTakenFromTheExtension() {
        assertEquals("image/heic", DriveCopy.mimeOf(photo("a.HEIC", mime = "application/octet-stream")))
        assertEquals("image/png", DriveCopy.mimeOf(photo("a.png", mime = "image/png")))
        assertEquals("video/mp4", DriveCopy.mimeOf(video("v.mp4")))
    }

    @Test
    fun aVideoTriesPicturesThenMovies() {
        assertEquals(listOf("Pictures/Trips/"), DriveCopy.foldersFor(photo("a.jpg"), "Trips"))
        assertEquals(listOf("Pictures/Trips/", "Movies/Trips/"), DriveCopy.foldersFor(video("v.mp4"), "Trips"))
    }

    @Test
    fun theCopyOutcomeSaysWhatHappened() {
        assertEquals("Copied 3 files to Pictures/Trips", DriveCopy.summary(copied = 3, skipped = 0, failed = 0, folder = "Pictures/Trips/"))
        assertEquals("Copied 1 file to Pictures/Trips, 2 were already there", DriveCopy.summary(1, 2, 0, "Pictures/Trips/"))
        assertEquals("Copied 2 files to Pictures/Trips, 1 could not be copied", DriveCopy.summary(2, 0, 1, "Pictures/Trips/"))
        assertEquals("Nothing to copy: all 2 were already on this phone", DriveCopy.summary(0, 2, 0, "Pictures/Trips/"))
        assertEquals("Could not copy 1 file", DriveCopy.summary(0, 0, 1, "Pictures/Trips/"))
        assertEquals("Stopped. Copied 2 files to Pictures/Trips", DriveCopy.summary(2, 0, 0, "Pictures/Trips/", stopped = true))
        assertEquals("Stopped.", DriveCopy.summary(0, 0, 0, "Pictures/Trips/", stopped = true))
    }

    @Test
    fun theLookForFilesAlreadyThereIsForTheTwoFoldersAndEscapesWhatLikeTreatsAsAWildcard() {
        assertEquals(listOf("Pictures/Goa trip/", "Movies/Goa trip/"), DriveCopy.existingFolders("Goa trip"))
        assertEquals("Pictures/100\\%\\_done/", DriveCopy.likeEscaped("Pictures/100%_done/"))
        assertEquals("Pictures/a\\\\b/", DriveCopy.likeEscaped("Pictures/a\\b/"))
    }
}

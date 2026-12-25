package com.markfoundry.gallery.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Where a copy of a photo from a blurred folder goes, and what the user is told when it cannot go there. */
class BlurredCopiesTest {
    private val diary = OrganizeFixtures.item(2, path = "Pictures/Diary/", bucket = "Diary")
    private val camera = OrganizeFixtures.item(1, path = "DCIM/Camera/", bucket = "Camera")
    private val blurred = PrivateFolders().blur("Pictures/Diary/")

    @Test
    fun aCopyOfABlurredPhotoTriesItsOwnFolderFirst() {
        assertEquals(listOf("Pictures/Diary/", "Pictures/Cutouts/", "Pictures/"), BlurredCopies.folders(diary, blurred, listOf("Pictures/Cutouts/", "Pictures/")))
    }

    @Test
    fun aFolderThatIsAlreadyListedIsNotTriedTwice() {
        assertEquals(listOf("Pictures/Diary/", "Pictures/"), BlurredCopies.folders(diary, blurred, listOf("Pictures/Diary/", "Pictures/")))
    }

    @Test
    fun aPhotoOfAFolderThatIsNotBlurredKeepsTheFoldersAsTheyWere() {
        assertEquals(listOf("Pictures/Cutouts/", "Pictures/"), BlurredCopies.folders(camera, blurred, listOf("Pictures/Cutouts/", "Pictures/")))
        assertEquals(listOf("Pictures/Cutouts/"), BlurredCopies.folders(diary, PrivateFolders(), listOf("Pictures/Cutouts/")))
    }

    @Test
    fun aPhotoWithNoKnownFolderAddsNoEmptyEntry() {
        val lost = OrganizeFixtures.item(3, path = "", bucket = "Camera")
        assertEquals(listOf("Pictures/"), BlurredCopies.folders(lost, PrivateFolders().blur("Camera"), listOf("Pictures/")))
    }

    @Test
    fun aCopyThatLandedInAnUnblurredFolderSaysSoAndOffersToBlurIt() {
        val note = BlurredCopies.note(diary, "Pictures/Edited/", blurred)!!
        assertEquals("Pictures/Edited/", note.folderKey)
        assertEquals("Edited", note.folderName)
        assertEquals("The copy is in Edited and is not blurred", note.message)
        assertEquals("Blur that folder too", CopyNote.ACTION)
    }

    @Test
    fun aMissingTrailingSlashFindsTheSameFolder() {
        assertEquals("Pictures/Edited/", BlurredCopies.note(diary, "Pictures/Edited", blurred)?.folderKey)
        assertNull(BlurredCopies.note(diary, "Pictures/Diary", blurred))
    }

    @Test
    fun nothingToSayWhenTheCopyIsInTheBlurredFolderOrTheSourceWasNotBlurred() {
        assertNull(BlurredCopies.note(diary, "Pictures/Diary/", blurred))
        assertNull(BlurredCopies.note(camera, "Pictures/Edited/", blurred))
        assertNull(BlurredCopies.note(diary, "Pictures/Edited/", PrivateFolders()))
    }

    @Test
    fun nothingToSayWhenTheLandingFolderIsBlurredToo() {
        assertNull(BlurredCopies.note(diary, "Pictures/Edited/", blurred.blur("Pictures/Edited/")))
    }

    @Test
    fun nothingToSayWhenTheLandingFolderIsNotKnownOrCannotBeBlurred() {
        assertNull(BlurredCopies.note(diary, null, blurred))
        assertNull(BlurredCopies.note(diary, "", blurred))
    }

    @Test
    fun aRevealedSessionStillNamesTheLeakBecauseTheFolderIsMarked() {
        assertNotNull(BlurredCopies.note(diary, "Pictures/Edited/", blurred.reveal(true)))
    }
}

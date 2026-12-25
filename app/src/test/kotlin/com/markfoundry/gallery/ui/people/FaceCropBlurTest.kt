package com.markfoundry.gallery.ui.people

import com.markfoundry.gallery.domain.PrivateFolders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceCropBlurTest {
    private val diary = "Pictures/Diary/"
    private val camera = "DCIM/Camera/"
    private val blurredDiary = PrivateFolders().blur(diary)

    @Test
    fun aSharpCropIsKeptOnlyWhileItsPhotosFolderStaysUnblurred() {
        val crop = FaceCrops.Mark(blurred = false)
        assertTrue(crop.validFor(PrivateFolders(), diary))
        assertFalse("the folder was blurred after the crop was made", crop.validFor(blurredDiary, diary))
    }

    @Test
    fun aBlurredCropIsKeptOnlyWhileTheFolderIsStillBlurred() {
        val crop = FaceCrops.Mark(blurred = true)
        assertTrue(crop.validFor(blurredDiary, diary))
        assertFalse(crop.validFor(PrivateFolders(), diary))
        assertFalse("shown for the session: the sharp one is wanted", crop.validFor(blurredDiary.reveal(true), diary))
    }

    @Test
    fun aPhotoMovedIntoABlurredFolderGetsItsCropMadeAgainBlurred() {
        // The crop was made while the photo lived in Camera. The photo has since been moved to the blurred Diary.
        val sharpFromCamera = FaceCrops.Mark(blurred = false)
        assertFalse(sharpFromCamera.validFor(blurredDiary, folderNow = diary))
        assertTrue("and the new crop is the blurred one", FaceCrops.blurredFor(blurredDiary, folderOf = diary))
    }

    @Test
    fun aPhotoMovedOutOfABlurredFolderGetsItsSharpCropBack() {
        val blurredFromDiary = FaceCrops.Mark(blurred = true)
        assertFalse(blurredFromDiary.validFor(blurredDiary, folderNow = camera))
        assertFalse(FaceCrops.blurredFor(blurredDiary, folderOf = camera))
    }

    @Test
    fun whileAnyFolderIsBlurredACropIsTrustedOnlyForAFolderKnownNow() {
        assertFalse("the folder is not known: the crop is made (and checked) again", FaceCrops.Mark(blurred = false).validFor(blurredDiary, folderNow = null))
        assertTrue("nothing is blurred, so where the photo lives does not matter", FaceCrops.Mark(blurred = false).validFor(PrivateFolders(), folderNow = null))
        assertFalse("a blurred crop is wrong once nothing is blurred", FaceCrops.Mark(blurred = true).validFor(PrivateFolders(), folderNow = null))
        assertTrue("shown for the session: every folder is sharp", FaceCrops.Mark(blurred = false).validFor(blurredDiary.reveal(true), folderNow = null))
    }

    @Test
    fun aFolderOfAnotherPhotoBeingBlurredLeavesThisCropAlone() {
        assertTrue(FaceCrops.Mark(blurred = false).validFor(blurredDiary, camera))
        assertFalse(FaceCrops.blurredFor(blurredDiary, camera))
    }

    @Test
    fun anUnknownFolderIsBlurredWhileAnyFolderIsMarkedBecauseTheLookupFailingMustNotShowIt() {
        assertTrue(FaceCrops.blurredFor(blurredDiary, folderOf = null))
        assertTrue("a lookup that found nothing", FaceCrops.blurredFor(blurredDiary, folderOf = ""))
        assertFalse("nothing is marked, so nothing is hidden", FaceCrops.blurredFor(PrivateFolders(), folderOf = null))
        assertFalse(FaceCrops.blurredFor(PrivateFolders(), folderOf = diary))
        assertFalse("shown for the session", FaceCrops.blurredFor(blurredDiary.reveal(true), folderOf = null))
    }

    @Test
    fun aPictureMadeForOtherKeysNeverDrawsForTheCurrentOnes() {
        val old = "sharp" to "faceA/folders-before"
        // The keys changed (a folder was marked): for that first frame the picture made before must not draw.
        assertEquals("blurred-from-cache", currentOrCached(old.second to old.first, "faceA/folders-now", cached = "blurred-from-cache"))
        assertEquals(null, currentOrCached(old.second to old.first, "faceA/folders-now", cached = null))
        assertEquals("sharp", currentOrCached(old.second to old.first, "faceA/folders-before", cached = null))
    }
}

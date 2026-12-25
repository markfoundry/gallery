package com.markfoundry.gallery.ui.people

import com.markfoundry.gallery.domain.PrivateFolders
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceCropBlurTest {
    private val diary = "Pictures/Diary/"

    @Test
    fun aCropMadeSharpIsKeptOnlyWhileItsFolderStaysUnblurred() {
        val crop = FaceCrops.Mark(folderKey = diary, blurred = false)
        assertTrue(crop.validFor(PrivateFolders()))
        assertFalse("the folder was blurred after the crop was made", crop.validFor(PrivateFolders().blur(diary)))
    }

    @Test
    fun aBlurredCropIsKeptOnlyWhileTheFolderIsStillBlurred() {
        val crop = FaceCrops.Mark(folderKey = diary, blurred = true)
        assertTrue(crop.validFor(PrivateFolders().blur(diary)))
        assertFalse(crop.validFor(PrivateFolders()))
        assertFalse("shown for the session: the sharp one is wanted", crop.validFor(PrivateFolders().blur(diary).reveal(true)))
    }

    @Test
    fun aCropMadeWhileNothingWasBlurredDidNotLookUpItsFolderSoAnyBlurRemakesIt() {
        val unknown = FaceCrops.Mark(folderKey = null, blurred = false)
        assertTrue(unknown.validFor(PrivateFolders()))
        assertFalse(unknown.validFor(PrivateFolders().blur(diary)))
    }

    @Test
    fun aFolderOfTheSamePhotoThatIsNotBlurredNeverMakesABlurredCrop() {
        assertTrue(FaceCrops.Mark(folderKey = "DCIM/Camera/", blurred = false).validFor(PrivateFolders().blur(diary)))
    }
}

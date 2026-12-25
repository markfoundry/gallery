package com.markfoundry.gallery.ui.privacy

import com.markfoundry.gallery.domain.OrganizeFixtures
import com.markfoundry.gallery.domain.PrivateFolders
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerVeilTest {
    private val diary = OrganizeFixtures.item(2, path = "Pictures/Diary/", bucket = "Diary")
    private val camera = OrganizeFixtures.item(1, path = "DCIM/Camera/", bucket = "Camera")
    private val folders = PrivateFolders().blur("Pictures/Diary/")

    private val next = OrganizeFixtures.item(5, path = "Pictures/Diary/", bucket = "Diary")

    @Test
    fun withTheSettingOffThePhotoOpenedByTapIsShownAndAPageReachedBySwipingIsCovered() {
        val veil = ViewerVeil(enabled = false, openedId = diary.id)
        assertFalse("opening it was the deliberate act", veil.covers(diary, folders))
        assertTrue("a friend swiping on sees the next one blurred", veil.covers(next, folders))
    }

    @Test
    fun withTheSettingOnEvenThePhotoOpenedByTapIsCovered() {
        val veil = ViewerVeil(enabled = true, openedId = diary.id)
        assertTrue(veil.covers(diary, folders))
        assertTrue(veil.covers(next, folders))
    }

    @Test
    fun aViewerWithNoOpenedPhotoCoversEveryPageOfABlurredFolderWhateverTheSetting() {
        assertTrue(ViewerVeil(enabled = false).covers(diary, folders))
        assertTrue(ViewerVeil(enabled = true).covers(diary, folders))
    }

    @Test
    fun pagesOfOtherFoldersAreNeverCovered() {
        for (on in listOf(false, true)) {
            val veil = ViewerVeil(enabled = on, openedId = diary.id)
            assertFalse(veil.covers(camera, folders))
            assertFalse(veil.covers(camera, PrivateFolders()))
        }
    }

    @Test
    fun aTapShowsAPageReachedBySwipingForThisViewingAndItAloneWithTheSettingOff() {
        val veil = ViewerVeil(enabled = false, openedId = diary.id)
        veil.reveal(next.id)
        assertFalse(veil.covers(next, folders))
        assertTrue(veil.covers(OrganizeFixtures.item(6, path = "Pictures/Diary/", bucket = "Diary"), folders))
    }

    @Test
    fun onlyAPageReachedBySwipingAsksTheVaultGate() {
        for (on in listOf(false, true)) {
            val veil = ViewerVeil(enabled = on, openedId = diary.id)
            assertFalse("the photo opened by tap needs only the tap", veil.needsGate(diary))
            assertTrue("a page reached by swiping asks the same lock as Show, whatever the setting", veil.needsGate(next))
        }
        assertTrue(ViewerVeil(enabled = true).needsGate(diary))
    }

    @Test
    fun aPageTappedOpenWithTheSettingOffStaysShownUntilTheViewerCloses() {
        val blur = PrivateBlur()
        val veil = ViewerVeil(enabled = false, openedId = diary.id, blur = blur)
        blur.onBackground()
        assertFalse("opening it was the deliberate act, as it always was with the setting off", veil.covers(diary, folders))
    }

    @Test
    fun withTheSettingOnOnlyPhotosOfBlurredFoldersAreCovered() {
        val veil = ViewerVeil(enabled = true)
        assertTrue(veil.covers(diary, folders))
        assertFalse(veil.covers(camera, folders))
    }

    @Test
    fun aTapShowsThatPhotoOnlyAndOnlyWhileTheViewerStaysOpen() {
        val veil = ViewerVeil(enabled = true)
        veil.reveal(diary.id)
        assertFalse(veil.covers(diary, folders))
        assertTrue(veil.covers(next, folders))
        // A new viewer starts covered again.
        assertTrue(ViewerVeil(enabled = true).covers(diary, folders))
    }

    @Test
    fun revealingEverythingFromTheLibraryLiftsTheCoverToo() {
        val veil = ViewerVeil(enabled = true)
        assertFalse(veil.covers(diary, folders.reveal(true)))
    }

    @Test
    fun aPhotoTappedOpenIsCoveredAgainOnceTheAppHasBeenLeft() {
        val blur = PrivateBlur()
        val veil = ViewerVeil(enabled = true, openedId = diary.id, blur = blur)
        veil.reveal(diary.id)
        assertFalse(veil.covers(diary, folders))
        blur.onBackground()
        assertTrue("the viewer was still open when the app went away", veil.covers(diary, folders))
        veil.reveal(diary.id)
        assertFalse("a tap after coming back shows it again", veil.covers(diary, folders))
    }

    @Test
    fun leavingTheAppIsRememberedEvenWhenNothingWasShown() {
        val blur = PrivateBlur()
        val before = blur.backgrounds
        blur.onBackground()
        assertTrue(blur.backgrounds != before)
    }
}

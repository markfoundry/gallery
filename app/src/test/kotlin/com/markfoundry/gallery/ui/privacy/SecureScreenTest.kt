package com.markfoundry.gallery.ui.privacy

import com.markfoundry.gallery.domain.OrganizeFixtures
import com.markfoundry.gallery.domain.PrivateFolders
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When Recent apps (and screenshots) must show nothing of the app, beyond the "Hide app preview" setting. */
class SecureScreenTest {
    private val diary = OrganizeFixtures.item(2, path = "Pictures/Diary/", bucket = "Diary")
    private val camera = OrganizeFixtures.item(1, path = "DCIM/Camera/", bucket = "Camera")
    private val blurred = PrivateFolders().blur("Pictures/Diary/")

    @Test
    fun theSettingAloneKeepsTheWindowSecure() {
        assertTrue(SecureScreen.holdsApp(hidePreview = true, folders = PrivateFolders()))
        assertFalse(SecureScreen.holdsApp(hidePreview = false, folders = blurred))
    }

    @Test
    fun whileBlurredFoldersAreShownTheCardInRecentAppsMustNotShowThemEvenWithTheSettingOff() {
        assertTrue(SecureScreen.holdsApp(hidePreview = false, folders = blurred.reveal(true)))
    }

    @Test
    fun aSharpPhotoOfABlurredFolderOpenInTheViewerKeepsTheWindowSecure() {
        assertTrue("the viewer opens it as it always did (the setting is off)", SecureScreen.holdsViewerPage(blurred, diary, covered = false))
        assertTrue("shown for the session: still a blurred folder's photo", SecureScreen.holdsViewerPage(blurred.reveal(true), diary, covered = false))
    }

    @Test
    fun aCoveredPageOrAPhotoOfAnotherFolderNeedsNothing() {
        assertFalse(SecureScreen.holdsViewerPage(blurred, diary, covered = true))
        assertFalse(SecureScreen.holdsViewerPage(blurred, camera, covered = false))
        assertFalse(SecureScreen.holdsViewerPage(PrivateFolders(), diary, covered = false))
        assertFalse(SecureScreen.holdsViewerPage(blurred, null, covered = false))
    }

    @Test
    fun aHalfVisibleSharpPageOfABlurredFolderKeepsTheWindowSecureDuringASwipe() {
        // The page being left is another folder's; the page coming in is a sharp photo of a blurred one.
        val onScreen = listOf(camera, diary)
        assertTrue(SecureScreen.holdsViewerPages(blurred, onScreen) { false })
        assertFalse("covered: nothing sharp is on screen", SecureScreen.holdsViewerPages(blurred, onScreen) { true })
        assertFalse(SecureScreen.holdsViewerPages(blurred, listOf(camera)) { false })
        assertFalse(SecureScreen.holdsViewerPages(blurred, emptyList()) { false })
    }
}

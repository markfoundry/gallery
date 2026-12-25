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

    @Test
    fun withTheSettingOffTheViewerShowsEverythingAsItAlwaysDid() {
        val veil = ViewerVeil(enabled = false)
        assertFalse(veil.covers(diary, folders))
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
        val other = OrganizeFixtures.item(5, path = "Pictures/Diary/", bucket = "Diary")
        veil.reveal(diary.id)
        assertFalse(veil.covers(diary, folders))
        assertTrue(veil.covers(other, folders))
        // A new viewer starts covered again.
        assertTrue(ViewerVeil(enabled = true).covers(diary, folders))
    }

    @Test
    fun revealingEverythingFromTheLibraryLiftsTheCoverToo() {
        val veil = ViewerVeil(enabled = true)
        assertFalse(veil.covers(diary, folders.reveal(true)))
    }
}
